package com.noshy.seshat.ui

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.noshy.seshat.core.Analyzer
import com.noshy.seshat.core.LayerClean
import com.noshy.seshat.core.Cleaner
import com.noshy.seshat.core.Layers
import com.noshy.seshat.core.Levels
import com.noshy.seshat.core.PixelScan
import com.noshy.seshat.core.ShadowClean
import com.noshy.seshat.core.Plan
import com.noshy.seshat.core.Report
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

private const val PREVIEW_SCALE = 0.75f
/** how many pixels the preview's long side has: big enough for the 41-pixel window to work */
private const val PREVIEW_LONG = 1100

class ChatViewModel(app: Application) : AndroidViewModel(app) {

    private val store = DocStore(app)
    private val ops = AndroidImageOps()
    private val _state = MutableStateFlow(UiState())
    val state = _state.asStateFlow()

    /** كل الشاتات على الجهاز: اللي مفتوح، الجروبات، وكل واحد برسايله وملفه */
    private val _chats = MutableStateFlow(ChatsState())
    val chats = _chats.asStateFlow()

    /** مستعرض «ملفاتي»: ملفات التطبيق مقسمة فولدرات على جروبات الشاتات */
    private val _files = MutableStateFlow(false)
    val filesOpen = _files.asStateFlow()

    private var warmJob: Job? = null
    private var warmKey: String = ""
    private var warmOut: File? = null
    private var warmConfirmed = false
    private var warmRef: DocRef? = null
    private var warmStats: Stats? = null
    private val _warm = MutableStateFlow(0 to 0)
    val warm = _warm.asStateFlow()

    /** the local server for other agents: off until the user turns it on */
    data class Mcp(val running: Boolean = false, val port: Int = 0, val token: String = "")

    private val _settings = MutableStateFlow(false)
    val settingsOpen = _settings.asStateFlow()

    private val _mcp = MutableStateFlow(Mcp())
    val mcp = _mcp.asStateFlow()

    init {
        LocalMcp.init(getApplication()) { _state.value.doc }
    }

    fun mcpToggle(on: Boolean) {
        if (on) {
            val port = LocalMcp.start()
            _mcp.value = if (port == null) Mcp() else Mcp(true, port, LocalMcp.token)
            Diag.log("mcp.toggle", "on" to true, "port" to (port ?: -1))
        } else {
            LocalMcp.stop()
            _mcp.value = Mcp()
            Diag.log("mcp.toggle", "on" to false)
        }
    }


    private var nextId = 1L
    private var plan: Plan? = null
    private var lastReport: Report? = null

    /** the document fingerprint each of the above was built for */
    private var planFp: String? = null
    private var reportFp: String? = null
    /** what the pixels said: margins, header, footer, logo, watermark */
    private var pixel: PixelScan.Result? = null

    /** what an automatic name replaced, so one tap can put it back */
    private val undoEpoch = HashMap<Long, Triple<String, String, String?>>()

    /** bumped on every import: work started under an older epoch is thrown away */
    private var epoch = 0
    private val opBusy = AtomicBoolean(false)
    private val askEpoch = HashMap<Long, Int>()

    private fun beginOp(what: String): Boolean {
        if (!opBusy.compareAndSet(false, true)) {
            Diag.log("op.reject", "what" to what)
            add(Msg.Bot(next(), "في عملية شغالة دلوقتي. استنى تخلص وبعدها جرّب تاني."))
            return false
        }
        return true
    }

    private fun endOp() { opBusy.set(false) }

    private fun stale(ep: Int, fp: String): Boolean =
        epoch != ep || _state.value.doc?.fingerprint != fp

    init {
        Diag.init(app)
        Net.bind(app)
        restoreChats()
        viewModelScope.launch {
            DownloadService.live.collect { jobs -> onDownloadUpdate(jobs) }
        }
        resumeDownloads()
        val asks = _state.value.messages.filterIsInstance<Msg.Ask>()
        Diag.log("chat.ready", "msgs" to _state.value.messages.size, "doc" to (_state.value.doc != null),
            "asks" to asks.size, "answered" to asks.count { it.answered != null })
    }

    // ---------- state plumbing ----------

    /** Never hands out an id that is already in the list: a duplicate key breaks the chat list. */
    private fun next(): Long {
        var id = nextId++
        while (_state.value.messages.any { it.id == id }) id = nextId++
        return id
    }

    private fun add(m: Msg) {
        Diag.crumb("msg", "type" to m.javaClass.simpleName, "id" to m.id)
        _state.value = _state.value.copy(messages = _state.value.messages + m)
        persist()
    }

    /** The storage rule runs after every successful run; the chat never links to a file that is gone. */
    /**
     * المساحة: مفيش حذف تلقائي أبدًا. لما نقرب من السقف بنقول، والقرار للمستخدم: يمسح هو، أو يكبّر
     * المساحة. الدالة دي مش بتمسح حاجة - بس بتعدّ اللي ممكن يتشال.
     */
    private fun sweepResults(): List<File> {
        val plan = store.sweepResults()
        if (plan.gone.isEmpty()) return emptyList()
        val cap = store.appCapBytes()
        val used = store.resultsSize()
        if (used * 10 < cap * 9) return emptyList()
        val free = (cap - used).coerceAtLeast(0L)
        add(Msg.Bot(next(), "المساحة المسموحة (${mb(cap)}) قربت تخلص — عندك ${mb(free)} فاضلة."))
        add(Msg.Ask(next(), "تحب تعمل إيه؟", Present.BUTTONS, listOf(
            Opt("sweep", "امسح نتائج قديمة", "هيتشال ${plan.gone.size} ملف، الأقدم الأول"),
            Opt("bigger", "كبّر المساحة المسموحة", "من الإعدادات"),
            Opt("skip", "مش دلوقتي")
        ), "space"))
        Diag.log("space.pressure", "used" to used, "cap" to cap, "wouldGo" to plan.gone.size)
        return emptyList()
    }

    /** الحذف بيحصل بس لما المستخدم يختاره، وبعد ما يشوف عدد الملفات اللي هتتشال. */
    private fun sweepNow() {
        val done = store.sweepResults(delete = true)
        val paths = done.gone.map { it.absolutePath }.toSet()
        if (paths.isNotEmpty()) {
            _state.value = _state.value.copy(messages = _state.value.messages.map { m ->
                if (m is Msg.FileMsg && m.doc.path in paths) m.copy(removed = true) else m
            })
        }
        add(Msg.Bot(next(), if (paths.isEmpty()) "مفيش ملفات قديمة تتشال."
        else "شلت ${paths.size} ملف قديم. المساحة الفاضلة دلوقتي ${mb((store.appCapBytes() - store.resultsSize()).coerceAtLeast(0L))}."))
        Diag.log("results.sweep.manual", "files" to paths.size, "left" to store.resultsSize())
    }

    fun appCapBytes(): Long = store.appCapBytes()

    fun setAppCapBytes(b: Long) {
        store.setAppCapBytes(b)
        Diag.log("appcap.set", "mb" to (store.appCapBytes() / (1024 * 1024)))
    }

    fun onboarded(): Boolean = store.onboarded()

    /** أول تشغيل: المساحة المسموحة تتحدد، وبعدها الشات الفاضي */
    fun finishOnboarding(bytes: Long) {
        store.setAppCapBytes(bytes)
        store.setOnboarded(true)
        Diag.crumb("onboarding.done", "mb" to (store.appCapBytes() / (1024 * 1024)))
    }

    private fun mb(b: Long): String = "${b / (1024 * 1024)} ميجا"

    fun resultsSize(): Long = store.resultsSize()

    fun clearResults(): Int {
        val gone = store.clearResults()
        val paths = gone.map { it.absolutePath }.toSet()
        val msgs = _state.value.messages.map { m ->
            if (m is Msg.FileMsg && m.doc.path in paths) m.copy(removed = true) else m
        }
        _state.value = _state.value.copy(messages = msgs)
        persist()
        Diag.log("results.clear", "files" to gone.size)
        return gone.size
    }

    /** Exact equality: not "close enough", the same pixels, so the page can be left alone. */
    private fun samePixels(a: IntArray, b: IntArray): Boolean {
        if (a.size != b.size) return false
        for (i in a.indices) if (a[i] != b[i]) return false
        return true
    }

    private fun busy(label: String?) {
        _state.value = _state.value.copy(busy = label)
    }

    private fun fail(e: Throwable) {
        _state.value = _state.value.copy(busy = null)
        Diag.log("error", "type" to e.javaClass.simpleName, "msg" to e.message)
        add(Msg.Bot(next(), "حصلت مشكلة: ${e.message ?: e.javaClass.simpleName}", sys = true))
        offerReport()
    }

    fun setSettings(open: Boolean) { _settings.value = open }

    fun currentModel(): String = Net.loadModel(getApplication())

    /** the models this key offers, from the day's cache: no round trip on every message */
    private fun modelList(): List<String> {
        val k = Net.loadKey(getApplication())
        if (k == null) return ArrayList()
        val prefs = getApplication<Application>()
            .getSharedPreferences("seshat", android.content.Context.MODE_PRIVATE)
        return Net.listModels(k, prefs)
    }

    fun hasKey(): Boolean = Net.loadKey(getApplication()) != null

    // ---------- providers ----------

    fun providers(): List<Providers.P> = Providers.all

    fun activeProvider(): Providers.P = Providers.active(getApplication())

    fun providerHasKey(p: Providers.P): Boolean = Providers.key(getApplication(), p) != null

    /** the user picked another provider: its own key is used from now on */
    fun setProvider(p: Providers.P) {
        val app = getApplication<Application>()
        Providers.setActive(app, p)
        Diag.crumb("ui.provider.pick", "id" to p.id, "hasKey" to providerHasKey(p))
    }

    fun pageCapKb(): Int = store.pageCapKb()

    fun setPageCapKb(kb: Int) {
        store.setPageCapKb(kb)
        Diag.log("pagecap.set", "kb" to store.pageCapKb())
    }

    fun saveSettings(key: String, model: String) {
        Diag.crumb("ui.settings.save", "hasKey" to key.isNotBlank())
        val app = getApplication<Application>()
        busy("بحفظ وبختبر الاتصال…")
        viewModelScope.launch(Dispatchers.IO) {
            if (key.isNotBlank()) {
                try {
                    Net.saveKey(app, key.trim())
                } catch (e: Throwable) {
                    Diag.log("key.save.fail", "msg" to e.message)
                    withContext(Dispatchers.Main) {
                        busy(null)
                        add(Msg.Bot(next(), "مقدرتش أحفظ المفتاح بأمان على الجهاز. جرّب تاني."))
                    }
                    return@launch
                }
            }
            if (model.isNotBlank()) Net.saveModel(app, model.trim())
            val k = Net.loadKey(app)
            val models = if (k != null) Net.listModels(k) else emptyList()
            var chosen = Net.loadModel(app)
            if (models.isNotEmpty()) {
                // only a name the account actually offers: no guessed model id, no 404
                if (chosen.isBlank() || chosen !in models || !Router.isChatModel(chosen)) {
                    // موديلات الشات بس: مفيش tts ولا embedding ولا gemma
                    chosen = Router.pick(models) ?: models.first()
                    Net.saveModel(app, chosen)
                }
            }
            Diag.log("settings.test", "provider" to Providers.active(app).id,
                "key" to (k != null), "models" to models.size, "chosen" to chosen)
            withContext(Dispatchers.Main) {
                busy(null)
                setSettings(false)
                add(Msg.Bot(next(), if (models.isEmpty())
                    "المفتاح اتحفظ، بس مش قادر أجيب قائمة الموديلات. راجع المفتاح والنت."
                else "المفتاح شغال. هستخدم الموديل: $chosen\nالمتاح لمفتاحك: ${models.take(8).joinToString(", ")}"))
            }
        }
    }

    fun openViewer(path: String) {
        Diag.crumb("viewer.open")
        _state.value = _state.value.copy(viewerPath = path)
    }

    fun closeViewer() {
        Diag.crumb("viewer.close")
        _state.value = _state.value.copy(viewerPath = null)
    }
    fun setSavePending(path: String?) { _state.value = _state.value.copy(savePending = path) }

    // ---------- import ----------

    /** A file handed over from outside: added to the chat only, no analysis. */
    fun importIncoming(uri: Uri) {
        val mime = try { getApplication<Application>().contentResolver.getType(uri) } catch (e: Throwable) { null }
        if (mime != null && mime.startsWith("audio/")) { askAudio(uri, mime); return }
        import(uri, autoAnalyze = false, fromOutside = true)
    }

    /** A recording made in the app: the same path as a shared voice note. */
    /** آخر تسجيل: بيتعرض كفقاعة موجة في الشات، وبعدها الموديل بيسمعه */
    fun askVoiceFile(f: File, ms: Long = 0L, amps: List<Int> = emptyList()) {
        val bytes = try { f.readBytes() } catch (e: Throwable) { null }
        val head = bytes?.take(4)?.joinToString("") { String.format(Locale.US, "%02x", it) } ?: "-"
        Diag.log("voice.file", "bytes" to (bytes?.size ?: 0), "head" to head, "mime" to Mic.mime())
        if (bytes == null || bytes.size < 2000) {
            add(Msg.Bot(next(), "التسجيل طلع فاضي — اتأكد من المايك وجرّب تاني. أو اكتب اللي عايزه عادي."))
            return
        }
        lastVoice = f.path
        add(Msg.Voice(next(), f.path, ms, amps))
        Diag.log("voice.bubble", "ms" to ms, "samples" to amps.size)
        askAudioBytes(bytes, Mic.mime())
    }

    /** آخر تسجيل في الشات: فعل analyze_audio بيشتغل عليه هو */
    private var lastVoice: String? = null

    /** A voice note: the audio itself goes to the model, and the answer comes back as chat. */
    fun askAudio(uri: Uri, mime: String) {
        val app = getApplication<Application>()
        val key = Net.loadKey(app) ?: run {
            add(Msg.Bot(next(), "محتاج مفتاح Gemini الأول عشان أفهم التسجيل. حطه من الإعدادات.")); return
        }
        if (!beginOp("audio")) return
        busy("بسمع التسجيل…")
        Diag.crumb("audio.start", "mime" to mime)
        viewModelScope.launch(Dispatchers.IO) {
            val bytes = try { app.contentResolver.openInputStream(uri)?.use { it.readBytes() } } catch (e: Throwable) { null }
            if (bytes != null) { askAudioBytes(bytes, mime); return@launch }
            withContext(Dispatchers.Main) { busy(null); endOp(); add(Msg.Bot(next(), "مقدرتش أقرا التسجيل.")) }
        }
    }

    /** the recording itself, whatever brought it here */
    private fun askAudioBytes(bytes: ByteArray, mime: String) {
        val app = getApplication<Application>()
        val key = Net.loadKey(app) ?: run {
            add(Msg.Bot(next(), "محتاج مفتاح Gemini الأول عشان أفهم التسجيل. حطه من الإعدادات.")); return
        }
        if (!beginOp("audio")) return
        busy("بسمع التسجيل…")
        Diag.crumb("audio.start", "mime" to mime, "kb" to (bytes.size / 1024))
        viewModelScope.launch(Dispatchers.IO) {
            val t0 = System.currentTimeMillis()
            try {
                if (bytes.size > 20 * 1024 * 1024) {
                    withContext(Dispatchers.Main) {
                        busy(null); endOp()
                        add(Msg.Bot(next(), "التسجيل ${bytes.size / (1024 * 1024)} ميجا، وأقصى حاجة أقدر أسمعها ٢٠ ميجا. قسّمه وجرّب تاني."))
                    }
                    return@launch
                }
                val b64 = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
                Diag.log("audio.bytes", "kb" to (bytes.size / 1024))
                val out = Net.routeAudio(key, currentModel(), modelList(), mime, b64,
                    "افهم اللي في التسجيل ده ورد بالعربي. لو طلب تنفيذ، قول اللي فهمته في سطر قصير.")
                Diag.log("audio.done", "ok" to out.ok, "code" to out.code,
                    "mime" to mime, "ms" to (System.currentTimeMillis() - t0))
                withContext(Dispatchers.Main) {
                    busy(null); endOp()
                    if (!out.ok) {
                        add(Msg.Bot(next(), "مقدرتش أسمع التسجيل ده. جرّب تسجيل أقصر وأوضح، أو اكتب اللي عايزه."))
                        return@withContext
                    }
                    if (out.reply.isNotBlank()) add(Msg.Bot(next(), "فهمتك — ${out.reply}"))
                    dispatchAction(out)
                }
            } catch (e: Throwable) {
                withContext(Dispatchers.Main) { busy(null); endOp(); fail(e) }
            }
        }
    }

    fun import(uri: Uri, autoAnalyze: Boolean = true, fromOutside: Boolean = false) {
        Diag.crumb("import", "outside" to fromOutside, "auto" to autoAnalyze)
        cancelWarm()
        if (!beginOp("import")) return
        busy("بفتح الملف…")
        // a new file invalidates every plan, report and pending choice built for the old one
        epoch++
        plan = null; planFp = null; lastReport = null; reportFp = null; cleanRef = null
        askEpoch.clear()
        var ok = false
        val previous = _state.value.doc
        viewModelScope.launch(Dispatchers.IO) {
            val t0 = System.currentTimeMillis()
            Diag.log("import.start")
            try {
                val name = store.displayName(uri)
                var ref = store.importSource(uri, name)
                // من المشاركة: إذن الملف مؤقت، فبنحتفظ بنسخة واحدة في التطبيق
                if (fromOutside) ref = store.keepCopy(ref)
                Diag.log("import.done", "pages" to ref.pages, "bytes" to ref.size,
                    "ms" to (System.currentTimeMillis() - t0))
                withContext(Dispatchers.Main) {
                    _state.value = _state.value.copy(doc = ref)
                    // the bubble of the file before it keeps working: only the files still on
                    // screen stay, everything older goes
                    store.sweepScratchExcept(setOfNotNull(ref.path, previous?.path))
                    add(Msg.FileMsg(next(), ref,
                        if (fromOutside) "الملف اتنسخ في التطبيق مرة واحدة (إذن المشاركة مش دائم) — جاهز للتحليل"
                        else "الملف جاهز — بيتقرا من مكانه، والأصل مايتلمسش", false))
                    busy(null)
                }
                ok = true
                autoName(ref)
            } catch (e: Throwable) {
                Diag.log("import.fail", "type" to e.javaClass.simpleName)
                withContext(Dispatchers.Main) {
                    busy(null)
                    add(Msg.Bot(next(), if (fromOutside)
                        "مقدرتش أضيف الملف اللي جاي من برّه (${e.message ?: "خطأ"}). جرّب تفتحه من جوّه التطبيق."
                    else "مقدرتش أقرا الملف: ${e.message ?: "خطأ"}. اتأكد إنه ملف سليم."))
                }
            } finally {
                endOp()
            }
            if (ok && autoAnalyze) analyze()
        }
    }

    // ---------- analysis ----------

    /** a long file is checked up to here: beyond it, pages are examined one at a time while cleaned */
    private val ANALYZE_PAGE_CAP = 20

