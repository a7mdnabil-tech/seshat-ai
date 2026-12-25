package com.noshy.seshat.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import org.junit.Rule
import org.junit.Test

/** The real chat bubbles, rendered off-device, with the exact words the app shows. */
class ChatShotTest {

    @get:Rule
    val paparazzi = Paparazzi(
        deviceConfig = DeviceConfig.PIXEL_5.copy(softButtons = false),
        theme = "android:Theme.Material.Light.NoActionBar"
    )

    @Composable
    private fun Screen(content: @Composable () -> Unit) {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
            MaterialTheme(colorScheme = lightColorScheme(primary = Color(0xFFA8552B), background = Color(0xFFF3EADA))) {
                Column(Modifier.fillMaxSize().background(Color(0xFFF3EADA)).padding(12.dp)) {
                    content()
                }
            }
        }
    }

    private fun filterAsk() = Msg.Ask(2, "تنضيف الصفحة إزاي؟", Present.LIST, listOf(
        Opt("unblend", Recipes.NAME_OURS, "العلامة الخفيفة اللي مدمجة في صورة الصفحة", Recipes.NOTE_OURS),
        Opt("lev", Recipes.NAME_LEVELS, "الورق يبقى أبيض والحبر أغمق", Recipes.NOTE_LEVELS)
    ), "mode", undoable = true)

    @Test
    fun mergedMark() {
        val text = "**ملحق_المعاصر_انجليزي_6ب_الترم_الثاني_المتميزون.pdf** — 6 صفحة · 1.7 ميجا\n" +
            "مفيش طبقة زيادة — أي علامة ظاهرة مدمجة في صورة الصفحة، والفلتر بيفكها بالتقدير."
        paparazzi.snapshot(name = "chat-merged") {
            Screen {
                BotBubble(text)
                Spacer(Modifier.height(6.dp))
                AskBlock(filterAsk(), onPick = { })
            }
        }
    }

    @Test
    fun answeredUndo() {
        val ask = filterAsk().copy(answered = "lev", answerLabel = Recipes.NAME_LEVELS)
        paparazzi.snapshot(name = "chat-undo") {
            Screen {
                AskBlock(ask, onPick = { }, onUndo = { })
            }
        }
    }

    /** layoutlib cannot decode files, so the same page pictures arrive here as raw pixels */
    private fun raw(path: String): android.graphics.Bitmap? = try {
        val buf = java.nio.ByteBuffer.wrap(java.io.File(path).readBytes())
        val w = buf.int
        val h = buf.int
        val px = IntArray(w * h) { buf.int }
        android.graphics.Bitmap.createBitmap(px, w, h, android.graphics.Bitmap.Config.ARGB_8888)
    } catch (e: Exception) { null }

    @Test
    fun previewStep() {
        paparazzi.snapshot(name = "chat-preview") {
            Screen {
                ComparePreview(
                    PreviewAsk("lev", Recipes.NAME_LEVELS, 3, 80,
                        "/tmp/preview-test/before.raw", "/tmp/preview-test/after.raw", 41.2f),
                    onYes = { }, onNo = { }, load = { raw(it) }
                )
            }
        }
    }

    @Test
    fun resultChoices() {
        val ask = Msg.Ask(9, "تحب تجرب الفلتر التاني؟", Present.BUTTONS, backOption(), "back")
        paparazzi.snapshot(name = "chat-result") {
            Screen {
                // the numbers of the user's own 80-page file, not made up
                BotBubble("تحسين: 80 صفحة اتغيّرت، و 80 صفحة اتوحّدت على A4، واتغيّر 41.2٪ من بكسلات الصفحة.\nالحجم: 22.05 ميجا ← 17.31 ميجا · متوسط الصفحة 222 كيلو")
                Spacer(Modifier.height(6.dp))
                AskBlock(ask, onPick = { })
            }
        }
    }

    @Test
    fun storageAndSweptBubble() {
        val doc = DocRef("x", "المعاصر-تحسين.pdf", "/tmp/gone.pdf", 80, 1900000L, "fp")
        paparazzi.snapshot(name = "chat-storage") {
            Screen {
                StorageRow(212L * 1024 * 1024, 1024L * 1024 * 1024) { }
                Spacer(Modifier.height(10.dp))
                FileBubble(Msg.FileMsg(11, doc, "النسخة المنضّفة", true, removed = true), onOpen = { }, onShare = { })
            }
        }
    }

    @Test
    fun busyLine() {
        paparazzi.snapshot(name = "chat-busy") {
            Screen {
                BotBubble("تنضيف: ٨٠ صفحة · بدون علامة مائية")
                Spacer(Modifier.height(6.dp))
                BusyRow("بنضّف صفحة ٣ من ٨٠ — بدون علامة مائية")
            }
        }
    }

    @Test
    fun separateLayer() {
        val text = "**ملحق_المعاصر_انجليزي_6ب_الترم_الثاني_المتميزون.pdf** — 6 صفحة · 1.7 ميجا\n" +
            "العلامة لسه طبقة منفصلة: Watermark · Background (6 صفحة)"
        val layers = Msg.Ask(3, "تحب نمسح إيه منهم؟", Present.LIST, listOf(
            Opt("Watermark", "Watermark", null),
            Opt("Background", "Background", null),
            Opt("*", "كلهم", null),
            Opt("skip", "مش دلوقتي", null)
        ), "layer")
        paparazzi.snapshot(name = "chat-layer") {
            Screen {
                BotBubble(text)
                Spacer(Modifier.height(6.dp))
                AskBlock(layers, onPick = { })
                Spacer(Modifier.height(6.dp))
                AskBlock(filterAsk(), onPick = { })
            }
        }
    }

    /** الشاتات: القايمة الجانبية بمجلداتها */
    @Test
    fun drawerList() {
        val t0 = 1766000000000L
        val chats = ChatsState(
            sessions = listOf(
                ChatSession("a", "ملحق_المعاصر_انجليزي_6ب", "g1", t0, t0 + 5000, listOf(Msg.User(1, "افتح الملف")), null),
                ChatSession("b", "مذكرة_الرياضيات_3ع", "g1", t0, t0 + 4000, emptyList(), null),
                ChatSession("c", "امتحان_الفيزياء_2026", null, t0, t0 + 3000, emptyList(), null),
                ChatSession("d", Chats.DEFAULT_TITLE, null, t0, t0 + 2000, emptyList(), null)
            ),
            groups = listOf(ChatGroup("g1", "الترم التاني"), ChatGroup("g2", "امتحانات")),
            currentId = "d"
        )
        paparazzi.snapshot(name = "chat-drawer") {
            Screen {
                ChatDrawer(chats, onNewChat = {}, onOpen = {}, onRename = { _, _ -> }, onDelete = {},
                    onMove = { _, _ -> }, onNewGroup = {}, onRenameGroup = { _, _ -> },
                    onDeleteGroup = {}, onFiles = {})
            }
        }
    }

    /** ملفاتي: فولدر لكل جروب في شبكة عمودين (أرقام حقيقية من ملف الـ80 صفحة) */
    @Test
    fun filesBrowser() {
        val files = listOf(
            FileItem("/r/1.pdf", "3f2a91cc__ملحق_المعاصر-تحسين.pdf", (17.31 * 1024 * 1024).toLong(),
                "ملحق_المعاصر_انجليزي_6ب", "g1", true, 1766100000000L),
            FileItem("/r/2.pdf", "3f2a91cc__ملحق_المعاصر-بدون علامة مائية.pdf", (18.54 * 1024 * 1024).toLong(),
                "ملحق_المعاصر_انجليزي_6ب", "g1", true, 1766000000000L),
            FileItem("/r/3.pdf", "9b1e02aa__مذكرة_الرياضيات-تحسين.pdf", (19.15 * 1024 * 1024).toLong(),
                "مذكرة_الرياضيات_3ع", "g1", true, 1765900000000L),
            FileItem("/r/4.pdf", "77cc10ee__امتحان_الفيزياء-تحسين.pdf", (2.4 * 1024 * 1024).toLong(),
                "امتحان_الفيزياء_2026", null, true, 1765800000000L)
        )
        paparazzi.snapshot(name = "files-root") {
            Screen {
                FilesView(files, listOf(ChatGroup("g1", "الترم التاني")), 1024L * 1024 * 1024, {}, {})
            }
        }
    }

    /** أول تشغيل: المساحة المسموحة قبل الشات */
    @Test
    fun onboarding() {
        paparazzi.snapshot(name = "onboarding") {
            OnboardingScreen(onDone = { })
        }
    }
    /** شريط الكتابة الجديد: pill فيه المرفق على اليمين والمايك/الإرسال على الشمال */
    @Test
    fun inputBarIdle() {
        paparazzi.snapshot(name = "input-idle") {
            Screen {
                Spacer(Modifier.height(40.dp))
                InputBarView("", {}, {}, {})
            }
        }
    }

    @Test
    fun inputBarRecording() {
        // موجة عيّنة للرسم فقط: الشكل اللي بيتشوف وقت التسجيل (الأحدث على اليمين)
        val sample = listOf(12, 40, 22, 68, 95, 51, 30, 74, 88, 46, 19, 62, 80, 33, 57, 91, 44, 26, 70, 85,
            38, 15, 59, 77, 42, 96, 64, 28, 49, 83, 35, 21, 66, 90, 54, 31, 72, 87, 45, 24,
            58, 79, 36, 17, 63, 94, 48, 29, 69, 81, 41, 20, 56, 75, 34, 93, 60, 27, 52, 78)
        paparazzi.snapshot(name = "input-recording") {
            Screen {
                Spacer(Modifier.height(40.dp))
                InputBarView("", {}, {}, {}, recording = true, seconds = 7, liveAmps = sample)
            }
        }
    }

    /** نفس الشريط وهو مغطّي مربع فيه كلام مكتوب: طبقة فوقه، والمربع مكانه ما اتحركش */
    @Test
    fun inputBarRecordingOverTypedBox() {
        val sample = listOf(18, 55, 30, 78, 44, 92, 61, 25, 70, 88, 39, 52, 84, 33, 66, 95, 47, 22, 73, 58,
            41, 90, 35, 63, 80, 28, 57, 86, 45, 19, 68, 93, 38, 54, 77, 31, 71, 89, 43, 26,
            62, 82, 36, 15, 59, 91, 49, 29, 67, 85, 40, 21, 56, 74, 34, 87, 64, 27, 50, 79)
        paparazzi.snapshot(name = "input-recording-over") {
            Screen {
                Spacer(Modifier.height(40.dp))
                InputBarView("حلل الملف ده ونضفه", {}, {}, {}, recording = true, seconds = 12, liveAmps = sample)
            }
        }
    }

    @Test
    fun inputBarTyping() {
        paparazzi.snapshot(name = "input-typing") {
            Screen {
                Spacer(Modifier.height(40.dp))
                InputBarView("حلل الملف ده ونضفه", {}, {}, {})
            }
        }
    }
    /** كارت الملف الجديد: أيقونة النوع، الاسم، سطر الحجم والصفحات، والنبذة تحته */
    @Test
    fun fileCard() {
        val doc = DocRef("x", "ملحق المعاصر انجليزي 6ب الترم الثاني.pdf", "/tmp/a.pdf",
            6, (1.3 * 1024 * 1024).toLong(), "fp")
        val msg = Msg.FileMsg(3, doc, "الملف جاهز — بيتقرا من مكانه", false,
            summary = "ملحق أسئلة إنجليزي للصف السادس، الترم الثاني، ٦ صفحات.")
        paparazzi.snapshot(name = "file-card") {
            Screen { FileBubble(msg, onOpen = { }, onShare = { }) }
        }
    }
    /** الشات بعد إعادة الترتيب: شريحة ملف، سطر رفع، رد على الخلفية، شريط أفعال، وشريط كتابة */
    @Test
    fun chatAfterRework() {
        val doc = DocRef("x", "بسملة_محمد_عبدالله_رشدي_A4_4x6cm.pdf", "/tmp/a.pdf",
            6, (1.3 * 1024 * 1024).toLong(), "fp")
        val chip = Msg.FileMsg(3, doc, "الملف جاهز", false,
            summary = "ملحق أسئلة إنجليزي للصف السادس، الترم الثاني، ٦ صفحات.")
        val talk = @Composable {
            UserBubble("جرب رفع ملف")
            Spacer(Modifier.height(6.dp))
            FileBubble(chip, onOpen = { }, onShare = { })
            UploadLine()
            Spacer(Modifier.height(8.dp))
            BotBubble("وصلي ملف PDF باسم:\n**بسملة_محمد_عبدالله_رشدي_A4_4x6cm.pdf**\nالملف متاح الآن، أقدر أحلله أو أشغّل عليه فلتر.")
        }
        paparazzi.snapshot(name = "chat-rework") {
            Screen {
                Column(Modifier.fillMaxSize()) {
                    Column(Modifier.weight(1f)) { talk() }
                    InputBarView("", {}, {}, {})
                }
            }
        }
        paparazzi.snapshot(name = "chat-rework-send") {
            Screen {
                Column(Modifier.fillMaxSize()) {
                    Column(Modifier.weight(1f)) { talk() }
                    InputBarView("حلل الملف ده ونضفه", {}, {}, {})
                }
            }
        }
    }

    /** الإعدادات: مين يرد عليك — جوجل وGroq وCerebras وOpenRouter، والعلم على اللي معاه مفتاح */
    @Test
    fun providerChips() {
        paparazzi.snapshot(name = "settings-providers") {
            Screen {
                Text("مين يرد عليك؟", color = Color(0xFF2A2320), fontSize = 14.sp,
                    fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                Spacer(Modifier.height(6.dp))
                ProviderChips(
                    Providers.all, Providers.GEMINI,
                    hasKey = { it == Providers.GEMINI || it == Providers.GROQ }
                ) { }
                Spacer(Modifier.height(8.dp))
                Text("المفتاح بيتحفظ مشفّر على الجهاز، ومش بيتبعت لأي حتة غير صاحب الخدمة نفسه.",
                    color = Color(0xFF6F6259), fontSize = 12.sp)
            }
        }
    }

    /** تنظيم بالكلام: المستخدم طلب، والأفعال اتنفّذت، والرد بيقول اللي حصل */
    @Test
    fun organizeByTalking() {
        paparazzi.snapshot(name = "chat-organize") {
            Screen {
                UserBubble("نظّم الشات")
                Spacer(Modifier.height(6.dp))
                BotBubble("عملت 3 جروب ونقلت 12 شات.")
                Spacer(Modifier.height(8.dp))
                UserBubble("واعمل جروب ثانوي وحط فيه كتب ابتدائي")
                Spacer(Modifier.height(6.dp))
                BotBubble("عملت جروب «ثانوي».\nنقلت 3 شات لجروب «ثانوي»: ملحق_الفيزياء، مذكرة_الكيمياء، امتحان_الأحياء.")
            }
        }
    }

    /** التحليل بعد التعديل: رسالة واحدة فيها السؤال، والزرارين تحتها على طول */
    @Test
    fun analysisBrief() {
        val ask = Msg.Ask(21, "الملف 6 صفحة.\nفيه طبقة نص فوق صورة السكان — أنظفها؟", Present.BUTTONS, listOf(
            Opt("clean", "نظف الطبقات", "الصورة تفضل زي ما هي، واللي فوقها بيتشال"),
            Opt("skip", "مش دلوقتي", null)
        ), "layers")
        paparazzi.snapshot(name = "chat-analysis") {
            Screen {
                UserBubble("حلل الملف")
                Spacer(Modifier.height(6.dp))
                AskBlock(ask, onPick = { })
                Spacer(Modifier.height(10.dp))
                BotBubble("الملف 80 صفحة.")
            }
        }
    }

    /** شجرة الجروبات: جروب جوه جروب، مسار، سهم على اللي جواه فرعيات، وزرار تراجع */
    @Test
    fun groupTree() {
        val t0 = 1766000000000L
        val g1 = ChatGroup("g1", "ابتدائي", null, 0)
        val g2 = ChatGroup("g2", "رياضيات", "g1", 0)
        val g3 = ChatGroup("g3", "إنجليزي", "g1", 1)
        val g4 = ChatGroup("g4", "إعدادي", null, 1)
        val g5 = ChatGroup("g5", "قواعد", "g3", 0)
        val chats = ChatsState(
            sessions = listOf(
                ChatSession("a", "مذكرة_الجبر", "g2", t0, t0 + 5000, emptyList(), null),
                ChatSession("b", "امتحان_الهندسة", "g2", t0, t0 + 4000, emptyList(), null),
                ChatSession("c", "ملحق_اللغة_الإنجليزية", "g3", t0, t0 + 3000, emptyList(), null),
                ChatSession("d", "شات حر", null, t0, t0 + 2000, emptyList(), null),
                ChatSession("e", "قواعد_الوحدة_الأولى", "g5", t0, t0 + 1000, emptyList(), null)
            ),
            groups = listOf(g1, g2, g3, g4, g5),
            currentId = "a"
        )
        paparazzi.snapshot(name = "chat-tree") {
            Screen {
                ChatDrawer(chats, onNewChat = {}, onOpen = {}, onRename = { _, _ -> }, onDelete = {},
                    onMove = { _, _ -> }, onNewGroup = {}, onRenameGroup = { _, _ -> },
                    onDeleteGroup = {}, onFiles = {}, onUndo = {}, canUndo = true, startGroup = "g1")
            }
        }
    }

    /** خطة تنظيم: الموديل بيعرض الخطة، والمستخدم بيوافق بزرار */
    @Test
    fun organizationPlan() {
        val ask = Msg.Ask(31, "الخطة:\n" +
            "• جروب «رياضيات»: مذكرة_الجبر، امتحان_الهندسة\n" +
            "• جروب «إنجليزي»: ملحق_اللغة_الإنجليزية\n" +
            "• جروب «ثانوي» جوه «ابتدائي»: كتب_ثانوي\n" +
            "٩ شاتات هيفضلوا زي ما هم.\nأنفّذ؟", Present.BUTTONS, listOf(
            Opt("yes", "نفّذ", null), Opt("no", "خلاص لا", null)
        ), "plan")
        paparazzi.snapshot(name = "chat-plan") {
            Screen {
                UserBubble("نظّم الشاتات")
                Spacer(Modifier.height(6.dp))
                AskBlock(ask, onPick = { })
            }
        }
    }

    /** تأكيد حذف جروب: الخطة قبل التنفيذ، ومفيش شات بيتمسح */
    @Test
    fun deleteGroupAsk() {
        val ask = Msg.Ask(32, "هحذف جروب «رياضيات». فيه 2 شات و1 جروب فرعي — " +
            "هما هيفضلوا في «ابتدائي»، ومفيش شات بيتمسح. أنفّذ؟", Present.BUTTONS, listOf(
            Opt("yes", "امسح", "الشاتات بتتنقل مش بتتمسح"), Opt("no", "خلاص لا", null)
        ), "delgroup")
        paparazzi.snapshot(name = "chat-delgroup") {
            Screen {
                UserBubble("امسح جروب رياضيات")
                Spacer(Modifier.height(6.dp))
                AskBlock(ask, onPick = { })
            }
        }
    }

    /** الاتجاه والألوان: كله على اليمين، والأخضر لحدث مهم واحد بس */
    @Test
    fun rtlAndGreen() {
        paparazzi.snapshot(name = "chat-rtl") {
            Screen {
                UserBubble("نظّم الشاتات وخلي رياضيات جوه ابتدائي")
                Spacer(Modifier.height(6.dp))
                BotBubble("الملف 6 صفحة.")
                Spacer(Modifier.height(4.dp))
                SysLine("نقلت «رياضيات» جوه «ابتدائي».")
                Spacer(Modifier.height(4.dp))
                BotBubble("فيه طبقة نص فوق صورة السكان — أنظفها؟")
            }
        }
    }

    /** التحليل العميق: أرقام في سطور، بعد ما المستخدم يطلبه */
    @Test
    fun deepAnalysis() {
        paparazzi.snapshot(name = "chat-deep") {
            Screen {
                UserBubble("حلل أعمق")
                Spacer(Modifier.height(6.dp))
                BotBubble("ملحق_المعاصر_انجليزي_6ب.pdf — ١.٣ ميجا\n" +
                    "٦ صفحة · ١٢٤٠ كلمة · ٦ صورة\nنص قابل للبحث: أيوه\nاللغة: عربي")
            }
        }
    }

    /** فقاعة التسجيل: موجة حقيقية، تشغيل، ومدة */
    @Test
    fun voiceBubble() {
        // موجة من عينات متفاوتة، زي اللي بتتسجل من المايك
        val amps = (0 until 120).map { i ->
            (900 + 700 * kotlin.math.sin(i / 3.0) + 400 * kotlin.math.sin(i / 1.3)).toInt().coerceAtLeast(60)
        }
        paparazzi.snapshot(name = "chat-voice") {
            Screen {
                UserBubble("حلل التسجيل ده")
                Spacer(Modifier.height(6.dp))
                VoiceView(amps = amps, totalMs = 12_000L, posMs = 4_500L, playing = true,
                    onPlayPause = { }, onSeek = { })
                Spacer(Modifier.height(8.dp))
                BotBubble("فهمتك — عايز أنضف ملحق الإنجليزي وأشيل العلامة الخفيفة.")
            }
        }
    }

    /** صفحة من عيّنة المسح بعد الفلتر اللي التطبيق بيستخدمه — قبل/بعد حقيقيين وأرقام مقيسة */
    private fun whitenPair(colorful: Boolean): WhitenAsk {
        val dir = java.io.File("/tmp/shot").apply { mkdirs() }
        val src = ShadowOp.decode("/tmp/q80/png/p000.png") ?: return WhitenAsk("متوسط", "", "", 0f, 0f, 12)
        val w = src.width
        val h = src.height
        val px = IntArray(w * h)
        src.getPixels(px, 0, w, 0, 0, w, h)
        val t = Whiten.threshold(Whiten.MEDIUM)
        val before = java.io.File(dir, if (colorful) "c-before.png" else "g-before.png")
        val after = java.io.File(dir, if (colorful) "c-after.png" else "g-after.png")
        Pages.writePng(px, w, h, before)
        return if (colorful) {
            val r = Whiten.applyColor(px, t)
            Pages.writePng(r.px, w, h, after)
            WhitenAsk("متوسط", before.path, after.path, r.removedPct, r.inkLostPct, 12, true, r.satDelta)
        } else {
            val r = Whiten.apply(px, t)
            Pages.writePng(r.px, w, h, after)
            WhitenAsk("متوسط", before.path, after.path, r.removedPct, r.inkLostPct, 12)
        }
    }

    /** المستعرض: قايمة الفلاتر جوه المستعرض */
    @Test
    fun viewerFilters() {
        paparazzi.snapshot(name = "viewer-filters") {
            Screen { FiltersPanel(onPick = { }) }
        }
    }

    /** المستعرض: معاينة التبييض قبل (يمين) وبعد (شمال) والأرقام والقرار */
    @Test
    fun viewerWhiten() {
        val ask = whitenPair(colorful = false)
        paparazzi.snapshot(name = "viewer-whiten") {
            Screen { WhitenPanel(ask, onRun = { }, onCancel = { }) }
        }
    }

    /** المستعرض: التبييض الملوّن — نفس الصفحة بألوانها، ومعاه قياس التشبّع */
    @Test
    fun viewerWhitenColor() {
        val ask = whitenPair(colorful = true)
        paparazzi.snapshot(name = "viewer-whiten-color") {
            Screen { WhitenPanel(ask, onRun = { }, onCancel = { }) }
        }
    }
}