    /** what this file's pages actually need, measured once while analysing */
    private data class Probe(
        val scans: Int = 0,
        val need: List<Int> = emptyList(),
        val paper: Int = 0
    )

    fun analyze() {
        Diag.crumb("tool.analyze")
        val d = _state.value.doc ?: run {
            add(Msg.Bot(next(), "افتح ملف الأول.")); return
        }
        if (!beginOp("analyze")) return
        if (reportFp == d.fingerprint && lastReport != null) {
            Diag.log("analyze.cached", "pages" to d.pages)
            add(Msg.Bot(next(), "الملف ده اتحلل خلاص في الجلسة دي: ${d.pages} صفحة · ${bytes(d.size)}."))
            endOp()
            return
        }
        val ep = epoch
        // old preview pictures are dead weight: they go before a new analysis starts
        cleanPreviews()
        busy("بحلل الملف…")
        viewModelScope.launch(Dispatchers.IO) {
            val t0 = System.currentTimeMillis()
            Diag.log("analyze.start", "pages" to d.pages, "bytes" to d.size)
            try {
                var brief: Analyzer.Brief? = null
                store.open(d.path).use { doc ->
                    // التحليل بقى حاجتين بس: عدد الصفحات، وهل فيه طبقة زيادة فوق صورة الصفحة
                    brief = Analyzer.brief(doc, d.size)
                }
                val b = brief ?: return@launch
                Diag.log("analyze.done", "pages" to b.pages, "layers" to b.layers.size,
                    "ms" to (System.currentTimeMillis() - t0))
                if (stale(ep, d.fingerprint)) { Diag.log("analyze.stale"); return@launch }
                withContext(Dispatchers.Main) {
                    if (b.layers.isEmpty()) {
                        add(Msg.Bot(next(), briefText(b, d)))
                        askMode()
                    } else {
                        val ask = Msg.Ask(next(), briefText(b, d), Present.BUTTONS, listOf(
                            Opt("clean", "نظف الطبقات", "الصورة تفضل زي ما هي، واللي فوقها بيتشال"),
                            Opt("skip", "مش دلوقتي", null)
                        ), "layers")
                        askEpoch[ask.id] = ep
                        add(ask)
                    }
                }
            } catch (e: OutOfMemoryError) {
                Diag.log("analyze.oom", "pages" to d.pages, "bytes" to d.size)
                cleanPreviews()
                System.gc()
                withContext(Dispatchers.Main) {
                    busy(null)
                    add(Msg.Bot(next(), "الملف كبير على ذاكرة التليفون — جرّب تقسمه لملفات أصغر، " +
                        "أو افتحه تاني وأنا هحاول صفحة صفحة."))
                }
            } catch (e: Throwable) {
                withContext(Dispatchers.Main) { fail(e) }
            } finally {
                withContext(Dispatchers.Main) { busy(null) }
                endOp()
            }
        }
    }

    /**
     * التحليل العميق: بأمر المستخدم، في الخلفية، والنقط المتحركة هي كل اللي بيظهر.
     * الفتح والتحليل الخفيف مش بيعملوا أي حاجة من دي.
     */
    fun analyzeDeep() {
        val d = _state.value.doc ?: run { add(Msg.Bot(next(), "افتح ملف الأول.")); return }
        if (!beginOp("deep")) return
        busy("deep")
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val name = d.name
                val isPdf = name.endsWith(".pdf", true) || d.pages > 0
                val report = if (isPdf) {
                    store.open(d.path).use { doc -> Deep.pdf(doc, name, d.size) }
                } else {
                    val f = File(d.path)
                    when {
                        name.endsWith(".txt", true) || name.endsWith(".md", true) -> Deep.textFile(f)
                        name.endsWith(".png", true) || name.endsWith(".jpg", true) || name.endsWith(".jpeg", true) ->
                            Deep.image(f)
                        else -> Deep.textFile(f)
                    }
                }
                Diag.log("deep.done", "lines" to report.lines.size)
                withContext(Dispatchers.Main) {
                    busy(null)
                    add(Msg.Bot(next(), report.lines.joinToString("\n")))
                }
            } catch (e: OutOfMemoryError) {
                System.gc()
                withContext(Dispatchers.Main) {
                    busy(null)
                    add(Msg.Bot(next(), "الملف كبير على ذاكرة التليفون — جرّب تقسمه لملفات أصغر.", sys = true))
                }
            } catch (e: Throwable) {
                withContext(Dispatchers.Main) { busy(null); fail(e) }
            } finally {
                endOp()
            }
        }
    }

    /** the preview pictures of earlier runs: deleted before a new analysis, never shown again */
    private fun cleanPreviews() {
        try {
            val dir = File(getApplication<Application>().filesDir, "preview")
            val gone = dir.listFiles()?.count { it.isFile && it.delete() } ?: 0
            if (gone > 0) Diag.log("preview.clean", "files" to gone)
        } catch (e: Throwable) {
            Diag.log("preview.clean.fail", "type" to e.javaClass.simpleName)
        }
    }

    /**
     * Looks at every scan page once, small, and keeps the ones whose paper is not white or that
     * carry a light mass. Pages that are already clean are never rendered again.
     */
    private fun scanPages(doc: PDDocument, prog: AtomicInteger, total: AtomicInteger): Probe {
        val n = doc.numberOfPages
        var scans = 0
        for (i in 0 until n) if (Pages.isScan(doc, i)) scans++
        total.set(scans)
        val need = ArrayList<Int>()
        var paper = 0
        var examined = 0
        for (i in 0 until n) {
            if (!Pages.isScan(doc, i)) continue
            val bmp = Pages.quickPage(doc, i)
            if (bmp == null) { prog.set(++examined); continue }
            val w = bmp.width
            val h = bmp.height
            if (w <= 0 || h <= 0) { bmp.recycle(); prog.set(++examined); continue }
            val px = IntArray(w * h)
            bmp.getPixels(px, 0, w, 0, 0, w, h)
            bmp.recycle()
            if (paper == 0) paper = Levels.measure(px).paper[0]
            if (UnblendOp2.hasMark(px, w, h)) need.add(i)
            prog.set(++examined)
        }
        return Probe(scans, need, paper)
    }

    /** سطرين بالكتير: عدد الصفحات، والطبقة لو فيه — مفيش هوامش ولا كلام عن علامة مائية */
    private fun briefText(b: Analyzer.Brief, d: DocRef): String {
        val first = "الملف ${Ar.of(b.pages)} صفحة."
        if (b.layers.isEmpty()) return first
        return first + "\nفيه " + b.layers.joinToString("، ") + " — أنظفها؟"
    }

    /** Two lines, no more: what this file is, and what will be taken out of it. */
    private fun analysisText(r: Report, d: DocRef, p: Probe): String {
        val layers = r.elements.filter { it.removable }
        val what = if (layers.isNotEmpty())
            "العلامة لسه طبقة منفصلة: " + layers.joinToString(" · ") { "${it.label} (${it.pages} صفحة)" }
        else
            "مفيش طبقة زيادة — أي علامة ظاهرة مدمجة في صورة الصفحة، والفلتر بيفكها بالتقدير."
        val sizes = StringBuilder()
        sizes.append("المقاس الغالب: ").append(r.pageSizeLabel.ifBlank { "غير معروف" })
        sizes.append(if (r.a4) " — وده A4" else " — مش A4")
        if (r.oddPageSizes.isNotEmpty()) {
            val shown = r.oddPageSizes.take(3).joinToString(" · ")
            val more = if (r.oddPageSizes.size > 3) " وغيرها ${r.oddPageSizes.size - 3} صفحة" else ""
            sizes.append("\nمقاسات مختلفة: ").append(shown).append(more)
        }
        val cap = if (r.pages > ANALYZE_PAGE_CAP)
            "\nالفحص السريع اتعمل على أول $ANALYZE_PAGE_CAP صفحة من ${r.pages}؛ الباقي بيتفحص صفحة صفحة وقت التنضيف."
        else ""
        return "**${d.name}** — ${r.pages} صفحة · ${bytes(r.fileSize)}\n$what\n$sizes$cap"
    }

    /** The two filters, named in one place (Recipes). Nothing to adjust on either. */
    private fun modeOptions(): List<Opt> = listOf(
        Opt("unblend", Recipes.NAME_OURS, "العلامة الخفيفة اللي مدمجة في صورة الصفحة", Recipes.NOTE_OURS),
        Opt("lev", Recipes.NAME_LEVELS, "الورق يبقى أبيض والحبر أغمق", Recipes.NOTE_LEVELS)
    )

    /**
     * Analysis is done: the clean runs by itself. It is a levels curve per page, on the pages that
     * need it, then the preview and the file.
     */
    private suspend fun autoClean(ep: Int, d: DocRef, r: Report, p: Probe) {
        val kinds = r.elements.filter { it.removable }.map { it.kind }.toSet()
        if (p.need.isEmpty() && kinds.isEmpty()) {
            Diag.log("auto.nothing", "scans" to p.scans)
            withContext(Dispatchers.Main) {
                busy(null)
                add(Msg.Bot(next(), "خلصت: مفيش حاجة أشيلها في الملف ده، والملف زي ما هو."))
            }
            return
        }
        Diag.crumb("auto.clean", "kinds" to kinds.size, "pages" to p.need.size)
        val dir = File(getApplication<Application>().filesDir, "preview")
        dir.mkdirs()
        val out = store.outputFile(d.fingerprint, d.name, "منظف")
        var actions = 0
        var un: UnblendOp2.Numbers? = null
        try {
            val p0 = plan
            store.open(d.path).use { doc ->
                if (kinds.isNotEmpty() && p0 != null && planFp == d.fingerprint) {
                    actions = Cleaner.apply(doc, p0, kinds, ops)
                }
                withContext(Dispatchers.Main) { busy("بحسّن الصفحات…") }
                val n = UnblendOp2.run(doc)
                un = n
                if (actions > 0 || n.pages > 0) doc.save(out)
            }
            if (stale(ep, d.fingerprint)) { Diag.log("auto.stale"); return }
            val exists = File(out.path).exists() && actions + (un?.pages ?: 0) > 0
            val ref = if (exists) store.refFor(out, d.pages, out.name) else null
            if (ref != null) cleanRef = ref
            Diag.log("auto.done", "actions" to actions, "pages" to (un?.pages ?: 0),
                "skipped" to (un?.skipped ?: 0), "out" to (ref?.size ?: 0), "in" to d.size)
            withContext(Dispatchers.Main) {
                busy(null)
                add(Msg.Bot(next(), cleanSummary(d, ref, actions, un)))
                if (ref != null) {
                    add(Msg.FileMsg(next(), ref, "الملف بعد التحسين", true))
                    val ask = Msg.Ask(next(), "تحب تجرب الفلتر التاني؟", Present.BUTTONS, backOption(), "back")
                    askEpoch[ask.id] = ep
                    add(ask)
                }
            }
        } catch (e: OutOfMemoryError) {
            Diag.log("clean.oom", "pages" to d.pages)
            System.gc()
            withContext(Dispatchers.Main) {
                busy(null)
                add(Msg.Bot(next(), "الملف كبير على ذاكرة التليفون — جرّب تقسمه لملفات أصغر، " +
                    "والملف الأصلي زي ما هو."))
            }
        } catch (e: Throwable) {
            withContext(Dispatchers.Main) { busy(null); fail(e) }
        }
    }

    /** Two lines again: what came out, and the size. */
    private fun cleanSummary(d: DocRef, ref: DocRef?, actions: Int, n: UnblendOp2.Numbers?): String {
        if (ref == null) return "مفيش تغيير في الملف ده، والملف زي ما هو."
        val parts = ArrayList<String>()
        if (actions > 0) parts.add("$actions طبقة زيادة من الملف")
        else parts.add("مفيش طبقات زيادة في الملف")
        if (n != null && n.pages > 0) parts.add("اتحسّنت ${n.pages} صفحة")
        return "خلصت: ${parts.joinToString(" · ")}.\nالحجم: ${bytes(d.size)} ← ${bytes(ref.size)}"
    }

    /** One page as a PNG at its own resolution. Used for the before/after preview. */
    private fun pagePng(doc: PDDocument, index: Int, f: File): String? {
        val bmp = Pages.render(doc, index) ?: return null
        val ok = Pages.writePng(bmp, f)
        bmp.recycle()
        return if (ok) f.path else null
    }

    // ---------- background levelling (offered, never automatic) ----------

    private var cleanRef: DocRef? = null

    /** Runs the chosen removal on the original file, then offers the colour boost. */
    // ---------- applying a filter ----------

    private var filterJob: Job? = null

    /** Every page that is a scan: the only ones a filter can act on. */
    private fun scanList(doc: PDDocument): List<Int> =
        (0 until doc.numberOfPages).filter { Pages.isScan(doc, it) }

    /**
     * A filter is chosen: one page goes through it first, before and after, and the run over the
     * whole file waits for a yes. Nothing is written to the file at this point.
     */
    fun previewFilter(recipeId: String) {
        val d = _state.value.doc ?: return
        cancelWarm()
        if (!beginOp("preview")) return
        val ep = epoch
        val r = Recipes.by(recipeId)
        val v = Recipes.defaults(recipeId)
        busy("بجهز معاينة صفحة واحدة…")
        Diag.log("preview.start", "recipe" to r.id, "file" to d.name)
        viewModelScope.launch(Dispatchers.IO) {
            val t0 = System.currentTimeMillis()
            try {
                val dir = File(getApplication<Application>().filesDir, "preview")
                dir.mkdirs()
                val pages = store.open(d.path).use { doc -> scanList(doc) }
                if (pages.isEmpty()) {
                    withContext(Dispatchers.Main) {
                        busy(null)
                        add(Msg.Bot(next(), "الملف ده مش صور صفحات، فمفيش حاجة أنضّفها فيه."))
                    }
                    return@launch
                }
                val first = pages.first()
                val bmp = store.open(d.path).use { doc -> Pages.pageImage(doc, first) ?: Pages.render(doc, first) }
                if (bmp == null) {
                    withContext(Dispatchers.Main) {
                        busy(null)
                        add(Msg.Bot(next(), "مقدرتش أقرا الصفحة الأولى. مش هبدأ على الملف."))
                    }
                    return@launch
                }
                val w = bmp.width
                val h = bmp.height
                val px = IntArray(w * h)
                bmp.getPixels(px, 0, w, 0, 0, w, h)
                val after = Recipes.run(Prep(w, h, px), r, v)
                val beforeFile = File(dir, "preview-before.png")
                val afterFile = File(dir, "preview-after.png")
                val okBefore = Pages.writePng(bmp, beforeFile)
                bmp.recycle()
                val okAfter = Pages.writePng(after, w, h, afterFile)
                val pct = Recipes.changedPct(px, after)
                Diag.log("preview.done", "recipe" to r.id, "page" to first, "pct" to pct,
                    "ms" to (System.currentTimeMillis() - t0))
                if (stale(ep, d.fingerprint)) { Diag.log("preview.stale"); return@launch }
                withContext(Dispatchers.Main) {
                    busy(null)
                    if (!okBefore || !okAfter) {
                        add(Msg.Bot(next(), "مقدرتش أجهز المعاينة. مش هبدأ على الملف."))
                        return@withContext
                    }
                    val cap = store.appCapBytes()
                    val free = store.freeBytes()
                    val note = when {
                        d.size > cap -> "الملف الجديد المتوقع أكبر من المساحة المسموحة (${cap / (1024 * 1024)} ميجا)."
                        free in 1 until d.size * 2 ->
                            "المساحة الحرة (~${free / (1024 * 1024)} ميجا) ممكن متكفيش للملف الجديد (~${d.size / (1024 * 1024)} ميجا)."
                        else -> null
                    }
                    _state.value = _state.value.copy(preview = PreviewAsk(
                        recipeId, r.name, pages.indexOf(first) + 1, pages.size,
                        beforeFile.path, afterFile.path, pct, note))
                    // الفلتر المختار يبدأ على كل الصفحات من دلوقتي، في الخلفية
                    startWarm(recipeId, d)
                }
            } catch (e: Throwable) {
                withContext(Dispatchers.Main) { busy(null); fail(e) }
            } finally {
                endOp()
            }
        }
    }

    /** The preview was approved: the filter runs on every scan page. */
    fun confirmFilter() {
        val p = _state.value.preview ?: return
        Diag.crumb("preview.confirm", "recipe" to p.filterId)
        _state.value = _state.value.copy(preview = null)
        applyFilter(p.filterId)
    }

    /** The preview was refused: nothing runs, and the filter question comes back. */
    fun cancelFilter() {
        Diag.crumb("preview.cancel")
        cancelWarm()
        _state.value = _state.value.copy(preview = null)
        add(Msg.Bot(next(), "تمام، مش هبدأ على الملف. اختار تاني."))
        askMode()
    }

    /** every number the result card needs, kept together so the background run can hand it over */
    private data class Stats(
        val done: Int = 0, val untouched: Int = 0, val atFloor: Int = 0,
        val exceptionPages: Int = 0, val normalised: Int = 0, val keptAsIs: Int = 0,
        val encodedBytes: Long = 0L, val changed: Double = 0.0, val layers: Int = 0
    )

    // ---------- المعالجة المسبقة في الخلفية ----------
    // أول ما الفلتر يتحدد وتظهر المعاينة، بيبدأ شغل على كل الصفحات في الخلفية. لو المستخدم وافق،
    // بيكمّل من اللي خلص بدل ما يبدأ من الأول. لو غيّر الفلتر أو لغى، الشغل بيتوقف والملف المؤقت
    // بيتشال من غير أي أثر.


    private fun cancelWarm() {
        warmJob?.cancel()
        warmJob = null
        warmKey = ""
        warmConfirmed = false
        warmRef = null
        warmStats = null
        try { warmOut?.delete() } catch (_: Throwable) { }
        warmOut = null
        _warm.value = 0 to 0
        Diag.log("warm.cancel")
    }

    private fun startWarm(recipeId: String, d: DocRef) {
        cancelWarm()
        val dir = File(getApplication<Application>().cacheDir, "warm").apply { mkdirs() }
        val out = File(dir, "warm-${d.fingerprint}-${recipeId}.pdf")
        try { out.delete() } catch (_: Throwable) { }
        warmKey = "${d.fingerprint}|$recipeId"
        warmOut = out
        Diag.log("warm.start", "recipe" to recipeId, "pages" to d.pages)
        warmJob = viewModelScope.launch(Dispatchers.IO) {
            runFilter(recipeId, d, silent = true, outFile = out)
        }
    }

    /** A filter is chosen: it runs on every scan page, and the result arrives as a file. */
    private fun applyFilter(recipeId: String) {
        val d = _state.value.doc ?: return
        val key = "${d.fingerprint}|$recipeId"
        if (warmKey == key && warmJob?.isActive == true) {
            // الشغل شغال في الخلفية على نفس الفلتر: نستنى اللي فاضل بس
            warmConfirmed = true
            busy("بكمّل الصفحات اللي فاضلة — ${Recipes.by(recipeId).name}…")
            Diag.log("filter.join", "recipe" to recipeId)
            return
        }
        if (warmKey == key && warmRef != null) {
            // خلصت في الخلفية: الملف جاهز، مفيش أي شغل تاني
            warmConfirmed = true
            val ref = warmRef
            val stats = warmStats ?: Stats()
            val finalRef = moveWarmToResults(d, recipeId, ref)
            warmRef = null
            _state.value = _state.value.copy(busy = null)
            val r = Recipes.by(recipeId)
            viewModelScope.launch(Dispatchers.Main) {
                if (finalRef != null) {
                    Diag.log("filter.fromWarm", "recipe" to recipeId, "pages" to stats.done)
                    emitResult(r, d, stats, finalRef)
                }
            }
            cancelWarm()
            return
        }
        if (!beginOp("filter")) return
        val ep = epoch
        viewModelScope.launch(Dispatchers.IO) {
            runFilter(recipeId, d, silent = false, outFile = null, ep = ep)
        }
    }

    /** الملف اللي اتعمل في الخلفية بيتنقل لمساحة التطبيق باسمه النهائي، مرة واحدة */
    private fun moveWarmToResults(d: DocRef, recipeId: String, ref: DocRef?): DocRef? {
        if (ref == null) return null
        return try {
            val src = File(ref.path)
            if (!src.exists()) return null
            val out = store.outputFile(d.fingerprint, d.name, Recipes.by(recipeId).name)
            src.inputStream().use { inp -> out.outputStream().use { o -> inp.copyTo(o, 64 * 1024) } }
            src.delete()
            store.refFor(out, d.pages, out.name)
        } catch (e: Throwable) {
            Diag.log("warm.move.fail", "type" to e.javaClass.simpleName)
            null
        }
    }

    /**
     * The filter over every scan page. [silent] is the background run: it never talks to the chat and
     * never takes the operation lock, it only fills [warmRef] and [warmStats] and keeps its output in
     * the cache until the user confirms.
     */
    private suspend fun runFilter(
        recipeId: String,
        d: DocRef,
        silent: Boolean,
        outFile: File?,
        ep: Int = 0
    ) {
        val r = Recipes.by(recipeId)
        val v = Recipes.defaults(recipeId)
        val t0 = System.currentTimeMillis()
        if (!silent) busy("بنضّف الصفحات — ${r.name}…")
        Diag.log(if (silent) "warm.run" else "filter.start", "recipe" to r.id, "file" to d.name)
        try {
            val pages = store.open(d.path).use { doc -> scanList(doc) }
            if (pages.isEmpty()) {
                if (!silent) {
                    _state.value = _state.value.copy(busy = null)
                    add(Msg.Bot(next(), "الملف ده مش صور صفحات، فمفيش حاجة أنضّفها فيه."))
                    endOp()
                }
                return
            }
            val out = outFile ?: store.outputFile(d.fingerprint, d.name, r.name)
            var done = 0
            var changed = 0.0
            var untouched = 0
            var atFloor = 0
            var exceptionPages = 0
            var normalised = 0
            var keptAsIs = 0
            var encodedBytes = 0L
            var layers = 0
            val capBytes = store.pageCapKb() * 1024
            val looseBytes = maxOf(capBytes, DocStore.EXCEPTION_PAGE_KB * 1024)
            store.open(d.path).use { doc ->
                val p0 = plan
                if (p0 != null && planFp == d.fingerprint) {
                    val kinds = lastReport?.elements?.filter { it.removable }?.map { it.kind }?.toSet()
                        ?: emptySet()
                    val withoutLayers = kinds - "layer"
                    if (withoutLayers.isNotEmpty()) layers = Cleaner.apply(doc, p0, withoutLayers, ops)
                }
                for ((k, i) in pages.withIndex()) {
                    if (!silent) withContext(Dispatchers.Main) {
                        busy("بنضّف صفحة ${k + 1} من ${pages.size} — ${r.name}")
                    }
                    val bmp = Pages.pageImage(doc, i) ?: Pages.render(doc, i) ?: continue
                    val w = bmp.width
                    val h = bmp.height
                    val px = IntArray(w * h)
                    bmp.getPixels(px, 0, w, 0, 0, w, h)
                    bmp.recycle()
                    val after = Recipes.run(Prep(w, h, px), r, v)
                    changed += Recipes.changedPct(px, after)
                    if (samePixels(px, after)) {
                        untouched++
                        if (silent) _warm.value = (k + 1) to pages.size
                        continue
                    }
                    val img = try {
                        Bitmap.createBitmap(after, w, h, Bitmap.Config.ARGB_8888)
                    } catch (e: Throwable) {
                        Diag.log("filter.bitmap.fail", "page" to i)
                        null
                    }
                    if (img == null) continue
                    try {
                        val was = Pages.pageImageBytes(doc, i)
                        val a4 = r.levels && !ImageClean.isA4(doc.getPage(i).mediaBox)
                        if (a4) normalised++
                        val enc = Pages.replacePage(doc, i, img, capBytes, looseBytes, was, r.levels)
                        if (enc.keepOriginal) {
                            keptAsIs++
                        } else {
                            encodedBytes += enc.size
                            if (enc.atFloor) atFloor++
                            if (enc.usedException) exceptionPages++
                            done++
                        }
                    } catch (e: Throwable) {
                        Diag.log("filter.page.fail", "page" to i, "type" to e.javaClass.simpleName)
                    } finally {
                        img.recycle()
                    }
                    if (silent) _warm.value = (k + 1) to pages.size
                }
                if (done > 0) doc.save(out)
            }
            val stats = Stats(done, untouched, atFloor, exceptionPages, normalised, keptAsIs, encodedBytes, changed, layers)
            val ref = if (done > 0) store.refFor(out, d.pages, out.name) else null
            Diag.log(if (silent) "warm.done" else "filter.done", "recipe" to r.id, "pages" to done,
                "ms" to (System.currentTimeMillis() - t0))
            if (silent) {
                warmRef = ref
                warmStats = stats
                _warm.value = pages.size to pages.size
                if (warmConfirmed && ref != null) {
                    val finalRef = moveWarmToResults(d, recipeId, ref)
                    withContext(Dispatchers.Main) {
                        _state.value = _state.value.copy(busy = null)
                        if (finalRef != null) emitResult(r, d, stats, finalRef)
                    }
                    warmRef = null
                    warmConfirmed = false
                    warmKey = ""
                    try { warmOut?.delete() } catch (_: Throwable) { }
                    warmOut = null
                }
                return
            }
            if (stale(ep, _state.value.doc?.fingerprint ?: d.fingerprint)) {
                Diag.log("filter.stale")
                return
            }
            if (ref != null) cleanRef = ref
            sweepResults()
            withContext(Dispatchers.Main) {
                _state.value = _state.value.copy(busy = null)
                if (ref == null) {
                    add(Msg.Bot(next(), "الفلتر ده مش هيغيّر حاجة في الملف ده."))
                } else {
                    emitResult(r, d, stats, ref)
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            Diag.log("filter.cancelled", "silent" to silent)
            throw e
        } catch (e: Throwable) {
            if (!silent) withContext(Dispatchers.Main) { _state.value = _state.value.copy(busy = null); fail(e) }
            else Diag.log("warm.fail", "type" to e.javaClass.simpleName)
        } finally {
            if (!silent) endOp()
        }
    }

    /** The result card: one file, its numbers, and the way back to the other filter. */
    private suspend fun emitResult(r: Recipe, d: DocRef, stats: Stats, ref: DocRef) {
        val untouched = stats.untouched
        val note = if (r.levels) "" else " — النتيجة تقدير، مش فصل كامل"
        val skip = if (untouched > 0) "، و$untouched صفحة زي ما هي" else ""
        val avgPage = if (stats.done > 0) stats.encodedBytes / stats.done else 0L
        val floorLine = if (stats.atFloor > 0) "، و${stats.atFloor} صفحة وصلت لأقصى ضغط (جودة ${Pages.QUALITY_FLOOR})" else ""
        val looseLine = if (stats.exceptionPages > 0) "، و${stats.exceptionPages} صفحة أخدت سقف ${DocStore.EXCEPTION_PAGE_KB} كيلو (فيها تفاصيل أكتر)" else ""
        val a4Line = if (stats.normalised > 0) "، و${stats.normalised} صفحة اتوحّدت على A4" else ""
        val keptLine = if (stats.keptAsIs > 0) "، و${stats.keptAsIs} صفحة سيبتها زي ما هي عشان ما تكبرش" else ""
        val avg = if (stats.done > 0) stats.changed / stats.done else 0.0
        add(Msg.Bot(next(), "${r.name}: ${stats.done} صفحة اتغيّرت$skip$looseLine$a4Line$keptLine$floorLine، واتغيّر ${String.format(Locale.US, "%.1f", avg)}٪ من بكسلات الصفحة$note.\nالحجم: ${bytes(d.size)} ← ${bytes(ref.size)} · متوسط الصفحة ${bytes(avgPage)}"))
        add(Msg.FileMsg(next(), ref, "الملف بعد التنضيف", true))
        val ask = Msg.Ask(next(), "تحب تجرب الفلتر التاني؟", Present.BUTTONS, backOption(), "back")
        askEpoch[ask.id] = epoch
        add(ask)
    }

    private fun methodAr(m: String): String = when (m) {
        "text" -> "نص في الملف"
        "image" -> "صورة في الملف"
        "annotation" -> "لينك"
        "layer" -> "طبقة"
        else -> m
    }

    /** only layers can be removed: a pixel region is reported, never touched automatically */
    private fun allKinds(): Set<String> = lastReport?.elements?.map { it.kind }?.toSet() ?: emptySet()

    // ---------- cleanup ----------

    /**
     * «نظف الطبقات»: الصفحة بترجع صورة السكان اللي فيها زي ما هي، والنص والصور الزيادة
     * والتعليقات واللينكات بيتشالوا. الناتج ملف جديد، والأصل مايتلمسش.
     */
    fun cleanLayers() {
        val d = _state.value.doc ?: run { add(Msg.Bot(next(), "افتح ملف الأول.")); return }
        if (!beginOp("layers")) return
        busy("بنشيل الطبقات…")
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val out = store.outputFile(d.fingerprint, d.name, "بدون طبقات")
                val pages = store.open(d.path).use { doc ->
                    val n = LayerClean.strip(doc)
                    if (n > 0) doc.save(out)
                    n
                }
                Diag.log("layers.done", "pages" to pages, "bytes" to out.length())
                if (pages == 0) {
                    withContext(Dispatchers.Main) {
                        busy(null)
                        add(Msg.Bot(next(), "مفيش طبقة أقدر أشيلها في الملف ده، والملف زي ما هو."))
                    }
                    return@launch
                }
                val ref = store.refFor(out, pages, out.name)
                cleanRef = ref
                withContext(Dispatchers.Main) {
                    busy(null)
                    add(Msg.FileMsg(next(), ref, "الملف بدون الطبقات", true))
                    add(Msg.Bot(next(), "شلت الطبقات من $pages صفحة، وصورة الصفحة زي ما هي. الأصل مايتلمسش."))
                    askMode()
                }
            } catch (e: OutOfMemoryError) {
                System.gc()
                withContext(Dispatchers.Main) {
                    busy(null)
                    add(Msg.Bot(next(), "الملف كبير على ذاكرة التليفون — جرّب تقسمه لملفات أصغر، والملف الأصلي زي ما هو."))
                }
            } catch (e: Throwable) {
                withContext(Dispatchers.Main) { busy(null); fail(e) }
            } finally {
                endOp()
            }
        }
    }

    fun cleanKinds(kinds: Set<String>, layers: Set<String> = emptySet()) {
        Diag.crumb("tool.clean", "kinds" to kinds.size)
        val d = _state.value.doc ?: return
        val p = plan ?: run { add(Msg.Bot(next(), "أعمل تحليل الأول.")); return }
        if (planFp != d.fingerprint) {
            Diag.log("clean.stalePlan")
            plan = null; planFp = null; lastReport = null; reportFp = null
            add(Msg.Bot(next(), "الخطة دي اتعملت لملف تاني. لازم تحليل جديد للملف الحالي قبل أي تنظيف."))
            return
        }
        if (kinds.isEmpty()) {
            add(Msg.Bot(next(), "مفيش طبقات في الملف ده أقدر أشيلها. اللي في التقرير مدموج في صورة الصفحة، ومش بيتشال تلقائي — أقدر أشيله لو طلبت، وإجراء زي ده مباشر على البكسلات ونتيجته مش هتكون ١٠٠٪."))
            return
        }
        if (!beginOp("clean")) return
        val ep = epoch
        busy("بنضف الملف…")
        viewModelScope.launch(Dispatchers.IO) {
            val t0 = System.currentTimeMillis()
            Diag.log("clean.start", "kinds" to kinds.joinToString(","))
            try {
                val out = store.outputFile(d.fingerprint, d.name, "نظيف")
                val actions = store.open(d.path).use { doc ->
                    val n = Cleaner.apply(doc, p, kinds, ops, layers)
                    doc.save(out)
                    n
                }
                // the proof: reopen what was written and look for the layer itself, not its flag
                val left = if (kinds.contains("layer")) try {
                    store.open(out.path).use { doc -> Layers.remaining(doc, layers) }
                } catch (e: Throwable) {
                    Diag.log("layer.verify.fail", "type" to e.javaClass.simpleName)
                    -1
                } else 0
                if (stale(ep, d.fingerprint)) { Diag.log("clean.stale"); return@launch }
                val ref = store.refFor(out, d.pages, out.name)
                cleanRef = ref
                sweepResults()
                Diag.log("clean.done", "actions" to actions, "bytes" to ref.size,
                    "ms" to (System.currentTimeMillis() - t0))
                withContext(Dispatchers.Main) {
                    add(Msg.FileMsg(next(), ref, "الملف النظيف", true))
                    val layerLine = when {
                        !kinds.contains("layer") -> ""
                        left == 0 -> "\nالطبقة اتشالت من الملف نفسه، مش مقفولة: مفيش طبقة بالاسم ده ومفيش محتوى متعلّم بيها."
                        left > 0 -> "\nفاضل $left أثر للطبقة في الملف — مش هقول إنها اتشالت."
                        else -> "\nمقدرتش أتأكد إن الطبقة اتشالت."
                    }
                    add(Msg.Bot(next(), "شلت $actions عنصر. الملف الأصلي زي ما هو، ودي ملف جديد تقدر تحفظه — بدون أي ضغط.$layerLine"))
                    busy(null)
                }
            } catch (e: Throwable) {
                withContext(Dispatchers.Main) { fail(e) }
            } finally {
                endOp()
            }
        }
    }

    // ---------- image-burn cleanup ----------

    fun cleanImage() {
        Diag.crumb("tool.cleanImage")
        val d = _state.value.doc ?: run { add(Msg.Bot(next(), "افتح ملف الأول.")); return }
        if (!beginOp("cleanImage")) return
        val ep = epoch
        busy("بدوّر على المتكرر جوه الصفحات…")
        viewModelScope.launch(Dispatchers.IO) {
            val t0 = System.currentTimeMillis()
            try {
                val out = store.outputFile(d.fingerprint, d.name, "نظيف-صورة")
                var regionCount = 0
                val changed = store.open(d.path).use { doc ->
                    val regs = ImageClean.detect(doc)
                    regionCount = regs.size
                    Diag.log("image.detect", "regions" to regs.size,
                        "kinds" to regs.joinToString(",") { it.kind })
                    val n = ImageClean.clean(doc, regs)
                    doc.save(out)
                    n
                }
                if (stale(ep, d.fingerprint)) { Diag.log("image.stale"); return@launch }
                val ref = store.refFor(out, d.pages, out.name)
                cleanRef = ref
                sweepResults()
                Diag.log("image.clean", "changedPages" to changed, "regions" to regionCount,
                    "bytes" to ref.size, "ms" to (System.currentTimeMillis() - t0))
                withContext(Dispatchers.Main) {
                    add(Msg.FileMsg(next(), ref, "ملف منظّف من الصورة", true))
                    add(Msg.Bot(next(),
                        "لقيت $regionCount منطقة متكررة، ونضفت $changed صفحة. الصفحات اللي فيها طبقة نص اتحولت صورة في الملف ده، فلو محتاج النص يفضل زي ما هو استخدم «نضّف الكل» بدلها.\nالملف الأصلي زي ما هو."))
                    busy(null)
                }
            } catch (e: Throwable) {
                withContext(Dispatchers.Main) { fail(e) }
            } finally {
                endOp()
            }
        }
    }

    // ---------- shadow / light-word removal (explicit tool) ----------

    /**
     * The light word is found as a mask, and only the pixels inside that mask change: a pixel at or
     * above the threshold turns white, anything darker stays. The rest of the page is not touched at
     * all. Page one is shown three ways (before, after, the mask) before any file is written.
     */
    fun askShadow() {
        Diag.crumb("tool.shadow.open")
        // 0 = let the word itself choose the threshold
        previewFlow(0, first = true)
    }

    private fun previewFlow(threshold: Int, first: Boolean) {
        val d = _state.value.doc ?: run { add(Msg.Bot(next(), "افتح ملف الأول.")); return }
        if (!beginOp("shadowPreview")) return
        val ep = epoch
        busy("بجهز المعاينة…")
        viewModelScope.launch(Dispatchers.IO) {
            val t0 = System.currentTimeMillis()
            try {
                val dir = File(getApplication<Application>().filesDir, "preview")
                val pv = store.open(d.path).use { doc -> ShadowOp.preview(doc, threshold, dir) }
                if (stale(ep, d.fingerprint)) { Diag.log("shadow.stale"); return@launch }
                Diag.log("shadow.preview", "th" to (pv?.usedThreshold ?: threshold),
                    "suggested" to (pv?.suggested ?: -1),
                    "removal" to (pv?.numbers?.removalPct ?: -1f),
                    "mask" to (pv?.numbers?.maskPct ?: -1f),
                    "changed" to (pv?.numbers?.changedPct ?: -1f),
                    "visible" to (pv?.numbers?.visiblePct ?: -1f),
                    "outside" to (pv?.numbers?.outsideChanged ?: -1),
                    "ms" to (System.currentTimeMillis() - t0))
                withContext(Dispatchers.Main) {
                    busy(null)
                    if (pv == null) {
                        add(Msg.Bot(next(), "مقدرتش أطلّع معاينة للصفحة الأولى من الملف ده. مفيش حاجة اتغيرت."))
                        return@withContext
                    }
                    add(Msg.Bot(next(), shadowNumbers(pv.numbers, pv.usedThreshold, pv.suggested)))
                }
            } catch (e: Throwable) {
                withContext(Dispatchers.Main) { busy(null); fail(e) }
            } finally {
                endOp()
            }
        }
    }

    private fun shadowNumbers(n: ShadowOp.Numbers, used: Int, suggested: Int): String {
        val sb = StringBuilder()
        if (suggested > 0) {
            sb.append("العتبة المقترحة $suggested (من الكلمة نفسها)، والمستخدمة $used\n")
        } else {
            sb.append("مفيش كلمة خفيفة واضحة هنا، فالعتبة المستخدمة $used\n")
        }
        sb.append("بكسلات الكلمة اللي بقت أبيض: ${n.removedPixels} من ${n.wordPixels} (${String.format(Locale.US, "%.0f", n.removalPct)}٪)\n")
        if (n.darkLeft > 0) {
            sb.append("أغمق من ${ShadowOp.TH_MIN} ولسه جوه الماسك: ${n.darkLeft} بكسل (دي مش بتتلمس)\n")
        }
        if (n.wordPixels > 0 && n.removalPct < 80f) {
            sb.append("العتبة دي مش كفاية — جرّب درجة أقل.\n")
        }
        sb.append("جوّه الماسك: ${String.format(Locale.US, "%.2f", n.maskPct)}٪ من الصفحة\n")
        sb.append("بكسلات اتغيّرت: ${n.changed} (${String.format(Locale.US, "%.2f", n.changedPct)}٪ من الصفحة) — منها ${String.format(Locale.US, "%.2f", n.visiblePct)}٪ فرق باين للعين\n")
        sb.append("بره الماسك: ${n.outsideChanged} بكسل اتغيّر\n")
        if (n.inkBefore >= 0f) {
            sb.append("متوسط النص الغامق: ${String.format(Locale.US, "%.1f", n.inkBefore)} قبل، ${String.format(Locale.US, "%.1f", n.inkAfter)} بعد (من 255)")
        } else {
            sb.append("مفيش نص غامق كفاية في الصفحة دي أقيسه")
        }
        return sb.toString()
    }

    fun shadowPreview(msgId: Long, threshold: Int) {
        Diag.crumb("tool.shadow.preview", "th" to threshold)
        markSlider(msgId, threshold)
        previewFlow(threshold.coerceIn(ShadowOp.TH_MIN, ShadowOp.TH_MAX), first = false)
    }

    fun shadowCancel(msgId: Long) {
        Diag.crumb("tool.shadow.cancel")
        markSlider(msgId, -1)
        add(Msg.Bot(next(), "تمام، مفيش حاجة اتغيرت والملف زي ما هو."))
    }

    fun shadowApply(msgId: Long, threshold: Int) {
        Diag.crumb("tool.shadow.apply", "th" to threshold)
        markSlider(msgId, threshold)
        val th = threshold.coerceIn(ShadowOp.TH_MIN, ShadowOp.TH_MAX)
        val d = _state.value.doc ?: run { add(Msg.Bot(next(), "افتح ملف الأول.")); return }
        if (!beginOp("shadow")) return
        val ep = epoch
        busy("بشيل الكلمة الخفيفة…")
        viewModelScope.launch(Dispatchers.IO) {
            val t0 = System.currentTimeMillis()
            Diag.log("shadow.start", "pages" to d.pages, "th" to th)
            try {
                val out = store.outputFile(d.fingerprint, d.name, "منظف-الخلفية")
                val rep = store.open(d.path).use { doc ->
                    val r = ShadowOp.run(doc, th)
                    if (r.done > 0) doc.save(out)
                    r
                }
                if (stale(ep, d.fingerprint)) { Diag.log("shadow.stale2"); return@launch }
                Diag.log("shadow.done", "pages" to rep.pages, "done" to rep.done, "th" to th,
                    "mask" to rep.numbers.maskPct, "changed" to rep.numbers.changedPct,
                    "outside" to rep.numbers.outsideChanged,
                    "ms" to (System.currentTimeMillis() - t0))
                withContext(Dispatchers.Main) {
                    busy(null)
                    if (rep.done == 0) {
                        add(Msg.Bot(next(), "مقدرتش أعدّل صفحات الملف ده. مفيش حاجة اتغيرت والملف زي ما هو."))
                    } else {
                        val ref = store.refFor(out, d.pages, out.name)
                        cleanRef = ref
                        add(Msg.FileMsg(next(), ref, "ملف من غير الكلمة الخفيفة · عتبة $th", true))
                        add(Msg.Bot(next(),
                            "شلت الكلمة من ${rep.done} من ${rep.pages} صفحة بالعتبة $th.\n" +
                                shadowNumbers(rep.numbers, th, th) +
                                "\nالملف الأصلي زي ما هو."))
                    }
                }
            } catch (e: Throwable) {
                withContext(Dispatchers.Main) { busy(null); fail(e) }
            } finally {
                endOp()
            }
        }
    }

    private fun markSlider(msgId: Long, chosen: Int) {
        val msgs = _state.value.messages.map {
            if (it is Msg.Slider && it.id == msgId) it.copy(done = true, chosen = chosen) else it
        }
        _state.value = _state.value.copy(messages = msgs)
        persist()
    }

    // ---------- un-blend (explicit tool) ----------

    /**
     * Inverts a light transparent layer instead of erasing pixels: the paper goes back to white and
     * any text under the layer comes back. Chosen by the user, never part of an automatic clean.
     */
    fun unblend() {
        Diag.crumb("tool.unblend")
        val d = _state.value.doc ?: run { add(Msg.Bot(next(), "افتح ملف الأول.")); return }
        if (!beginOp("unblend")) return
        val ep = epoch
        busy("بفكّ الطبقة الشفافة…")
        viewModelScope.launch(Dispatchers.IO) {
            val t0 = System.currentTimeMillis()
            Diag.log("unblend.start", "pages" to d.pages)
            try {
                val out = store.outputFile(d.fingerprint, d.name, "مرجّع-العلامة")
                val rep = store.open(d.path).use { doc ->
                    val r = UnblendOp.run(doc)
                    if (r.done > 0) doc.save(out)
                    r
                }
                if (stale(ep, d.fingerprint)) { Diag.log("unblend.stale"); return@launch }
                Diag.log("unblend.done", "pages" to rep.pages, "done" to rep.done,
                    "alpha" to rep.alpha, "gray" to rep.gray, "changedPct" to rep.changedPct,
                    "ms" to (System.currentTimeMillis() - t0))
                withContext(Dispatchers.Main) {
                    busy(null)
                    if (rep.done == 0) {
                        add(Msg.Bot(next(), "مقدرتش أقدّر الشفافية في الملف ده" +
                            (if (rep.why.isNotBlank()) " (${rep.why})" else "") +
                            "، فمفيش حاجة اتغيرت والملف زي ما هو.\nجرّب «امسح المتكرر من الصورة» لو حابب."))
                    } else {
                        val ref = store.refFor(out, d.pages, out.name)
                        cleanRef = ref
                        add(Msg.FileMsg(next(), ref, "الملف اللي اتشالت منه الطبقة", true))
                        add(Msg.Bot(next(),
                            "فكيت الطبقة الشفافة في ${rep.done} من ${rep.pages} صفحة.\n" +
                            "الشفافية المقدّرة: ${(rep.alpha * 100).roundToInt()}٪ · لون الطبقة: ${rep.gray.roundToInt()}\n" +
                            "البكسلات اللي اتغيّرت: ${String.format(Locale.US, "%.2f", rep.changedPct)}٪ من مساحة الصفحات.\n" +
                            "النص اللي كان تحت الطبقة رجع زي ما كان، والورق رجع أبيض — مفيش مستطيلات بيضا.\n" +
                            "الملف الأصلي زي ما هو."))
                    }
                }
            } catch (e: Throwable) {
                withContext(Dispatchers.Main) { fail(e) }
            } finally {
                endOp()
            }
        }
    }

    // ---------- interaction ----------

    /** The two filters as a question. Undoable, so a wrong pick is one tap away from a fresh choice. */
    private fun askMode() {
        val ask = Msg.Ask(next(), "تنضيف الصفحة إزاي؟", Present.LIST, modeOptions(), "mode", undoable = true)
        askEpoch[ask.id] = epoch
        add(ask)
    }

    /** "تراجع" under an answered question: the same question comes back at the bottom of the chat. */
    fun undoAsk(msgId: Long) {
        val ask = _state.value.messages.firstOrNull { it is Msg.Ask && it.id == msgId } as? Msg.Ask ?: return
        Diag.crumb("ui.undo", "action" to ask.action)
        if (ask.action != "mode") return
        askMode()
    }

    fun onOption(msgId: Long, optId: String) {
        Diag.crumb("ui.option", "msg" to msgId, "opt" to optId)
        val msgs = _state.value.messages
        val ask = msgs.firstOrNull { it is Msg.Ask && it.id == msgId } as? Msg.Ask ?: return
        if (ask.answered != null) return
        val born = askEpoch[msgId]
        if (born != null && born != epoch) {
            Diag.log("ask.stale", "action" to ask.action)
            add(Msg.Bot(next(), "الاختيار ده كان لملف اتغيّر. اعمل تحليل من الأول."))
            return
        }
        val opt = ask.options.firstOrNull { it.id == optId } ?: return
        val updated = msgs.map {
            if (it is Msg.Ask && it.id == msgId) it.copy(answered = optId, answerLabel = opt.label) else it
        }
        _state.value = _state.value.copy(messages = updated)
        persist()
        add(Msg.User(next(), opt.label))
        when (ask.action) {
            "mode" -> previewFilter(optId)
            "pick" -> if (optId == "skip") add(Msg.Bot(next(), "تمام، سبت الطبقات زي ما هي."))
                else cleanKinds(setOf(optId))
            "whiten" -> {
                val level = pendingWhiten
                pendingWhiten = null
                if (optId == "yes" && level != null) whitenAll(level)
                else add(Msg.Bot(next(), "تمام، مفيش تغيير.", sys = true))
            }
            "report" -> if (optId == "yes") {
                val f = reportFile()
                _reportPath.value = f.path
                add(Msg.Bot(next(), "التقرير جاهز (${f.length() / 1024} كيلو).", sys = true))
            } else add(Msg.Bot(next(), "تمام.", sys = true))
            "delgroup" -> {
                val id = pendingDelete
                pendingDelete = null
                if (optId == "yes" && id != null) {
                    val line = deleteGroupRaw(id)
                    add(Msg.Bot(next(), line, sys = true))
                } else add(Msg.Bot(next(), "تمام، سبت الجروب زي ما هو.", sys = true))
            }
            "plan" -> if (optId == "yes") add(Msg.Bot(next(), applyPlan(), sys = true))
                else { pendingPlan = emptyList(); add(Msg.Bot(next(), "تمام، مفيش تنفيذ.", sys = true)) }
            "layers" -> if (optId == "clean") cleanLayers()
                else { add(Msg.Bot(next(), "تمام، سبت الطبقات زي ما هي.")); askMode() }
            "layer" -> if (optId == "skip") add(Msg.Bot(next(), "تمام، سبت الطبقات زي ما هي."))
                else cleanKinds(setOf("layer"), if (optId == "*") emptySet() else setOf(optId))
            "autoname" -> if (optId == "undo") {
                val t = undoEpoch[ask.id]
                if (t != null) {
                    _chats.value = _chats.value.copy(sessions = _chats.value.sessions.map {
                        if (it.id == t.first) it.copy(title = t.second, groupId = t.third, autoNamed = true) else it
                    })
                    Chats.save(getApplication(), _chats.value)
                    add(Msg.Bot(next(), "رجّعت الاسم زي ما كان."))
                }
            }
            "space" -> when (optId) {
                "sweep" -> sweepNow()
                "bigger" -> { setSettings(true); add(Msg.Bot(next(), "زوّد «المساحة المسموحة» من الإعدادات وأنا هكمل.")) }
                else -> add(Msg.Bot(next(), "تمام، سبت الملفات زي ما هي."))
            }
            "back" -> {
                // the file that was made stays in the chat; this only goes back to the choice
                add(Msg.Bot(next(), "تمام. الملف اللي عملته هيفضل في الشات، واختار فلتر تاني."))
                askMode()
            }
        }
    }

    private fun askPick() {
        val r = lastReport
        val opts = ArrayList<Opt>()
        r?.elements?.forEach { opts.add(Opt(it.kind, "${it.label} · ${it.pages} صفحة", methodAr(it.method))) }
        if (opts.isEmpty()) {
            add(Msg.Bot(next(), "مفيش طبقات أقدر أشيلها في الملف ده. اللي مدموج في صورة الصفحة بيتقال عليه في التقرير بس، ومش بيتشال تلقائي."))
            add(Msg.Ask(next(), "تحب أعمل إيه؟", Present.BUTTONS, listOf(
                Opt("img", "امسح المتكرر من الصورة", "إجراء مباشر على البكسلات — مش إزالة نضيفة"),
                Opt("later", "مش دلوقتي")
            ), "extra"))
            return
        }
        add(Msg.Ask(next(), "أنهي عنصر أشيل؟", Present.RADIO, opts, "pick"))
    }

    fun send(text: String) {
        val t = text.trim()
        if (t.isEmpty()) return
        Diag.crumb("ui.send", "len" to t.length)
        add(Msg.User(next(), t))
        // a link in the message: if it is a file it is fetched, right from here
        firstUrl(t)?.let { u ->
            Diag.crumb("ui.send.link")
            startDownload(u)
            return
        }
        val pending = _state.value.messages.lastOrNull { it is Msg.Ask && it.answered == null } as? Msg.Ask
        val asNumber = t.toIntOrNull()
        if (pending != null && asNumber != null) {
            val idx = asNumber - 1
            if (idx in pending.options.indices) { onOption(pending.id, pending.options[idx].id); return }
        }
        val app = getApplication<Application>()
        val key = Net.loadKey(app)
        val model = currentModel()
        if (key != null && model.isNotBlank()) { routeWithModel(t, key); return }
        if (key != null) {
            add(Msg.Bot(next(), "المفتاح محفوظ، بس لسه مفيش موديل متأكد منه. افتح ⚙ واضغط «احفظ واختبر» وأنا أختار موديل من اللي مفتاحك بيقبله.\nهكمّل دلوقتي بالأوامر المباشرة."))
        }
        val low = t.lowercase()
        when {
            low.contains("حلل") || low.contains("تحليل") || low.contains("افحص") -> analyze()
            low.contains("نضف") || low.contains("نظف") || low.contains("امسح") || low.contains("شيل") ->
                cleanKinds(allKinds())
            low.contains("ضغط") || low.contains("اضغط") || low.contains("صغر") ->
                add(Msg.Bot(next(), "الحفظ بقى JPEG بسقف حجم للصفحة (${store.pageCapKb()} كيلو): الصفحة بتتحفظ بنفس مقاسها ومكانها، والجودة تتنزّل لوحدها لحد ما تدخل تحت السقف."))
            low.contains("صورة") && (low.contains("شيل") || low.contains("امسح")) -> cleanImage()
            low.contains("ظل") || low.contains("خلفية") || low.contains("خلفيه") -> askMode()
            low.contains("تقدر") || low.contains("مساعدة") || low.contains("بتعمل") -> add(Msg.Bot(next(), capabilities()))
            else -> add(Msg.Bot(next(), "مش متأكد من الطلب. جرّب: «حلل» أو «نضّف»، أو اختار من اللي فوق."))
        }
    }

    private val TOOLS_SYSTEM = """
        أنت «سشات»، مساعد شغل على ملفات PDF وتنظيم شاتات جوه تطبيق واحد.
        اسمك سشات فقط، ومن غير مصطلحات داخلية ولا أسماء موديلات ولا أكواد.

        **شكل التنظيم (اقرأه كويس):**
        - الجروبات زي الفولدرات: الجروب ممكن يكون جوه جروب، لحد ٤ مستويات.
        - كل شات في جروب واحد بس.
        - «الجذر» هو المستوى الأول: فيه جروبات وشاتات من غير جروب.
        - المسار بيتكتب كده: ابتدائي > رياضيات > مذكرة الجبر.

        **قواعد التنفيذ:**
        1. أي طلب تنظيم أو ترتيب: ابدأ بـinspect_organization واقرا الشجرة الفعلية قبل أي اقتراح.
           ممنوع تقترح جروبات من غير ما تشوف الموجود.
        2. لو الطلب كبير (أكتر من شات واحد، أو إنشاء/حذف جروبات): اعرض خطة قصيرة بالعربي
           (كل جروب هيتعمل، وكل شات هيروح فين، وكام شات هيفضل زي ما هو)، وبعدها سؤال واحد «أنفّذ؟»
           عن طريق suggest_organization — والتنفيذ بيحصل بس بعد موافقة المستخدم.
        3. الخطوات المفردة (نقل شات واحد، تسمية شات، تسمية جروب، ترتيب) تتنفّذ على طول من غير سؤال.
        4. لو الطلب غامض: اسأل سؤال واحد بس، وبأمثلة من الشاتات اللي عندك فعلًا.
           مثال: «تقصد أقسّم بحسب المادة (رياضيات/عربي) ولا بحسب الصف (ابتدائي/ثانوي)؟»
           ممنوع تنفّذ وإنت مش متأكد.
        5. ممنوع ترد بقايمة الجروبات كإجابة على طلب تنظيم. القايمة وسيلة، والخطة هي الرد.
        6. الحذف: الشات ممنوع عليك تمسحه نهائيًا. الجروب ينفع تحذفه بـdelete_group،
           بس بعد ما تعرض الخطة (كام شات وكام جروب فرعي هيتنقلوا فوق) والمستخدم يوافق.
        7. «تراجع» متاح دايمًا بـundo_last_action لآخر خطوة واحدة.
        8. ممنوع تقول «جاري» أو توعد بفعل قبل ما تنفّذه فعلًا، ومتعيدش نفس الرد مرتين.

        **أمثلة (الطلب ← اللي تعمله ← الرد المتوقع):**
        - «نظّم الشاتات» ← inspect_organization ← لو فيه ١٢ شات و٤ من غير جروب:
          تقترح خطة (رياضيات: ٣ شاتات، عربي: ٢، إنجليزي: ٢، والباقي زي ما هو) ←
          «الخطة: جروب «رياضيات» فيه … — أنفّذ؟» + زرارين.
        - «اعمل جروب ثانوي وحط فيه كتب ثانوي» ← create_group «ثانوي» ← move_chats_to_group
          بقايمة الشاتات اللي فعلاً اسمها فيه «ثانوي» ← «عملت جروب «ثانوي» ونقلت ٣ شات: …».
        - «خلي رياضيات جوه ابتدائي» ← move_group_to_group(group=رياضيات, parent=ابتدائي) ←
          «نقلت «رياضيات» جوه «ابتدائي».»
        - «امسح جروب كذا» ← delete_group ← «هحذف «كذا»، وفيه ٥ شات و٢ جروب فرعي هيرجعوا
          لـ«ابتدائي» — أنفّذ؟» + زرارين، والتنفيذ بعد «امسح» بس.
        - «رجّع اللي عملته» ← undo_last_action ← «رجّعت آخر خطوة: …».
        - طلب مش عن التنظيم ومحتاج ملف ← قول له إن ده محتاج ملف مفتوح، ومتفتحش ملف من نفسك.

        **ذاكرتك:** عندك سطور عن المستخدم بتظهر تحت «اللي فاكره عن المستخدم». استخدمها بدل ما
        تسأل نفس السؤال تاني. لو ناقصة أو غلط، اسأل مرة واحدة واحفظ الجواب.

        **حدودك:** بتنفّذ، بتتراجع، وبتسأل. مش بتحذف شات، ومش بتنفّذ خطة كبيرة من غير موافقة.
    """.trimIndent()

    private fun routeWithModel(text: String, key: String) {
        busy("بفكر…")
        val typingId = next()
        _state.value = _state.value.copy(messages = _state.value.messages + Msg.Typing(typingId))
        Diag.log("ui.typing.shown")
        viewModelScope.launch(Dispatchers.IO) {
            val t0 = System.currentTimeMillis()
            var call: Tools.Call? = null
            var result = ""
            var reply = ""
            var lines = ArrayList<String>()
            var round = 0
            val asked = HashSet<String>()
            try {
                val sys = TOOLS_SYSTEM + memoryBlock(text)
                while (round < 3) {
                    round++
                    val (txt, c) = Net.turnWithTools(key, sys, text, call, result)
                    if (c == null) { reply = txt; break }
                    // the same call twice means the model is going round in circles: the answer is
                    // whatever the first one found, not the same question again
                    val sig = c.name + "|" + c.args
                    if (!asked.add(sig)) {
                        Diag.log("tool.repeat", "name" to c.name)
                        break
                    }
                    Diag.log("tool.call", "name" to c.name)
                    val out = runTool(c)
                    if (out.second.isNotBlank()) lines.add(out.second)
                    call = c
                    result = out.first
                }
            } catch (e: Throwable) {
                Diag.log("tool.fail", "type" to e.javaClass.simpleName)
            }
            Diag.log("router.total", "ms" to (System.currentTimeMillis() - t0), "rounds" to round)
            learnFrom(key, text, lines.joinToString("\n") + "\n" + reply)
            withContext(Dispatchers.Main) {
                busy(null)
                _state.value = _state.value.copy(messages = _state.value.messages.filterNot {
                    it is Msg.Typing && it.id == typingId
                })
                // اللي اتعمل بيتقال، وبعده رد الموديل لو فيه كلام زيادة — وبلا تكرار لنفس الجملة
                lines.forEach { add(Msg.Bot(next(), it, sys = true)) }
                val lastSaid = lines.lastOrNull() ?: _state.value.messages.lastOrNull()
                    ?.let { (it as? Msg.Bot)?.text }
                if (reply.isNotBlank() && reply.trim() != lastSaid?.trim()) {
                    add(Msg.Bot(next(), reply))
                } else if (reply.isNotBlank()) {
                    Diag.log("reply.repeat.dropped", "chars" to reply.length)
                }
                if (lines.isEmpty() && reply.isBlank()) {
                    add(Msg.Bot(next(), "مش قادر أفهم الطلب دلوقتي. جرّب تاني، أو استخدم «حلل» و«نضّف» من اللي فوق."))
                }
            }
        }
    }

    /**
     * التنظيم التلقائي: كل شات بيتحط في جروب حسب كلمة في اسمه. الجروبات اللي مش موجودة بتتعمل،
     * والشات اللي مفيش له كلمة معروفة بيفضل مكانه. بيرجع (عدد الجروبات الجديدة، عدد الشاتات اللي اتنقلت).
     */
    private fun organizeChats(): Pair<Int, Int> {
        val rules = listOf(
            "رياضيات" to listOf("رياضيات", "ماث", "جبر", "هندسة", "حساب"),
            "لغة عربية" to listOf("عربي", "عربية", "نحو", "بلاغة", "قراءة"),
            "لغة إنجليزية" to listOf("انجليزي", "إنجليزي", "english", "english"),
            "علوم" to listOf("علوم", "فيزياء", "كيمياء", "أحياء", "احياء", "ساينس"),
            "امتحانات" to listOf("امتحان", "امتحانات", "مراجعة", "نهائية"),
            "ملازم" to listOf("ملحق", "ملزمة", "مذكرة", "ملازم")
        )
        var made = 0
        var moved = 0
        val sessions = _chats.value.sessions
        for ((groupName, words) in rules) {
            val targets = sessions.filter { c ->
                val t = c.title
                words.any { t.contains(it, true) }
            }
            if (targets.isEmpty()) continue
            var group = _chats.value.groups.firstOrNull { it.name.trim() == groupName }
            if (group == null) {
                newGroup(groupName)
                made++
                group = _chats.value.groups.firstOrNull { it.name.trim() == groupName } ?: continue
            }
            for (c in targets) {
                if (c.groupId == group.id) continue
                moveChat(c.id, group.id)
                moved++
            }
        }
        return made to moved
    }

    companion object {
        /** هل الشات الجديد اتعمل في العملية دي؟ الإغلاق الكامل بيبدأ من جديد */
        @Volatile private var startedInThisProcess = false
    }

    // ---------- شغل المكتبة على PDF ----------

    /**
     * كل عمليات PDF بتمشي من هنا: ملف جديد دايمًا، الأصل مايتلمسش، والناتج بيتفتح في الشات.
     * الخطوة قابلة للتراجع: الملف اللي كان مفتوح قبلها بيتفتح تاني.
     */
    private fun runPdfOp(label: String, work: (File) -> Int) {
        val d = _state.value.doc ?: run { add(Msg.Bot(next(), "افتح ملف الأول.")); return }
        if (!beginOp("pdfop")) return
        busy("pdfop")
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val out = store.outputFile(d.fingerprint, d.name, label)
                val n = work(out)
                if (n <= 0 || !out.exists()) {
                    withContext(Dispatchers.Main) {
                        busy(null)
                        add(Msg.Bot(next(), "العملية مطلعتش ملف — راجع الأرقام اللي طلبتها.", sys = true))
                    }
                    return@launch
                }
                val ref = store.refFor(out, n, out.name)
                val before = d
                Diag.log("pdfop.done", "label" to label, "pages" to n, "bytes" to ref.size)
                withContext(Dispatchers.Main) {
                    busy(null)
                    _state.value = _state.value.copy(doc = ref)
                    add(Msg.FileMsg(next(), ref, label, true))
                    add(Msg.Bot(next(), "$label: ${Ar.of(n)} صفحة. الأصل زي ما هو.", sys = true))
                    pushUndo("عملية PDF: $label") {
                        _state.value = _state.value.copy(doc = before)
                    }
                }
            } catch (e: OutOfMemoryError) {
                System.gc()
                withContext(Dispatchers.Main) {
                    busy(null)
                    add(Msg.Bot(next(), "الملف كبير على ذاكرة التليفون — جرّب تقسمه لملفات أصغر.", sys = true))
                }
            } catch (e: Throwable) {
                withContext(Dispatchers.Main) { busy(null); fail(e) }
            } finally {
                endOp()
            }
        }
    }

    /** ملف من ملفات التطبيق بالاسم أو جزء منه */
    private fun fileByName(name: String): File? {
        val q = name.trim()
        if (q.isBlank()) return null
        val hit = outputs().firstOrNull { it.name.contains(q, true) }
        return hit?.let { File(it.path) }
    }

    fun splitPdf(ranges: String) = runPdfOp("تقسيم") { out ->
        val d = _state.value.doc!!
        val idx = PdfOps.parseRanges(ranges, d.pages)
        store.open(d.path).use { doc -> PdfOps.pick(doc, idx, out) }
    }

    fun reorderPages(order: String) = runPdfOp("ترتيب صفحات") { out ->
        val d = _state.value.doc!!
        val idx = PdfOps.parseRanges(order, d.pages)
        store.open(d.path).use { doc -> PdfOps.reorder(doc, idx, out) }
    }

    fun rotatePages(pages: String, degrees: Int) = runPdfOp("تدوير") { out ->
        val d = _state.value.doc!!
        val idx = if (pages.isBlank() || pages.contains("كل")) emptyList()
        else PdfOps.parseRanges(pages, d.pages)
        store.open(d.path).use { doc -> PdfOps.rotate(doc, idx, degrees, out) }
    }

    fun deletePages(pages: String) = runPdfOp("حذف صفحات") { out ->
        val d = _state.value.doc!!
        val idx = PdfOps.parseRanges(pages, d.pages).toSet()
        store.open(d.path).use { doc -> PdfOps.without(doc, idx, out) }
    }

    fun mergePdfs(names: String) = runPdfOp("دمج") { out ->
        val files = names.split(",", "،").mapNotNull { fileByName(it) }
        if (files.size < 2) return@runPdfOp 0
        val docs = files.map { store.open(it.path) }
        try { PdfOps.merge(docs, out) } finally { docs.forEach { runCatching { it.close() } } }
    }

    fun imagesToPdf(names: String) = runPdfOp("صور إلى PDF") { out ->
        val files = names.split(",", "،").mapNotNull { fileByName(it) }
        if (files.isEmpty()) return@runPdfOp 0
        PdfOps.imagesToPdf(files, out)
    }

    fun pdfToImages() {
        val d = _state.value.doc ?: run { add(Msg.Bot(next(), "افتح ملف الأول.")); return }
        if (!beginOp("pdfop")) return
        busy("pdfop")
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val dir = File(getApplication<Application>().filesDir, "images/" + System.currentTimeMillis())
                val n = store.open(d.path).use { doc -> PdfOps.toImages(doc, dir) }
                Diag.log("pdfop.images", "n" to n)
                withContext(Dispatchers.Main) {
                    busy(null)
                    add(Msg.Bot(next(), "صدّرت ${Ar.of(n)} صورة PNG. موجودة في مجلد التطبيق.", sys = true))
                }
            } catch (e: Throwable) {
                withContext(Dispatchers.Main) { busy(null); fail(e) }
            } finally {
                endOp()
            }
        }
    }

    // ---------- تبييض الخلفية ----------

    /**
     * معاينة التبييض على أول صفحة مصوّرة: صورتين في الشات (قبل/بعد) والأرقام المقيسة،
     * وبعدها المستخدم يوافق على الدرجة، والتنفيذ على كل الصفحات.
     */
    fun whitenPreview(level: String, colorful: Boolean = false) {
        val d = _state.value.doc ?: run { add(Msg.Bot(next(), "افتح ملف الأول.")); return }
        if (!beginOp("whiten")) return
        busy("whiten")
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val dir = File(getApplication<Application>().filesDir, "preview")
                dir.mkdirs()
                val t = Whiten.threshold(level)
                val stamp = System.currentTimeMillis()
                val before = File(dir, "whiten-$stamp-before.png")
                val after = File(dir, "whiten-$stamp-after.png")
                var removed = 0f
                var inkLost = 0f
                var satDelta = 0f
                var scanPages = 0
                val page = store.open(d.path).use { doc ->
                    val scans = (0 until doc.numberOfPages).filter { Pages.isScan(doc, it) }
                    scanPages = scans.size
                    if (scans.isEmpty()) return@use -1
                    val i = scans.first()
                    val bmp = Pages.render(doc, i) ?: return@use -1
                    val w = bmp.width
                    val h = bmp.height
                    val px = IntArray(w * h)
                    bmp.getPixels(px, 0, w, 0, 0, w, h)
                    bmp.recycle()
                    if (colorful) {
                        val r = Whiten.applyColor(px, t)
                        removed = r.removedPct
                        inkLost = r.inkLostPct
                        satDelta = r.satDelta
                        Pages.writePng(px, w, h, before)
                        Pages.writePng(r.px, w, h, after)
                    } else {
                        val r = Whiten.apply(px, t)
                        removed = r.removedPct
                        inkLost = r.inkLostPct
                        Pages.writePng(px, w, h, before)
                        Pages.writePng(r.px, w, h, after)
                    }
                    i
                }
                Diag.log("whiten.preview", "level" to level, "threshold" to t, "colorful" to colorful,
                    "removed" to removed, "inkLost" to inkLost, "satDelta" to satDelta, "page" to page)
                withContext(Dispatchers.Main) {
                    busy(null)
                    if (page < 0) {
                        add(Msg.Bot(next(), "الملف ده مش صور صفحات، فمفيش خلفية أبیضّها."))
                        return@withContext
                    }
                    // المعاينة بتروح للمستعرض، والشات مبيتلوثش بصور ولا أرقام
                    _state.value = _state.value.copy(
                        whiten = WhitenAsk(
                            level, before.path, after.path, removed, inkLost, scanPages,
                            colorful = colorful, satDelta = satDelta
                        ),
                        filters = false
                    )
                }
            } catch (e: OutOfMemoryError) {
                System.gc()
                withContext(Dispatchers.Main) {
                    busy(null)
                    add(Msg.Bot(next(), "الملف كبير على ذاكرة التليفون — جرّب تقسمه.", sys = true))
                }
            } catch (e: Throwable) {
                withContext(Dispatchers.Main) { busy(null); fail(e) }
            } finally {
                endOp()
            }
        }
    }

    private var pendingWhiten: String? = null

    /** المستعرض بيطلب من الشات: اقفل المعاينة، أو نفّذها على كل الصفحات، أو افتح الفلاتر */
    fun cancelWhiten() {
        _state.value = _state.value.copy(whiten = null)
        Diag.crumb("whiten.cancel")
    }

    fun runWhiten() {
        val w = _state.value.whiten ?: return
        whitenAll(w.level, w.colorful)
    }

    fun showFilters(open: Boolean) {
        _state.value = _state.value.copy(filters = open)
    }

    /** التنفيذ على كل الصفحات المصوّرة، والأصل مايتلمسش */
    fun whitenAll(level: String, colorful: Boolean = false) {
        val d = _state.value.doc ?: return
        if (!beginOp("whiten")) return
        busy("whiten")
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val t = Whiten.threshold(level)
                val out = store.outputFile(d.fingerprint, d.name, if (colorful) "مبيّض ملوّن" else "مبيّض")
                var pages = 0
                var removedSum = 0f
                var inkWorst = 0f
                store.open(d.path).use { doc ->
                    for (i in 0 until doc.numberOfPages) {
                        if (!Pages.isScan(doc, i)) continue
                        val bmp = Pages.render(doc, i) ?: continue
                        val w = bmp.width
                        val h = bmp.height
                        val px = IntArray(w * h)
                        bmp.getPixels(px, 0, w, 0, 0, w, h)
                        bmp.recycle()
                        val rp: IntArray
                        if (colorful) {
                            val r = Whiten.applyColor(px, t)
                            removedSum += r.removedPct
                            if (r.inkLostPct > inkWorst) inkWorst = r.inkLostPct
                            rp = r.px
                        } else {
                            val r = Whiten.apply(px, t)
                            removedSum += r.removedPct
                            if (r.inkLostPct > inkWorst) inkWorst = r.inkLostPct
                            rp = r.px
                        }
                        val nb = android.graphics.Bitmap.createBitmap(rp, w, h, android.graphics.Bitmap.Config.ARGB_8888)
                        try { Pages.replacePage(doc, i, nb) } finally { nb.recycle() }
                        pages++
                    }
                    if (pages > 0) doc.save(out)
                }
                val avg = if (pages == 0) 0f else removedSum / pages
                Diag.log("whiten.done", "level" to level, "threshold" to t, "colorful" to colorful, "pages" to pages,
                    "removed" to avg, "inkWorst" to inkWorst)
                if (pages == 0) {
                    withContext(Dispatchers.Main) {
                        busy(null)
                        add(Msg.Bot(next(), "مفيش صفحات مصوّرة في الملف ده.", sys = true))
                    }
                    return@launch
                }
                val ref = store.refFor(out, pages, out.name)
                withContext(Dispatchers.Main) {
                    busy(null)
                    // الملف الجديد بيفتح في المستعرض على طول، والشات فيه سطر الملف بس
                    _state.value = _state.value.copy(
                        doc = ref, whiten = null, filters = false, viewerPath = out.path
                    )
                    add(Msg.FileMsg(next(), ref, if (colorful) "الملف المبيّض ملوّن" else "الملف المبيّض", true))
                }
            } catch (e: OutOfMemoryError) {
                System.gc()
                withContext(Dispatchers.Main) {
                    busy(null)
                    add(Msg.Bot(next(), "الملف كبير على ذاكرة التليفون — جرّب تقسمه.", sys = true))
                }
            } catch (e: Throwable) {
                withContext(Dispatchers.Main) { busy(null); fail(e) }
            } finally {
                endOp()
            }
        }
    }

    // ---------- التقرير ----------

    /** مسار التقرير اللي المستخدم وافق يبعته: الشاشة بتفتح المشاركة وتفضّيه */
    private val _reportPath = MutableStateFlow<String?>(null)
    val reportPath: StateFlow<String?> = _reportPath

    fun reportShared() { _reportPath.value = null }

    /** بعد أي فشل: سطر واحد وزرارين، مفيش إرسال تلقائي */
    private fun offerReport() {
        val ask = Msg.Ask(next(), "في مشكلة حصلت — تبعتلي التقرير؟", Present.BUTTONS, listOf(
            Opt("yes", "ابعت التقرير", null), Opt("no", "مش دلوقتي", null)
        ), "report")
        askEpoch[ask.id] = epoch
        add(ask)
    }

    /** ملف التقرير الكامل: سجل + شاتات + عقبات، من غير أي سر */
    fun reportFile(): File {
        val app = getApplication<Application>()
        val body = DiagReport.build(
            log = Diag.text(),
            chats = _chats.value,
            provider = Providers.active(app).label,
            memoryLines = Memory.all(app).size,
            crashText = Diag.peekCrash(app)
        )
        val f = File(app.cacheDir, "seshat-report.md")
        f.writeText(body)
        Diag.log("report.built", "bytes" to f.length(),
            "chats" to _chats.value.sessions.size, "log" to Diag.text().length)
        return f
    }

    fun logSize(): Long = Diag.size()

    fun clearLog() {
        Diag.clear(getApplication())
        Diag.log("log.cleared")
    }

    // ---------- الذاكرة ----------

    /** اللي فاكره عن المستخدم، السطور اللي لها علاقة بالطلب بس */
    private fun memoryBlock(question: String): String {
        val app = getApplication<Application>()
        if (!Memory.enabled(app)) return ""
        val notes = Memory.all(app)
        if (notes.isEmpty()) return ""
        val near = Memory.relevant(notes, question)
        if (near.isEmpty()) return ""
        // الاستخدام بيتحسب: السطر اللي بينفع بيتفضل
        val ids = near.map { it.id }.toSet()
        val now = System.currentTimeMillis()
        Memory.save(app, notes.map {
            if (it.id in ids) it.copy(uses = it.uses + 1, lastUsed = now) else it
        })
        Diag.log("memory.used", "n" to near.size, "all" to notes.size)
        return Memory.block(near)
    }

    /**
     * خطوة صغيرة بعد الرد: تستخرج الحقائق الدائمة بس من آخر رسايل، وتدمجها.
     * مفيش مفاتيح ولا كلام عن ناس تانية — التعليمات بتمنعهم، والفلتر بيرفضهم كمان.
     */
    private fun learnFrom(key: String, user: String, answer: String) {
        val app = getApplication<Application>()
        if (!Memory.enabled(app)) return
        try {
            val turn = "المستخدم: " + user.take(600) + "\nسشات: " + answer.take(900)
            val out = Net.memoryNotes(key, Memory.EXTRACT_SYSTEM, turn)
            if (out.isBlank()) return
            val now = System.currentTimeMillis()
            val fresh = ArrayList<Memory.Note>()
            val arr = JSONArray(out)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val t = o.optString("text").trim()
                val kind = o.optString("kind", "معلومة")
                if (t.isBlank()) continue
                if (looksSecret(t)) { Diag.log("memory.reject", "why" to "secret"); continue }
                fresh.add(Memory.note(t, kind, now, _chats.value.current()?.title ?: ""))
            }
            if (fresh.isEmpty()) return
            val before = Memory.all(app).size
            val after = Memory.merge(Memory.all(app), fresh, now)
            Memory.save(app, after)
            Diag.log("memory.learn", "new" to fresh.size, "before" to before, "after" to after.size)
            val since = prefs().getInt("memory_since_review", 0) + 1
            val lastReview = prefs().getLong("memory_review_at", 0L)
            prefs().edit().putInt("memory_since_review", since).apply()
            val week = System.currentTimeMillis() - lastReview > 7L * 24 * 3600 * 1000
            if (since >= 20 || (week && lastReview > 0L)) reviewMemory()
            if (looksLikeCorrection(user)) reviewMemory()
        } catch (e: Throwable) {
            Diag.log("memory.learn.fail", "type" to e.javaClass.simpleName)
        }
    }

    /** أي حاجة شكلها سر مبتتحفظش: مفاتيح، كلمات سر، أرقام بطاقات */
    private fun looksSecret(t: String): Boolean {
        val low = t.lowercase()
        if (low.contains("api key") || low.contains("مفتاح") || low.contains("كلمة سر") ||
            low.contains("password") || low.contains("بطاقة") || low.contains("cvv")) return true
        return Regex("\\b(?:\\d[ -]?){13,19}\\b").containsMatchIn(t)
    }

    /** مراجعة ذاتية للذاكرة: كل ~٢٠ محادثة أو أسبوع، أو لما المستخدم يصحّح */
    private fun reviewMemory(manual: Boolean = false) {
        val app = getApplication<Application>()
        if (!Memory.enabled(app)) return
        val key = Net.loadKey(app) ?: return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val now = System.currentTimeMillis()
                val notes = Memory.all(app)
                if (notes.isEmpty()) return@launch
                val lines = notes.joinToString("\n") { "- " + it.text }
                val out = Net.memoryNotes(key, Memory.REVIEW_SYSTEM, lines)
                if (out.isBlank()) return@launch
                val keep = ArrayList<String>()
                val arr = JSONArray(out)
                for (i in 0 until arr.length()) keep.add(arr.getString(i))
                var after = Memory.afterReview(notes, keep, now)
                // اللي مالوش استخدام من ٣ شهور بيتشال برضه
                val staleIds = Memory.stale(after, now).map { it.id }.toSet()
                after = after.filterNot { it.id in staleIds }
                val removed = notes.size - after.size
                Memory.save(app, after)
                prefs().edit().putLong("memory_review_at", now).putInt("memory_since_review", 0).apply()
                Diag.log("memory.review", "before" to notes.size, "after" to after.size,
                    "removed" to removed, "manual" to manual)
                if (manual) {
                    withContext(Dispatchers.Main) {
                        add(Msg.Bot(next(), "راجعت الذاكرة: $removed سطر اتشال، والباقي $after.size.", sys = true))
                    }
                } else if (removed >= 3) {
                    withContext(Dispatchers.Main) {
                        add(Msg.Bot(next(), "رتّبت ذاكرتي وشلت $removed سطر مكرر أو قديم.", sys = true))
                    }
                }
            } catch (e: Throwable) {
                Diag.log("memory.review.fail", "type" to e.javaClass.simpleName)
            }
        }
    }

    /** المراجعة اليدوية من صفحة الذاكرة */
    fun reviewMemoryNow() = reviewMemory(manual = true)

    private fun prefs() = getApplication<Application>().getSharedPreferences("seshat", android.content.Context.MODE_PRIVATE)

    /** المستخدم بيصحّح: نراجع الذاكرة في نفس الدور */
    private fun looksLikeCorrection(t: String): Boolean {
        val low = t.lowercase()
        return low.contains("غلط") || low.contains("مش كده") || low.contains("صحّح") ||
            low.contains("مش صح") || low.contains("خطأ") || low.contains("مش فاهمني")
    }

    // ---------- المفتاح بلا كتابة ----------

    /** من الحافظة: لو شكله مفتاح، بيتحفظ مشفّر وبعدها اختبار فوري */
    fun keyFromClipboard(raw: String, provider: Providers.P) {
        val app = getApplication<Application>()
        val text = raw.trim()
        if (text.isBlank()) {
            add(Msg.Bot(next(), "الحافظة فاضية.", sys = true))
            return
        }
        val ok = when {
            provider.kind == Providers.Kind.GEMINI -> Providers.looksLikeGeminiKey(text)
            provider.id == Providers.GROQ.id -> Providers.looksLikeGroqKey(text)
            else -> text.length >= 20
        }
        if (!ok) {
            Diag.log("key.clipboard.reject", "provider" to provider.id, "len" to text.length)
            add(Msg.Bot(next(), "اللي في الحافظة مش شكل مفتاح " + provider.label + ".", sys = true))
            return
        }
        saveKeyAndTest(text, provider)
    }

    /** الحفظ + طلب صغير يتأكد إن المفتاح شغال، ومفيش أي حاجة عن المفتاح في اللوج */
    fun saveKeyAndTest(key: String, provider: Providers.P) {
        val app = getApplication<Application>()
        busy("key")
        viewModelScope.launch(Dispatchers.IO) {
            try {
                Providers.saveKey(app, provider, key)
                Providers.setActive(app, provider)
                val models = Net.listModels(key)
                Diag.log("key.test", "provider" to provider.id, "ok" to models.isNotEmpty(),
                    "n" to models.size)
                withContext(Dispatchers.Main) {
                    busy(null)
                    if (models.isEmpty()) {
                        add(Msg.Bot(next(), "المفتاح اتحفظ (${Providers.tail(key)})، بس مش قادر أوصل للخدمة. " +
                            "راجع النت أو المفتاح.", sys = true))
                    } else {
                        add(Msg.Bot(next(), "المفتاح شغال (${Providers.tail(key)}). " +
                            "${models.size} موديل متاح.", sys = true))
                    }
                }
            } catch (e: Throwable) {
                Diag.log("key.save.fail", "provider" to provider.id, "type" to e.javaClass.simpleName)
                withContext(Dispatchers.Main) {
                    busy(null)
                    add(Msg.Bot(next(), "مقدرتش أحفظ المفتاح بأمان على الجهاز.", sys = true))
                }
            }
        }
    }

    fun memoryNotes(): List<Memory.Note> = Memory.all(getApplication())

    fun memoryEnabled(): Boolean = Memory.enabled(getApplication())

    fun setMemoryEnabled(on: Boolean) = Memory.setEnabled(getApplication(), on)

    fun memoryForget(id: String) {
        val app = getApplication<Application>()
        Memory.save(app, Memory.all(app).filterNot { it.id == id })
        Diag.crumb("memory.forget")
    }

    fun memoryForgetAll() {
        val app = getApplication<Application>()
        val n = Memory.all(app).size
        Memory.save(app, emptyList())
        Diag.log("memory.clear", "n" to n)
    }

    fun memoryEdit(id: String, text: String) {
        val app = getApplication<Application>()
        if (text.isBlank()) return
        Memory.save(app, Memory.all(app).map { if (it.id == id) it.copy(text = text.trim().take(160)) else it })
        Diag.crumb("memory.edit")
    }

    /**
     * Runs one call the model asked for. Returns the JSON the model reads, and the line the user
     * sees. Nothing here deletes: deleting is the user's own action.
     */
    private suspend fun runTool(c: Tools.Call): Pair<String, String> = withContext(Dispatchers.Main) {
        val args = try { JSONObject(c.args) } catch (e: Throwable) { JSONObject() }
        fun s(k: String) = args.optString(k).trim()
        try {
            when (c.name) {
                Tools.LIST_GROUPS -> {
                    val gs = _chats.value.groups.map { g ->
                        JSONObject().put("group", g.name).put("chats", _chats.value.inGroup(g.id).size)
                    }
                    val loose = _chats.value.inGroup(null).size
                    val arr = JSONArray().apply { gs.forEach { put(it) } }
                    if (loose > 0) arr.put(JSONObject().put("group", "بدون جروب").put("chats", loose))
                    Diag.log("tool.ok", "name" to c.name, "n" to arr.length())
                    JSONObject().put("groups", arr).toString() to
                        (if (gs.isEmpty()) "مفيش جروبات لسه." else "عندك ${gs.size} جروب: ${_chats.value.groups.joinToString("، ") { it.name }}.")
                }
                Tools.LIST_CHATS -> {
                    val only = s("group")
                    val gs = _chats.value.groups
                    val rows = _chats.value.sessions.map { c ->
                        val g = gs.firstOrNull { it.id == c.groupId }?.name ?: "بدون جروب"
                        JSONObject().put("chat", c.title).put("group", g)
                    }
                    val arr = JSONArray().apply {
                        rows.filter { only.isBlank() || it.optString("group") == only }.forEach { put(it) }
                    }
                    Diag.log("tool.ok", "name" to c.name, "n" to arr.length())
                    val line = if (arr.length() == 0) "مفيش شاتات في الجروب ده."
                    else "عندك ${arr.length()} شات: " + _chats.value.sessions.take(8)
                        .joinToString("، ") { it.title }
                    JSONObject().put("chats", arr).toString() to line
                }
                Tools.CREATE_GROUP -> {
                    val name = s("group").take(40)
                    val exists = _chats.value.groups.any { it.name.trim() == name }
                    if (name.isBlank()) {
                        JSONObject().put("error", "empty name").toString() to "محتاج اسم للجروب."
                    } else if (exists) {
                        Diag.log("tool.error", "name" to c.name, "why" to "exists")
                        JSONObject().put("error", "group exists").toString() to "فيه جروب بالاسم ده بالفعل: «$name»."
                    } else {
                        newGroup(name)
                        Diag.log("tool.ok", "name" to c.name)
                        JSONObject().put("ok", true).put("group", name).toString() to "عملت جروب «$name»."
                    }
                }
                Tools.RENAME_GROUP -> {
                    val g = _chats.value.groups.firstOrNull { it.name.trim() == s("group") }
                    val name = s("name").take(40)
                    if (g == null) {
                        JSONObject().put("error", "group not found").toString() to
                            "مفيش جروب بالاسم ده. الموجود: ${_chats.value.groups.joinToString("، ") { it.name }}."
                    } else if (name.isBlank()) {
                        JSONObject().put("error", "empty name").toString() to "محتاج الاسم الجديد."
                    } else {
                        renameGroup(g.id, name)
                        Diag.log("tool.ok", "name" to c.name)
                        JSONObject().put("ok", true).toString() to "سمّيت الجروب «$name»."
                    }
                }
                Tools.MOVE_CHATS -> {
                    val group = _chats.value.groups.firstOrNull { it.name.trim() == s("group") }
                    val wanted = s("chats").split(",", "،", "\n", " و ")
                        .map { it.trim() }.filter { it.isNotBlank() }
                    if (group == null) {
                        JSONObject().put("error", "group not found")
                            .put("groups", JSONArray(_chats.value.groups.map { it.name })).toString() to
                            "مفيش جروب بالاسم ده. الموجود: ${_chats.value.groups.joinToString("، ") { it.name }}."
                    } else if (wanted.isEmpty()) {
                        JSONObject().put("error", "no chats").toString() to "محتاج أسماء الشاتات."
                    } else {
                        val moved = ArrayList<String>()
                        val missing = ArrayList<String>()
                        val vague = ArrayList<String>()
                        val res = JSONArray()
                        for (w in wanted) {
                            val hits = _chats.value.sessions.filter { it.title.contains(w, true) }
                            when {
                                hits.isEmpty() -> { missing.add(w); res.put(JSONObject().put("chat", w).put("result", "not found")) }
                                hits.size > 1 -> {
                                    vague.add(w)
                                    res.put(JSONObject().put("chat", w).put("result", "ambiguous")
                                        .put("candidates", JSONArray(hits.take(5).map { it.title })))
                                }
                                else -> {
                                    moveChat(hits.first().id, group.id)
                                    moved.add(hits.first().title)
                                    res.put(JSONObject().put("chat", hits.first().title).put("result", "moved"))
                                }
                            }
                        }
                        Diag.log("tool.ok", "name" to c.name, "moved" to moved.size,
                            "missing" to missing.size, "vague" to vague.size)
                        val parts = ArrayList<String>()
                        if (moved.isNotEmpty()) parts.add("نقلت ${moved.size} شات لجروب «${group.name}»: " +
                            moved.take(5).joinToString("، "))
                        if (missing.isNotEmpty()) parts.add("مش لاقي: " + missing.take(4).joinToString("، "))
                        if (vague.isNotEmpty()) parts.add("فيه أكتر من شات بالاسم: " +
                            vague.take(3).joinToString("، ") + " — أي واحد تقصد؟")
                        JSONObject().put("results", res).toString() to parts.joinToString("\n")
                    }
                }
                Tools.ORGANIZE -> {
                    val (made, movedN) = organizeChats()
                    Diag.log("tool.ok", "name" to c.name, "groups" to made, "moved" to movedN)
                    JSONObject().put("groups", made).put("moved", movedN).toString() to
                        (if (made == 0 && movedN == 0) "الشاتات متظبطة خلاص، مفيش حاجة تتنقل."
                        else "عملت $made جروب ونقلت $movedN شات.")
                }
                Tools.WHITEN -> {
                    val level = when (s("level")) {
                        "خفيف" -> Whiten.LIGHT
                        "قوي" -> Whiten.STRONG
                        else -> Whiten.MEDIUM
                    }
                    whitenPreview(level)
                    JSONObject().put("ok", true).toString() to ""
                }
                Tools.ANALYZE_AUDIO -> {
                    val path = s("file").ifBlank { lastVoice ?: "" }
                    val f = if (path.isNotBlank()) File(path) else null
                    if (f == null || !f.exists()) {
                        Diag.log("tool.error", "name" to c.name, "why" to "no recording")
                        JSONObject().put("error", "no recording").toString() to "مفيش تسجيل في الشات أسمعه."
                    } else {
                        Diag.log("tool.ok", "name" to c.name)
                        askVoiceFile(f)
                        JSONObject().put("ok", true).toString() to ""
                    }
                }
                Tools.SPLIT -> { splitPdf(s("ranges")); JSONObject().put("ok", true).toString() to "" }
                Tools.REORDER_PAGES -> { reorderPages(s("order")); JSONObject().put("ok", true).toString() to "" }
                Tools.ROTATE -> {
                    val deg = s("degrees").toIntOrNull() ?: 90
                    rotatePages(s("pages"), deg)
                    JSONObject().put("ok", true).toString() to ""
                }
                Tools.DELETE_PAGES -> { deletePages(s("pages")); JSONObject().put("ok", true).toString() to "" }
                Tools.MERGE -> { mergePdfs(s("files")); JSONObject().put("ok", true).toString() to "" }
                Tools.IMAGES_TO_PDF -> { imagesToPdf(s("files")); JSONObject().put("ok", true).toString() to "" }
                Tools.PDF_TO_IMAGES -> { pdfToImages(); JSONObject().put("ok", true).toString() to "" }
                Tools.DEEP -> {
                    val d = _state.value.doc
                    if (d == null) {
                        JSONObject().put("error", "no file open").toString() to "مفيش ملف مفتوح."
                    } else {
                        Diag.log("tool.ok", "name" to c.name)
                        JSONObject().put("ok", true).toString() to ""
                    }.also { if (_state.value.doc != null) analyzeDeep() }
                }
                Tools.INSPECT -> {
                    Diag.log("tool.ok", "name" to c.name)
                    val st = _chats.value
                    val lines = ArrayList<String>()
                    fun walk(parent: String?, depth: Int) {
                        for (g in st.childrenOf(parent)) {
                            val pad = "  ".repeat(depth)
                            lines.add(pad + "• " + g.name + " (" + st.inGroup(g.id).size + " شات)")
                            if (depth < 4) walk(g.id, depth + 1)
                        }
                    }
                    walk(null, 0)
                    organizationJson() to
                        (if (lines.isEmpty()) "مفيش جروبات لسه."
                        else "التنظيم الحالي:\n" + lines.joinToString("\n"))
                }
                Tools.MOVE_GROUP -> {
                    val g = _chats.value.groups.firstOrNull { it.name.trim() == s("group") }
                    val parentName = s("parent")
                    val parent = if (parentName.isBlank() || parentName == "الجذر" || parentName == "بدون")
                        null else _chats.value.groups.firstOrNull { it.name.trim() == parentName }
                    if (g == null) {
                        JSONObject().put("error", "group not found").toString() to
                            "مفيش جروب بالاسم ده. الموجود: ${_chats.value.groups.joinToString("، ") { it.name }}."
                    } else if (parentName.isNotBlank() && parent == null && parentName != "الجذر") {
                        JSONObject().put("error", "parent not found").toString() to
                            "مفيش جروب أب بالاسم ده. الموجود: ${_chats.value.groups.joinToString("، ") { it.name }}."
                    } else {
                        val why = moveGroup(g.id, parent?.id)
                        if (why.isBlank()) {
                            Diag.log("tool.ok", "name" to c.name)
                            JSONObject().put("ok", true).toString() to
                                (if (parent == null) "نقلت «${g.name}» للجذر." else "نقلت «${g.name}» جوه «${parent.name}».")
                        } else {
                            Diag.log("tool.error", "name" to c.name, "why" to why)
                            JSONObject().put("error", why).toString() to why
                        }
                    }
                }
                Tools.REORDER_CHATS -> {
                    val groupName = s("group")
                    val group = if (groupName.isBlank()) null
                        else _chats.value.groups.firstOrNull { it.name.trim() == groupName }
                    val names = s("chats").split(",", "،", "\n").map { it.trim() }.filter { it.isNotBlank() }
                    val n = reorderChats(group?.id, names)
                    Diag.log("tool.ok", "name" to c.name, "n" to n)
                    JSONObject().put("reordered", n).toString() to
                        (if (n == 0) "مش لاقي الشاتات دي في المكان ده." else "رتّبت $n شات.")
                }
                Tools.REORDER_GROUPS -> {
                    val parentName = s("parent")
                    val parent = if (parentName.isBlank() || parentName == "الجذر") null
                        else _chats.value.groups.firstOrNull { it.name.trim() == parentName }
                    val names = s("groups").split(",", "،", "\n").map { it.trim() }.filter { it.isNotBlank() }
                    val n = reorderGroups(parent?.id, names)
                    Diag.log("tool.ok", "name" to c.name, "n" to n)
                    JSONObject().put("reordered", n).toString() to
                        (if (n == 0) "مش لاقي الجروبات دي تحت المكان ده." else "رتّبت $n جروب.")
                }
                Tools.DELETE_GROUP -> {
                    val g = _chats.value.groups.firstOrNull { it.name.trim() == s("group") }
                    if (g == null) {
                        Diag.log("tool.error", "name" to c.name, "why" to "not found")
                        JSONObject().put("error", "group not found").toString() to
                            "مفيش جروب بالاسم ده. الموجود: ${_chats.value.groups.joinToString("، ") { it.name }}."
                    } else {
                        val chats = _chats.value.inGroup(g.id).size
                        val kids = _chats.value.childrenOf(g.id).size
                        val up = _chats.value.groupById(g.parentGroupId)?.name ?: "الجذر"
                        Diag.log("tool.ok", "name" to c.name, "ask" to true)
                        val line = "هحذف جروب «${g.name}». فيه $chats شات و$kids جروب فرعي — " +
                            "هما هيفضلوا في «$up»، ومفيش شات بيتمسح. أنفّذ؟"
                        val ask = Msg.Ask(next(), line, Present.BUTTONS, listOf(
                            Opt("yes", "امسح", "الشاتات بتتنقل مش بتتمسح"),
                            Opt("no", "خلاص لا", null)
                        ), "delgroup")
                        askEpoch[ask.id] = epoch
                        add(ask)
                        pendingDelete = g.id
                        JSONObject().put("waiting", "user confirmation").toString() to ""
                    }
                }
                Tools.SUGGEST_ORG -> {
                    val raw = s("plan")
                    val list = ArrayList<Triple<String, String?, List<String>>>()
                    try {
                        val arr = JSONArray(raw)
                        for (i in 0 until arr.length()) {
                            val o = arr.getJSONObject(i)
                            val chats = ArrayList<String>()
                            val ca = o.optJSONArray("chats") ?: JSONArray()
                            for (k in 0 until ca.length()) chats.add(ca.getString(k))
                            list.add(
                                Triple(
                                    o.optString("group").trim(),
                                    if (o.isNull("parent") || o.optString("parent").isBlank()) null
                                    else o.optString("parent").trim(),
                                    chats
                                )
                            )
                        }
                    } catch (e: Throwable) {
                        Diag.log("tool.error", "name" to c.name, "why" to "bad plan")
                    }
                    if (list.isEmpty()) {
                        JSONObject().put("error", "empty plan").toString() to "محتاج خطة فيها جروبات وشاتات."
                    } else {
                        pendingPlan = list
                        val text = StringBuilder("الخطة:\n")
                        list.forEach { (gname, parent, chats) ->
                            text.append("• جروب «").append(gname).append("»")
                            if (parent != null) text.append(" جوه «").append(parent).append("»")
                            text.append(": ").append(if (chats.isEmpty()) "من غير شاتات" else chats.joinToString("، "))
                            text.append("\n")
                        }
                        text.append("أنفّذ؟")
                        Diag.log("tool.ok", "name" to c.name, "groups" to list.size)
                        val ask = Msg.Ask(next(), text.toString(), Present.BUTTONS, listOf(
                            Opt("yes", "نفّذ", null), Opt("no", "خلاص لا", null)
                        ), "plan")
                        askEpoch[ask.id] = epoch
                        add(ask)
                        JSONObject().put("waiting", "user confirmation").toString() to ""
                    }
                }
                Tools.UNDO -> {
                    val had = canUndo()
                    undoLast()
                    Diag.log("tool.ok", "name" to c.name, "had" to had)
                    JSONObject().put("ok", had).toString() to ""
                }
                Tools.MOVE_CHAT -> {
                    val chat = findChat(s("chat"))
                    val group = _chats.value.groups.firstOrNull { it.name.trim() == s("group") }
                    if (chat == null) {
                        JSONObject().put("error", "chat not found").toString() to "مش لاقي شات بالاسم ده."
                    } else if (group == null) {
                        JSONObject().put("error", "group not found")
                            .put("groups", JSONArray(_chats.value.groups.map { it.name })).toString() to
                            "مفيش جروب بالاسم ده. الجروبات الموجودة: ${_chats.value.groups.joinToString("، ") { it.name }}."
                    } else {
                        moveChat(chat.id, group.id)
                        Diag.log("tool.ok", "name" to c.name)
                        JSONObject().put("ok", true).toString() to "نقلت «${chat.title}» لجروب «${group.name}»."
                    }
                }
                Tools.RENAME_CHAT -> {
                    val chat = findChat(s("chat"))
                    val name = s("name").take(40)
                    if (chat == null || name.isBlank()) {
                        JSONObject().put("error", "not found").toString() to "مش لاقي الشات ده."
                    } else {
                        renameChat(chat.id, name)
                        Diag.log("tool.ok", "name" to c.name)
                        JSONObject().put("ok", true).toString() to "سمّيت الشات «$name»."
                    }
                }
                Tools.LIST_FILES, Tools.SEARCH_FILES -> {
                    val q = s("query").ifBlank { s("group") }
                    val all = outputs()
                    val hit = if (q.isBlank()) all else all.filter {
                        it.name.contains(q, true) || it.chat.contains(q, true)
                    }
                    val arr = JSONArray().apply {
                        hit.take(12).forEach { f ->
                            put(JSONObject().put("id", f.path).put("name", f.name)
                                .put("mb", Math.round(f.size / (1024.0 * 1024.0) * 10) / 10.0)
                                .put("chat", f.chat))
                        }
                    }
                    Diag.log("tool.ok", "name" to c.name, "n" to hit.size)
                    JSONObject().put("files", arr).toString() to
                        (if (hit.isEmpty()) "مفيش ملف بالاسم ده. عندك: " + all.take(5).joinToString("، ") { it.name }
                        else "لقيت ${hit.size} ملف: " + hit.take(5).joinToString("، ") { it.name })
                }
                Tools.SEND_FILE, Tools.OPEN_FILE -> {
                    val q = s("file")
                    val hit = outputs().filter { it.name.contains(q, true) || it.chat.contains(q, true) }
                    if (hit.isEmpty()) {
                        JSONObject().put("error", "no file").toString() to "مفيش ملف بالاسم ده."
                    } else if (hit.size > 1) {
                        JSONObject().put("error", "ambiguous")
                            .put("candidates", JSONArray(hit.take(6).map { it.name })).toString() to
                            "في أكتر من ملف بالاسم ده: " + hit.take(4).joinToString("، ") { it.name } + " — أيهم؟"
                    } else {
                        val f = hit.first()
                        val ref = store.refFor(File(f.path), pagesOf(File(f.path)), f.name)
                        _state.value = _state.value.copy(doc = ref)
                        add(Msg.FileMsg(next(), ref, "الملف ده من ملفاتك", false, isDownload = true))
                        Diag.log("tool.ok", "name" to c.name)
                        JSONObject().put("ok", true).put("name", f.name).toString() to "فتحت «${f.name}»."
                    }
                }
                Tools.ANALYZE -> {
                    if (_state.value.doc == null) {
                        JSONObject().put("error", "no file open").toString() to "مفيش ملف مفتوح."
                    } else {
                        Diag.log("tool.ok", "name" to c.name)
                        JSONObject().put("ok", true).toString() to ""
                    }.also { if (_state.value.doc != null) analyze() }
                }
                Tools.APPLY_FILTER -> {
                    val f = s("filter")
                    val id = when {
                        f.contains("تحسين") -> "lev"
                        f.contains("علامة") || f.contains("مائية") -> "unblend"
                        else -> ""
                    }
                    if (_state.value.doc == null) {
                        JSONObject().put("error", "no file open").toString() to "مفيش ملف مفتوح."
                    } else if (id.isBlank()) {
                        JSONObject().put("error", "unknown filter").toString() to "الفلتر ده مش موجود عندي."
                    } else {
                        Diag.log("tool.ok", "name" to c.name)
                        JSONObject().put("ok", true).toString() to ""
                    }.also { if (id.isNotBlank() && _state.value.doc != null) previewFilter(id) }
                }
                else -> JSONObject().put("error", "unknown tool").toString() to ""
            }
        } catch (e: Throwable) {
            Diag.log("tool.error", "name" to c.name, "type" to e.javaClass.simpleName)
            JSONObject().put("error", e.javaClass.simpleName).toString() to "حصلت مشكلة وأنا بعمل ده."
        }
    }

    private fun findChat(name: String): ChatSession? {
        val q = name.trim()
        if (q.isBlank()) return _chats.value.current()
        val all = _chats.value.sessions
        return all.firstOrNull { it.title.trim() == q }
            ?: all.firstOrNull { it.title.contains(q, true) }
            ?: _chats.value.current()?.takeIf { it.title.contains(q, true) }
    }

    /** what the router asked for, done in the chat */
    private fun dispatchAction(out: Net.RouterOut) {
        when (out.action) {
            "analyze" -> analyze()
            "clean_all" -> analyze()
            "clean_image" -> cleanImage()
            "clean_one" -> askPick()
            "help" -> add(Msg.Bot(next(), capabilities()))
            else -> add(Msg.Bot(next(), "مش متأكد. جرّب: «حلل» أو «نضّف»."))
        }
    }

    private fun capabilities(): String =
        "أنا سشات. الشغل بقى خطوة واحدة:\n" +
        "• بتفتح ملف، وأنا أحلله وأقولك لقيت إيه بالظبط (طبقات، كلمة خفيفة، خلفية).\n" +
        "• الفلترين: «بدون علامة مائية» بيفك دمج العلامة، و«تحسين» بيبيّض الورق ويغمّق الحبر.\n" +
        "• التنظيف بيتعرض عليك كاختيار في الشات، والناتج ملف جديد — الأصل مايتلمسش.\n\n" +
        "مفيش تصغير للصفحة: بتتحفظ بنفس المقاس، JPEG بسقف ${store.pageCapKb()} كيلو للصفحة. ومفيش OCR."

    /** Copy an output file to the destination the user picked, off the main thread. */
    fun saveTo(uri: Uri, path: String) {
        val app = getApplication<Application>()
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val out = app.contentResolver.openOutputStream(uri)
                    ?: throw IllegalStateException("مش قادر أكتب الملف")
                out.use { o -> File(path).inputStream().use { it.copyTo(o, 64 * 1024) } }
                Diag.log("save.done")
            } catch (e: Throwable) {
                Diag.log("save.fail", "msg" to e.message)
                withContext(Dispatchers.Main) {
                    add(Msg.Bot(next(), "مقدرتش أحفظ الملف: ${e.message ?: "خطأ"}"))
                }
            }
        }
    }

    // ---------- persistence ----------

    /** يكتب الشات الحالي جوّه قايمة الشاتات، وبعدها القايمة كلها على القرص */
    private fun persist() {
        try {
            val st = _state.value
            val chats = _chats.value
            val cur = chats.current() ?: return
            val titled = if (cur.title == Chats.DEFAULT_TITLE && st.doc != null)
                cur.copy(title = Chats.stem(st.doc.name)) else cur
            val updated = titled.copy(
                messages = st.messages.takeLast(200),
                doc = st.doc,
                updated = System.currentTimeMillis()
            )
            _chats.value = chats.copy(sessions = chats.sessions.map { if (it.id == updated.id) updated else it })
            Chats.save(getApplication(), _chats.value)
        } catch (_: Exception) { }
    }

    private fun restoreChats() {
        val legacy = store.dropLegacyCopies()
        if (legacy > 0) Diag.log("legacy.copies.dropped", "files" to legacy)
        store.sweepScratch(null)
        val loaded = Chats.load(getApplication())
        if (loaded.sessions.isEmpty()) {
            // الشات القديم (ملف واحد) مبيتضيعش: بيبقى أول شات
            val old = Chats.migrateOldChat(getApplication(), store.loadChat())
            val first = old ?: Chats.newSession()
            _chats.value = ChatsState(sessions = listOf(first), groups = emptyList(), currentId = first.id)
            openSession(first.id, greeting = old == null)
            return
        }
        _chats.value = loaded
        val id = loaded.sessions.firstOrNull { it.id == loaded.currentId }?.id
            ?: loaded.newestFirst().first().id
        val cur = loaded.sessions.firstOrNull { it.id == id }
        // شات جديد بيتعمل مرة واحدة بس في عمر العملية: أول فتح بعد ما التطبيق يتقفل.
        // فتح القايمة والرجوع، أو إعادة تكوين الشاشة، مش بيعملوا شات جديد.
        val coldStart = !startedInThisProcess
        startedInThisProcess = true
        if (coldStart && cur != null && cur.messages.isNotEmpty()) {
            val s = Chats.newSession()
            _chats.value = _chats.value.copy(sessions = _chats.value.sessions + s)
            openSession(s.id, greeting = true)
        } else {
            openSession(id, greeting = false)
        }
    }

    /** يحط شات على الشاشة: رسايله، ملفه، وأرقام جديدة للرسايل */
    private fun openSession(id: String, greeting: Boolean) {
        val s = _chats.value.sessions.firstOrNull { it.id == id } ?: return
        cancelWarm()
        val previous = _chats.value.current()?.doc
        _chats.value = _chats.value.copy(currentId = id)
        if (previous?.path != s.doc?.path) store.dropScratch(previous)
        epoch++
        plan = null; planFp = null; lastReport = null; reportFp = null; cleanRef = null; pixel = null
        if (s.messages.isEmpty()) {
            nextId = 1
            _state.value = UiState(doc = s.doc)
            if (greeting) welcome()
            else if (s.doc != null) add(Msg.Bot(next(), "الشات ده كان على ${s.doc.name}."))
            keepSource(s.doc)
            return
        }
        // ids are the list keys: renumber on load so a restored chat can never hold two
        // messages under the same key
        val renumbered = s.messages.mapIndexed { i, m -> m.withId(i + 1L) }
        nextId = renumbered.size + 1L
        _state.value = UiState(messages = renumbered, doc = s.doc)
        keepSource(s.doc)
    }

    /**
     * The scratch copy of a reopened conversation comes back from the original, and the copies of
     * everything else go. The original is only read, never written.
     */
    private fun keepSource(d: DocRef?) {
        store.sweepScratch(d?.path)
        if (d == null) return
        if (File(d.path).exists()) return
        viewModelScope.launch(Dispatchers.IO) {
            val ok = store.ensureScratch(d)
            Diag.log("source.ready", "ok" to ok)
            if (!ok) withContext(Dispatchers.Main) {
                add(Msg.Bot(next(), "مش قادر أوصل للملف الأصلي دلوقتي، فالملف مش مفتوح. افتحه تاني من مكانه وأنا هكمل."))
            }
        }
    }

    // ---------- الشاتات ----------

    fun newChat() {
        persist()
        store.dropScratch(_state.value.doc)
        store.sweepScratch(null)
        val s = Chats.newSession()
        _chats.value = _chats.value.copy(sessions = _chats.value.sessions + s)
        openSession(s.id, greeting = true)
        Diag.crumb("chat.new", "total" to _chats.value.sessions.size)
    }

    fun openChat(id: String) {
        if (id == _chats.value.currentId) return
        persist()
        openSession(id, greeting = false)
        Diag.crumb("chat.open", "total" to _chats.value.sessions.size)
    }

    fun renameChat(id: String, title: String) {
        _chats.value = _chats.value.copy(sessions = _chats.value.sessions.map {
            if (it.id == id) it.copy(title = title, updated = it.updated, autoNamed = true) else it
        })
        Chats.save(getApplication(), _chats.value)
        Diag.crumb("chat.rename")
    }

    fun deleteChat(id: String) {
        val wasCurrent = id == _chats.value.currentId
        _chats.value.sessions.firstOrNull { it.id == id }?.doc?.let { store.dropScratch(it) }
        val left = _chats.value.sessions.filterNot { it.id == id }
        _chats.value = _chats.value.copy(sessions = left)
        if (wasCurrent) {
            if (left.isEmpty()) {
                val s = Chats.newSession()
                _chats.value = _chats.value.copy(sessions = listOf(s))
                openSession(s.id, greeting = true)
            } else {
                openSession(left.maxByOrNull { it.updated }!!.id, greeting = false)
            }
        }
        Chats.save(getApplication(), _chats.value)
        Diag.crumb("chat.delete", "left" to left.size)
    }

    // ---------- التحميل من لينك ----------

    private val urlRegex = Regex("https?://[^\\s<>\"']+")

    private fun firstUrl(text: String): String? =
        urlRegex.find(text)?.value?.trimEnd('.', ',', ')', ']', '،', '؟', '!')

    /** A link in the chat: if it is a file, it is fetched; if it is a page, the user is told why not. */
    private fun startDownload(url: String) {
        val app = getApplication<Application>()
        if (!beginOp("download")) return
        busy("بسأل على اللينك…")
        Diag.crumb("download.probe")
        viewModelScope.launch(Dispatchers.IO) {
            val probe = Downloader.probe(url)
            Diag.log("download.probe", "ok" to probe.ok, "type" to (probe.type ?: "-"), "code" to probe.code)
            withContext(Dispatchers.Main) {
                busy(null)
                endOp()
                if (!probe.ok) {
                    add(Msg.Bot(next(), when (probe.reason) {
                        "html" -> "اللينك ده صفحة ويب مش ملف، فمش هحمّله. لو دي صفحة تليجرام أو جوجل درايف، محتاج اللينك المباشر للملف — اللي بيرجّع الملف نفسه."
                        "http" -> "السيرفر رجّع خطأ ${probe.code} على اللينك ده. اتأكد إنه شغال وجرّب تاني."
                        else -> "مش قادر أوصل للرابط. اتأكد من النت ومن اللينك."
                    }))
                    return@withContext
                }
                val id = UUID.randomUUID().toString().replace("-", "").take(10)
                val part = File(app.cacheDir, "dl/$id.part").apply { parentFile?.mkdirs() }
                val job = DlJob(id, url, probe.name, part.absolutePath, probe.total, 0L,
                    probe.etag, probe.lastMod, "running")
                DlStore.upsert(app, job)
                add(Msg.Dl(next(), id, job.name, url, 0L, job.total, "running"))
                DownloadService.start(app, id)
                Diag.log("download.start", "total" to probe.total)
            }
        }
    }

    /**
     * One quiet turn with the model: a short name for this conversation and the group it belongs to.
     * Only when the user has not touched either; a rename or a move is final.
     */
    private fun autoName(d: DocRef) {
        val app = getApplication<Application>()
        val key = Net.loadKey(app) ?: return
        val cur = _chats.value.current() ?: return
        // اسم الملف اللي بيتحط تلقائي مش اختيار المستخدم: التسمية بالموديل بتحل محله
        if (cur.autoNamed) return
        val groups = _chats.value.groups.map { it.name }
        val id = cur.id
        val oldTitle = cur.title
        val oldGroup = cur.groupId
        viewModelScope.launch(Dispatchers.IO) {
            val t0 = System.currentTimeMillis()
            val snippet = try {
                store.open(d.path).use { doc -> PDFTextStripper().apply { startPage = 1; endPage = 1 }.getText(doc) }
            } catch (e: Throwable) { "" }
            val answer = try {
                Net.autoTitle(key, d.name, d.pages, snippet, groups)
            } catch (e: Throwable) { null }
            Diag.log("autoname", "ms" to (System.currentTimeMillis() - t0), "ok" to (answer != null))
            withContext(Dispatchers.Main) {
                val now = _chats.value.sessions.firstOrNull { it.id == id } ?: return@withContext
                // لو المستخدم غيّر الاسم أو نقل الشات في الوقت ده، اختياره هو اللي يمشي
                if (now.title != oldTitle || now.groupId != oldGroup) return@withContext
                val name = answer?.first
                val groupName = answer?.second
                val summary = answer?.third ?: ""
                // النبذة بتتحط على كارت الملف نفسه
                if (summary.isNotBlank()) {
                    _state.value = _state.value.copy(messages = _state.value.messages.map { m ->
                        if (m is Msg.FileMsg && m.doc.fingerprint == d.fingerprint) m.copy(summary = summary) else m
                    })
                    persist()
                }
                val group = groupName?.let { g -> _chats.value.groups.firstOrNull { it.name.trim() == g.trim() } }
                if (name == null && group == null) {
                    _chats.value = _chats.value.copy(sessions = _chats.value.sessions.map {
                        if (it.id == id) it.copy(autoNamed = true) else it
                    })
                    Chats.save(app, _chats.value)
                    return@withContext
                }
                _chats.value = _chats.value.copy(sessions = _chats.value.sessions.map {
                    if (it.id == id) it.copy(
                        title = name ?: it.title,
                        groupId = group?.id ?: it.groupId,
                        autoNamed = true
                    ) else it
                })
                Chats.save(app, _chats.value)
                val line = buildString {
                    if (name != null) append("سمّيت الشات: «$name»")
                    if (group != null) {
                        if (isNotEmpty()) append(" وحطيته في جروب «${group.name}»")
                        else append("حطيته في جروب «${group.name}»")
                    }
                    append(".")
                }
                add(Msg.Bot(next(), line))
                val undo = Msg.Ask(next(), "تحب ترجّع الاسم القديم؟", Present.BUTTONS, listOf(
                    Opt("undo", "رجّع «$oldTitle»", null),
                    Opt("keep", "لا، تمام")
                ), "autoname")
                undoEpoch[undo.id] = Triple(id, oldTitle, oldGroup)
                add(undo)
            }
        }
    }

    /** the service's view of every job, folded back into the chat bubble that shows it */
    private fun onDownloadUpdate(jobs: List<DlJob>) {
        var changed = false
        val msgs = _state.value.messages.map { m ->
            if (m is Msg.Dl) {
                val j = jobs.firstOrNull { it.id == m.jobId } ?: return@map m
                if (j.done != m.done || j.total != m.total || j.state != m.state) {
                    changed = true
                    m.copy(done = j.done, total = j.total, state = j.state)
                } else m
            } else m
        }
        if (changed) {
            _state.value = _state.value.copy(messages = msgs)
            persist()
        }
        for (j in jobs) {
            val bubble = _state.value.messages.firstOrNull { it is Msg.Dl && it.jobId == j.id } as? Msg.Dl
                ?: continue
            if (j.state == "done") finishDownload(j, bubble)
            if (j.state == "failed" && bubble.state != "failed") {
                add(Msg.Bot(next(), when (j.error) {
                    "notpdf" -> "الملف اللي نزل مش PDF سليم (توقيعه غلط)، فمسحته. اتأكد من اللينك."
                    "html" -> "اللينك رجّع صفحة ويب مش ملف، فمسحتها."
                    else -> "التحميل وقف بخطأ (${j.error ?: "غير معروف"}). جرّب تاني."
                }))
            }
        }
    }

    private fun finishDownload(j: DlJob, bubble: Msg.Dl) {
        val f = File(j.partPath)
        if (!f.exists()) return
        val ref = store.refFor(f, pagesOf(f), f.name)
        _state.value = _state.value.copy(
            messages = _state.value.messages.map {
                if (it is Msg.Dl && it.jobId == j.id)
                    Msg.FileMsg(it.id, ref, "نزل من لينك", false, isDownload = true)
                else it
            },
            doc = ref
        )
        persist()
        DlStore.remove(getApplication(), j.id)
        Diag.log("download.done", "bytes" to ref.size, "pages" to ref.pages)
        analyze()
    }

    private fun pagesOf(f: File): Int = try {
        store.open(f.absolutePath).use { it.numberOfPages }
    } catch (e: Throwable) { 0 }

    fun pauseDownload(jobId: String) {
        DownloadService.stop(getApplication(), jobId)
        Diag.crumb("download.pause")
    }

    fun resumeDownload(jobId: String) {
        val j = DlStore.get(getApplication(), jobId) ?: return
        DlStore.upsert(getApplication(), j.copy(state = "running", error = null))
        DownloadService.start(getApplication(), jobId)
        Diag.crumb("download.resume")
    }

    /** A download that survived a killed app comes back as it was, and keeps going. */
    private fun resumeDownloads() {
        val jobs = DlStore.load(getApplication()).filter { it.active }
        if (jobs.isEmpty()) return
        for (j in jobs) {
            val has = _state.value.messages.any { it is Msg.Dl && it.jobId == j.id }
            if (!has) add(Msg.Dl(next(), j.id, j.name, j.url, j.done, j.total, j.state))
            if (j.state == "running") DownloadService.start(getApplication(), j.id)
        }
        Diag.log("download.resumeAll", "jobs" to jobs.size)
    }

    // ---------- أفعال الرد ----------

    fun copyText(text: String) {
        try {
            val cm = getApplication<Application>().getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                as android.content.ClipboardManager
            cm.setPrimaryClip(android.content.ClipData.newPlainText("سشات", text))
            Diag.crumb("ui.copy")
        } catch (e: Throwable) { Diag.log("copy.fail", "type" to e.javaClass.simpleName) }
    }

    fun shareText(text: String) {
        try {
            val i = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(android.content.Intent.EXTRA_TEXT, text)
            }
            val app = getApplication<Application>()
            i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            app.startActivity(android.content.Intent.createChooser(i, "مشاركة").apply {
                addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            })
            Diag.crumb("ui.share.text")
        } catch (e: Throwable) { Diag.log("share.text.fail", "type" to e.javaClass.simpleName) }
    }

    /** reads an answer out loud with the phone's own Arabic voice */
    fun speak(text: String) {
        try {
            val app = getApplication<Application>()
            val tts = android.speech.tts.TextToSpeech(app) { }
            tts.language = java.util.Locale("ar")
            tts.speak(text, android.speech.tts.TextToSpeech.QUEUE_FLUSH, null, "seshat")
            Diag.crumb("ui.speak")
        } catch (e: Throwable) { Diag.log("speak.fail", "type" to e.javaClass.simpleName) }
    }

    /** the same question again: the last thing the user said */
    fun regenerate() {
        val last = _state.value.messages.lastOrNull { it is Msg.User } as? Msg.User ?: return
        val key = Net.loadKey(getApplication()) ?: return
        routeWithModel(last.text, key)
    }

    fun deleteMessage(id: Long) {
        _state.value = _state.value.copy(messages = _state.value.messages.filterNot { it.id == id })
        persist()
        Diag.crumb("msg.delete")
    }

    fun openFiles() { _files.value = true; Diag.crumb("ui.files.open") }
    fun closeFiles() { _files.value = false }

    /** كل الملفات اللي التطبيق طلّعها، ومعاها الشات والجروب اللي طلعو منه */
    fun outputs(): List<FileItem> {
        val out = ArrayList<FileItem>()
        for (s in _chats.value.sessions) {
            for (m in s.messages) {
                if (m is Msg.FileMsg && (m.isOutput || m.isDownload) && !m.removed) {
                    val f = File(m.doc.path)
                    out.add(FileItem(m.doc.path, f.name, if (f.exists()) f.length() else 0L,
                        s.title, s.groupId, f.exists(), if (f.exists()) f.lastModified() else 0L))
                }
            }
        }
        return out
    }

    /** اسم الملف كما يظهر في الشات وفي «ملفاتي» */
    fun renameFile(msgId: Long, name: String) {
        if (name.isBlank()) return
        _state.value = _state.value.copy(messages = _state.value.messages.map { m ->
            if (m is Msg.FileMsg && m.id == msgId) m.copy(doc = m.doc.copy(name = name)) else m
        })
        persist()
        Diag.crumb("file.rename")
    }

    /** حذف ملف طلّعه التطبيق: الملف نفسه، والفقاعة بتفضل في الشات كسجل بس من غير لينك */
    fun deleteOutput(path: String) {
        val gone = try { File(path).delete() } catch (_: Throwable) { false }
        _chats.value = _chats.value.copy(sessions = _chats.value.sessions.map { s ->
            s.copy(messages = s.messages.map { m ->
                if (m is Msg.FileMsg && m.doc.path == path) m.copy(removed = true) else m
            })
        })
        if (_state.value.doc?.path == path) _state.value = _state.value.copy(doc = null)
        Chats.save(getApplication(), _chats.value)
        Diag.log("files.delete", "ok" to gone)
    }

    fun newGroup(name: String) {
        val g = Chats.newGroup(name)
        _chats.value = _chats.value.copy(groups = _chats.value.groups + g)
        Chats.save(getApplication(), _chats.value)
        Diag.crumb("group.new")
    }

    fun renameGroup(id: String, name: String) {
        _chats.value = _chats.value.copy(groups = _chats.value.groups.map {
            if (it.id == id) it.copy(name = name) else it
        })
        Chats.save(getApplication(), _chats.value)
    }

    /** حذف الجروب مش بيحذف شاتاته: بترجع «بدون جروب» */
    fun deleteGroup(id: String) {
        _chats.value = _chats.value.copy(
            groups = _chats.value.groups.filterNot { it.id == id },
            sessions = _chats.value.sessions.map { if (it.groupId == id) it.copy(groupId = null) else it }
        )
        Chats.save(getApplication(), _chats.value)
        Diag.crumb("group.delete")
    }

    fun moveChat(id: String, groupId: String?) {
        val before = _chats.value.sessions.firstOrNull { it.id == id }?.groupId
        moveChatRaw(id, groupId)
        pushUndo("نقل شات") { moveChatRaw(id, before) }
    }

    /** النقل من غير ما يتسجل في سجل الخطوات: بيستخدمه التراجع نفسه */
    private fun moveChatRaw(id: String, groupId: String?) {
        _chats.value = _chats.value.copy(sessions = _chats.value.sessions.map {
            if (it.id == id) it.copy(groupId = groupId, autoNamed = true) else it
        })
        Chats.save(getApplication(), _chats.value)
        Diag.crumb("chat.move")
    }

    // ---------- شجرة الجروبات وسجل الخطوات ----------

    /** آخر عشرين خطوة تنظيم، عشان «تراجع» يشتغل على آخر خطوة واحدة */
    private val undoStack = ArrayDeque<Pair<String, () -> Unit>>()

    private fun pushUndo(label: String, undo: () -> Unit) {
        undoStack.addLast(label to undo)
        while (undoStack.size > 20) undoStack.removeFirst()
        Diag.log("undo.push", "what" to label, "depth" to undoStack.size)
    }

    fun canUndo(): Boolean = undoStack.isNotEmpty()

    /** يرجّع آخر خطوة تنظيم واحدة */
    fun undoLast() {
        val last = undoStack.removeLastOrNull()
        if (last == null) {
            add(Msg.Bot(next(), "مفيش خطوة أتراجع عنها.", sys = true))
            return
        }
        last.second()
        Diag.log("undo.done", "what" to last.first, "left" to undoStack.size)
        add(Msg.Bot(next(), "رجّعت آخر خطوة: ${last.first}.", sys = true))
    }

    /**
     * نقل جروب جوه جروب تاني. بيرجع "" لو نجح، أو سبب عربي لو مرفوض:
     * جروب جوه نفسه، أو جوه واحد من أولاده، أو أعمق من ٤ مستويات.
     */
    fun moveGroupRaw(id: String, parentId: String?): String {
        val st = _chats.value
        val g = st.groupById(id) ?: return "مفيش جروب بالاسم ده."
        if (parentId != null) {
            if (parentId == id) return "مينفعش الجروب يبقى جوه نفسه."
            val parent = st.groupById(parentId) ?: return "مفيش جروب أب بالاسم ده."
            if (st.isInside(parentId, id)) return "مينفعش أنقل جروب جوه واحد من أولاده."
            if (st.depthOf(parent) + 1 > 3) return "الجروبات بتتداخل ٤ مستويات كتير — خليها أقل."
        }
        _chats.value = st.copy(groups = st.groups.map {
            if (it.id == g.id) it.copy(parentGroupId = parentId) else it
        })
        Chats.save(getApplication(), _chats.value)
        Diag.log("group.move", "id" to g.id, "parent" to (parentId ?: "root"))
        return ""
    }

    fun moveGroup(id: String, parentId: String?): String {
        val before = _chats.value.groupById(id)?.parentGroupId
        val why = moveGroupRaw(id, parentId)
        if (why.isBlank()) pushUndo("نقل جروب") { moveGroupRaw(id, before) }
        return why
    }

    /** ترتيب الشاتات جوه جروب واحد بالأسماء */
    fun reorderChats(groupId: String?, names: List<String>): Int {
        val st = _chats.value
        val before = st.sessions.associate { it.id to it.order }
        var n = 0
        val byName = names.mapNotNull { nm -> st.sessions.firstOrNull { it.groupId == groupId && it.title.contains(nm, true) } }
        if (byName.isEmpty()) return 0
        val orderOf = byName.withIndex().associate { (i, c) -> c.id to i }
        _chats.value = st.copy(sessions = st.sessions.map {
            val o = orderOf[it.id] ?: return@map it
            n++
            it.copy(order = o)
        })
        Chats.save(getApplication(), _chats.value)
        pushUndo("ترتيب شاتات") {
            _chats.value = _chats.value.copy(sessions = _chats.value.sessions.map {
                before[it.id]?.let { o -> it.copy(order = o) } ?: it
            })
            Chats.save(getApplication(), _chats.value)
        }
        Diag.log("chats.reorder", "n" to n)
        return n
    }

    /** ترتيب الجروبات تحت أب واحد بالأسماء */
    fun reorderGroups(parentId: String?, names: List<String>): Int {
        val st = _chats.value
        val before = st.groups.associate { it.id to it.order }
        var n = 0
        val byName = names.mapNotNull { nm -> st.childrenOf(parentId).firstOrNull { it.name.contains(nm, true) } }
        if (byName.isEmpty()) return 0
        val orderOf = byName.withIndex().associate { (i, g) -> g.id to i }
        _chats.value = st.copy(groups = st.groups.map {
            val o = orderOf[it.id] ?: return@map it
            n++
            it.copy(order = o)
        })
        Chats.save(getApplication(), _chats.value)
        pushUndo("ترتيب جروبات") {
            _chats.value = _chats.value.copy(groups = _chats.value.groups.map {
                before[it.id]?.let { o -> it.copy(order = o) } ?: it
            })
            Chats.save(getApplication(), _chats.value)
        }
        Diag.log("groups.reorder", "n" to n)
        return n
    }

    /**
     * حذف جروب: شاتاته وجروباته الفرعية بتتنقل للمستوى اللي فوق (أبوه أو الجذر)، مفيش شات بيتمسح.
     * بيرجع ملخص عربي، أو سبب رفض.
     */
    fun deleteGroupRaw(id: String): String {
        val st = _chats.value
        val g = st.groupById(id) ?: return "مفيش جروب بالاسم ده."
        val up = g.parentGroupId
        val chats = st.inGroup(id).size
        val kids = st.childrenOf(id).size
        val snapshot = st
        _chats.value = st.copy(
            groups = st.groups.filterNot { it.id == id }
                .map { if (it.parentGroupId == id) it.copy(parentGroupId = up) else it },
            sessions = st.sessions.map { if (it.groupId == id) it.copy(groupId = up) else it }
        )
        Chats.save(getApplication(), _chats.value)
        Diag.log("group.delete", "chats" to chats, "kids" to kids)
        pushUndo("حذف جروب «${g.name}»") {
            _chats.value = snapshot
            Chats.save(getApplication(), _chats.value)
        }
        return "حذفت جروب «${g.name}»، و$chats شات و$kids جروب فرعي رجعوا للمستوى اللي فوق."
    }

    /** الجروب اللي مستني موافقة على حذفه */
    private var pendingDelete: String? = null

    /** خطة تنظيم مستنية موافقة المستخدم: كل جروب وشانه */
    private var pendingPlan: List<Triple<String, String?, List<String>>> = emptyList()

    /** ينفّذ الخطة الموافق عليها: بيعمل الجروبات الناقصة وبينقل الشاتات */
    fun applyPlan(): String {
        val plan = pendingPlan
        pendingPlan = emptyList()
        if (plan.isEmpty()) return "مفيش خطة محفوظة."
        val snapshot = _chats.value
        var made = 0
        var moved = 0
        for ((groupName, parentName, chats) in plan) {
            var g = _chats.value.groups.firstOrNull { it.name.trim() == groupName }
            if (g == null) {
                newGroup(groupName)
                made++
                g = _chats.value.groups.firstOrNull { it.name.trim() == groupName } ?: continue
            }
            if (parentName != null) {
                val parent = _chats.value.groups.firstOrNull { it.name.trim() == parentName }
                if (parent != null) moveGroupRaw(g.id, parent.id)
            }
            for (nm in chats) {
                val c = _chats.value.sessions.firstOrNull { it.title.contains(nm, true) } ?: continue
                moveChatRaw(c.id, g.id)
                moved++
            }
        }
        pushUndo("تنفيذ خطة تنظيم") {
            _chats.value = snapshot
            Chats.save(getApplication(), _chats.value)
        }
        Diag.log("plan.apply", "groups" to made, "moved" to moved)
        return "نفّذت الخطة: $made جروب جديد، و$moved شات اتنقل."
    }

    /** هيكل الشجرة كامل: كل جروب وأبوه وشاتاته — للموديل عشان يراجع ويقرر */
    fun organizationJson(): String {
        val st = _chats.value
        val arr = JSONArray()
        fun walk(parent: String?, depth: Int) {
            for (g in st.childrenOf(parent)) {
                val chats = st.inGroup(g.id)
                val kids = JSONArray()
                st.childrenOf(g.id).forEach { k -> kids.put(JSONObject().put("group", k.name)) }
                arr.put(
                    JSONObject().put("group", g.name)
                        .put("parent", st.groupById(g.parentGroupId)?.name ?: "الجذر")
                        .put("depth", depth)
                        .put("chats", JSONArray(chats.map { it.title }))
                        .put("groups", kids)
                )
                if (depth < 4) walk(g.id, depth + 1)
            }
        }
        walk(null, 0)
        val loose = JSONArray(st.inGroup(null).map { it.title })
        return JSONObject().put("tree", arr).put("no_group", loose).toString()
    }

    override fun onCleared() {
        cancelWarm()
        super.onCleared()
    }

    private fun welcome() {
        _state.value = UiState()
        nextId = 1
        add(Msg.Bot(next(),
            "أنا سشات. افتح ملف وأنا أحلله، أقولك لقيت فيه إيه، أنضفه أوتوماتيك، وأوريك قبل/بعد.\n" +
            "كل الشغل على الجهاز، ومفيش ملف بيطلع من التطبيق."))
    }
}
