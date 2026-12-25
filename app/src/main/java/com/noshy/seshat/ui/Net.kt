package com.noshy.seshat.ui

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Key storage (AES-GCM in the Android keystore) plus the two Gemini calls the router needs. */
object Net {

    private const val ALIAS = "seshat_router_key"
    private const val PREFS = "seshat"
    private const val BASE = "https://generativelanguage.googleapis.com/v1beta"

    /** the speech model Groq runs; the only place a provider-specific model id is fixed */
    private const val SPEECH_MODEL = "whisper-large-v3-turbo"

    /** the app context, so the provider layer can read its own key and settings */
    @Volatile private var app: Context? = null
    fun bind(c: Context) { app = c.applicationContext }

    /** the provider that answers right now */
    fun prov(): Providers.P = app?.let { Providers.active(it) } ?: Providers.GEMINI
    private fun base(): String = prov().base

    /**
     * The provider just answered "too many requests" or is down: hand the turn to the next provider
     * that has a key, once. Null when there is nowhere to go.
     */
    private fun tryOther(failed: Int, run: (Providers.P, String) -> RouterOut): RouterOut? {
        if (failed != 429 && failed != 503 && failed != 402) return null
        val ctx = app ?: return null
        val from = Providers.active(ctx)
        val next = Providers.switchNext(ctx, from) ?: return null
        val k = Providers.key(ctx, next) ?: return null
        Diag.log("provider.retry", "from" to from.id, "to" to next.id, "code" to failed)
        return run(next, k)
    }

    // ---------- key ----------

    private fun secret(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        kg.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return kg.generateKey()
    }

    /** the key of the provider that answers right now */
    fun saveKey(ctx: Context, key: String) = Providers.saveKey(ctx, Providers.active(ctx), key)

    fun loadKey(ctx: Context): String? = Providers.key(ctx, Providers.active(ctx))

    fun saveModel(ctx: Context, model: String) = Providers.saveModel(ctx, Providers.active(ctx), model)

    fun loadModel(ctx: Context): String = Providers.model(ctx, Providers.active(ctx))

    // ---------- http ----------

    private class Result(val code: Int, val body: String, val ms: Long)

    private fun call(url: String, method: String, body: String?, apiKey: String): Result {
        var attempt = 0
        var last: Result? = null
        // some key types are only accepted as a bearer token and vice versa: try one style, then
        // fall back to the other once. Both are headers, so the key never lands in a URL.
        var bearer = false
        var authRetried = false
        while (attempt < 4) {
            attempt++
            val t0 = System.currentTimeMillis()
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    requestMethod = method
                    if (bearer) setRequestProperty("Authorization", "Bearer " + apiKey)
                    else setRequestProperty("x-goog-api-key", apiKey)
                    setRequestProperty("Content-Type", "application/json")
                    connectTimeout = 15000
                    readTimeout = 40000
                    if (body != null) doOutput = true
                }
                if (body != null) conn.outputStream.use { it.write(body.toByteArray()) }
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val text = stream?.bufferedReader()?.use(BufferedReader::readText) ?: ""
                val r = Result(code, text, System.currentTimeMillis() - t0)
                Diag.log("net", "method" to method, "path" to url.substringAfter(base(), url), "code" to code,
                    "ms" to r.ms, "attempt" to attempt)
                if ((code == 401 || code == 403) && !authRetried) {
                    authRetried = true
                    bearer = !bearer
                    Diag.log("net.auth.retry", "path" to url.substringAfter(base(), url), "code" to code,
                        "style" to if (bearer) "bearer" else "header")
                    last = r
                    continue
                }
                if (code == 429 || code == 503) {
                    last = r
                    Thread.sleep(if (attempt == 1) 1500L else 4000L)
                    continue
                }
                return r
            } catch (e: Exception) {
                Diag.log("net.error", "path" to url.substringAfter(base(), url),
                    "type" to e.javaClass.simpleName, "attempt" to attempt)
                last = Result(-1, e.message ?: "error", System.currentTimeMillis() - t0)
                Thread.sleep(1000L * attempt)
            } finally {
                try { conn?.disconnect() } catch (_: Exception) { }
            }
        }
        return last ?: Result(-1, "no attempt", 0)
    }

    /** Model ids the key can actually use, so nothing is hardcoded. */
    /** the models of this key, cached for a day: asking every message is a wasted round trip */
    fun listModels(apiKey: String, prefs: android.content.SharedPreferences? = null): List<String> {
        val now = System.currentTimeMillis()
        val p = prov()
        if (prefs != null) {
            val at = prefs.getLong("modelsAt_" + p.id, 0L)
            val cached = prefs.getString("modelsJson_" + p.id, null)
            if (cached != null && now - at < 24L * 3600 * 1000) {
                return try {
                    val arr = JSONArray(cached)
                    (0 until arr.length()).map { arr.getString(it) }
                } catch (e: Throwable) { emptyList() }
            }
        }
        val fresh = listModelsFresh(apiKey)
        if (prefs != null && fresh.isNotEmpty()) {
            prefs.edit().putLong("modelsAt_" + p.id, now)
                .putString("modelsJson_" + p.id, JSONArray(fresh).toString()).apply()
        }
        return fresh
    }

    private fun listModelsFresh(apiKey: String): List<String> {
        if (prov().kind == Providers.Kind.OPENAI) return Oa.models(prov().base, apiKey)
        val r = call(base() + "/models", "GET", null, apiKey)
        if (r.code != 200) return emptyList()
        return try {
            val arr = JSONObject(r.body).optJSONArray("models") ?: JSONArray()
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.getJSONObject(i)
                val name = o.optString("name").removePrefix("models/")
                val methods = o.optJSONArray("supportedGenerationMethods")
                val ok = methods == null || (0 until methods.length()).any {
                    methods.getString(it).contains("generateContent")
                }
                if (ok && Router.isChatModel(name)) name else null
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    data class RouterOut(
        val action: String, val present: String, val reply: String, val ok: Boolean,
        /** the model that actually answered: it can differ from the saved one */
        val model: String = "",
        /** the HTTP code of the last attempt, for the message the user sees */
        val code: Int = 0
    )

    private val SYSTEM = """
        أنت «سشات»، مساعد شغل على ملفات PDF. رجّع JSON فقط:
        {"action":"analyze|clean_all|clean_one|clean_image|compress|help|unknown","present":"buttons|radio|list|numbered","reply":"سطر عربي قصير"}
        تنفيذ→buttons، إعداد→radio، أكثر من ٤→list، غير متأكد→radio. ممنوع شرح خارج الـJSON.
        اسمك سشات فقط، وممنوع تقول كلمة «راوتر».
    """.trimIndent()

    /** the first text part of a generateContent answer */
    private fun textOf(json: String): String? = try {
        val o = JSONObject(json)
        val parts = o.getJSONArray("candidates").getJSONObject(0)
            .getJSONObject("content").getJSONArray("parts")
        (0 until parts.length()).mapNotNull { i -> parts.getJSONObject(i).optString("text").ifBlank { null } }
            .firstOrNull()
    } catch (e: Throwable) { null }

    /** the provider's own words about a failure: the code and its message, never the request */
    private fun errorLine(json: String): String {
        return try {
            val e = JSONObject(json).optJSONObject("error")
            if (e == null) "" else Diag.redact(e.optString("status") + " " + e.optString("message").take(160))
        } catch (e: Throwable) { "" }
    }

    /**
     * The streaming turn: the answer arrives word by word, and the first word lands long before the
     * model is done. Everything else is the same as [route].
     */
    fun routeStream(
        apiKey: String,
        model: String,
        sentence: String,
        available: List<String>,
        onDelta: (String) -> Unit
    ): RouterOut {
        val out = streamOne(apiKey, sentence, available, onDelta)
        if (out.ok) return out
        return tryOther(out.code) { _, k -> streamOne(k, sentence, available, onDelta) } ?: out
    }

    private fun streamOne(apiKey: String, sentence: String, available: List<String>,
                          onDelta: (String) -> Unit): RouterOut {
        if (prov().kind != Providers.Kind.OPENAI) return streamGem(apiKey, sentence, available, onDelta)
        return streamOa(apiKey, sentence, available, onDelta)
    }

    /** the answer arrives word by word from an OpenAI-compatible provider too */
    private fun streamOa(apiKey: String, sentence: String, available: List<String>,
                         onDelta: (String) -> Unit): RouterOut {
        val p = prov()
        val models = if (available.isEmpty()) listModels(apiKey) else available
        if (models.isEmpty()) return RouterOut("unknown", "radio", "", false, "", 0)
        val m = pickOa(models)
        val full = Oa.stream(p.base, apiKey, m, SYSTEM, sentence, onDelta)
        Diag.log("router.stream.oa", "provider" to p.id, "model" to m, "chars" to (full?.length ?: 0))
        if (full == null) return RouterOut("unknown", "radio", "", false, m, 0)
        return parseRouter(full, m)
    }

    /** the Google streaming turn: the same body as before, now its own function */
    private fun streamGem(apiKey: String, sentence: String, available: List<String>,
                          onDelta: (String) -> Unit): RouterOut {
        val avail = if (available.isEmpty()) listModels(apiKey) else available
        val models = Router.order(avail)
        val out = Router.stream(base(), apiKey, models,
            bodyFor = { _ -> Router.body(SYSTEM, sentence) },
            extract = { json -> textOf(json) },
            onDelta = onDelta,
            onAttempt = { m, code -> Diag.log("router.try", "model" to m, "code" to code, "stream" to true) })
        if (!out.ok) {
            Diag.log("router.fail", "code" to out.code, "tried" to out.tried.size,
                "error" to errorLine(out.lastBody), "stream" to true)
            return RouterOut("unknown", "radio", "", false, out.model, out.code)
        }
        return parseRouter(out.text, out.model)
    }

    /**
     * One quiet question to the model: a short name for this file, and which of the existing groups
     * it belongs to. It may only answer with a group that is in the list, or null.
     */
    fun autoTitle(
        apiKey: String,
        fileName: String,
        pages: Int,
        snippet: String,
        groups: List<String>
    ): Triple<String?, String?, String>? {
        val avail = listModels(apiKey)
        val models = Router.order(avail)
        if (models.isEmpty()) return null
        val p0 = prov()
        val system = """
            بتسمّي شاتات تطبيق «سشات». رجّع JSON فقط: {"name":"...","group":"..." أو null}
            الاسم: عربي، أقصى ٤٠ حرف، من غير امتداد الملف، من غير شرطات سفلية، من غير اسم أي شخص،
            ومن غير تواريخ عشوائية. خليه يوصف المحتوى (المادة/الصف/نوع الورقة).
            الجروب: لازم يكون واحد من الأسماء دي بالحرف أو null: ${groups.joinToString(" | ").ifBlank { "(مفيش جروبات)" }}
            ممنوع تخترع جروب جديد.
        """.trimIndent()
        val prompt = buildString {
            append("اسم الملف: ").append(fileName).append("\n")
            append("عدد الصفحات: ").append(pages).append("\n")
            if (snippet.isNotBlank()) append("أول كلام في الملف: ").append(snippet.take(400))
        }
        var text: String? = null
        if (p0.kind == Providers.Kind.OPENAI) {
            val m = pickOa(models)
            val (t, r) = Oa.chat(p0.base, apiKey, m, system, prompt, temperature = 0.2, json = true)
            Diag.log("title.try", "provider" to p0.id, "model" to m, "code" to r.code)
            if (t == null) { Diag.log("title.fail", "code" to r.code); return null }
            text = t
        } else {
            val out = Router.chat(base(), apiKey, models, system, prompt,
                extract = { json -> textOf(json) },
                bodyFor = { Router.bodyStructured(system, prompt) },
                onAttempt = { m, code -> Diag.log("title.try", "model" to m, "code" to code) })
            if (!out.ok) {
                Diag.log("title.fail", "code" to out.code, "error" to errorLine(out.lastBody))
                return null
            }
            text = out.text
        }
        return try {
            val a = text.indexOf('{')
            val b = text.lastIndexOf('}')
            val json = JSONObject(text.substring(a, b + 1))
            val name = json.optString("name").trim().take(40)
            val g = if (json.isNull("group")) null else json.optString("group").trim().ifBlank { null }
            val sum = json.optString("summary").trim().take(120)
            Diag.log("title.ok", "chars" to name.length, "group" to (g != null), "sum" to sum.length)
            Triple(name.ifBlank { null }, g, sum)
        } catch (e: Throwable) {
            Diag.log("title.parse", "type" to e.javaClass.simpleName)
            null
        }
    }

    /** a function call inside an answer, if there is one */
    fun functionCallOf(json: String): Tools.Call? = try {
        val o = JSONObject(json)
        val parts = o.getJSONArray("candidates").getJSONObject(0)
            .getJSONObject("content").getJSONArray("parts")
        var found: Tools.Call? = null
        for (i in 0 until parts.length()) {
            val fc = parts.getJSONObject(i).optJSONObject("functionCall") ?: continue
            val name = fc.optString("name")
            if (Tools.known(name)) found = Tools.Call(name, fc.optJSONObject("args")?.toString() ?: "{}")
        }
        found
    } catch (e: Throwable) { null }

    /** one turn with the tools on the table: the model's call, or its words */
    fun turnWithTools(
        apiKey: String,
        system: String,
        user: String,
        call: Tools.Call? = null,
        result: String = ""
    ): Pair<String, Tools.Call?> {
        val p = prov()
        val out = turnOne(p, apiKey, system, user, call, result)
        if (out.first.isNotBlank() || out.second != null) return out
        val ctx = app ?: return out
        val next = Providers.switchNext(ctx, p) ?: return out
        val k = Providers.key(ctx, next) ?: return out
        Diag.log("provider.retry", "from" to p.id, "to" to next.id, "tools" to true)
        return turnOne(next, k, system, user, call, result)
    }

    private fun turnOne(p: Providers.P, key: String, system: String, user: String,
                        call: Tools.Call?, result: String): Pair<String, Tools.Call?> {
        val avail = listModels(key)
        val models = Router.order(avail)
        if (models.isEmpty()) return "" to null
        if (p.kind == Providers.Kind.OPENAI) {
            val m = pickOa(models)
            val (t, c) = Oa.turnWithTools(p.base, key, m, system, user, call, result)
            if (c != null) return "" to c
            return t to null
        }
        val tools = Tools.declarations()
        for (m in models) {
            val body = if (call == null) Router.bodyWithTools(system, user, tools)
            else Router.bodyWithToolResult(system, user, tools, call.name, call.args, result)
            val r = Router.post(Router.url(p.base, m), body, key)
            Diag.log("tool.turn", "model" to m, "code" to r.code, "call" to (call?.name ?: "-"))
            if (r.code !in 200..299) continue
            val c = functionCallOf(r.text)
            if (c != null) return "" to c
            val text = textOf(r.text)
            if (text != null) return text to null
        }
        return "" to null
    }

    /** the router's JSON out of the model's answer */
    private fun parseRouter(content: String, model: String): RouterOut {
        return try {
            val a = content.indexOf('{')
            val b = content.lastIndexOf('}')
            if (a < 0 || b <= a) return RouterOut("unknown", "radio", content.take(200), false, model)
            val json = JSONObject(content.substring(a, b + 1))
            Diag.log("router.ok", "action" to json.optString("action"),
                "present" to json.optString("present"), "model" to model)
            RouterOut(json.optString("action", "unknown"), json.optString("present", "radio"),
                json.optString("reply", ""), true, model)
        } catch (e: Exception) {
            Diag.log("router.parse", "type" to e.javaClass.simpleName, "model" to model)
            RouterOut("unknown", "radio", "", false, model)
        }
    }

    /** a recording: the audio itself goes in inlineData, Gemini understands it directly */
    fun routeAudio(apiKey: String, model: String, available: List<String>, mime: String,
                   base64: String, prompt: String): RouterOut {
        val out = audioOne(apiKey, available, mime, base64, prompt)
        if (out.ok) return out
        return tryOther(out.code) { _, k -> audioOne(k, available, mime, base64, prompt) } ?: out
    }

    private fun audioOne(apiKey: String, available: List<String>, mime: String,
                         base64: String, prompt: String): RouterOut {
        val p = prov()
        if (p.kind == Providers.Kind.OPENAI) {
            // these providers do not listen to audio in the chat: a speech model writes it down first
            val words = Oa.transcribe(p.base, apiKey, SPEECH_MODEL, mime, base64)
            if (words.isNullOrBlank()) {
                Diag.log("router.fail", "provider" to p.id, "audio" to true, "speech" to false)
                return RouterOut("unknown", "radio", "", false, "", 0)
            }
            Diag.log("speech.ok", "provider" to p.id, "chars" to words.length)
            return routeOne(apiKey, "", prompt + "\n" + words, available)
        }
        val avail = if (available.isEmpty()) listModels(apiKey) else available
        val audioModels = Router.order(avail, audio = true)
        val out = Router.chat(base(), apiKey, audioModels, SYSTEM, prompt,
            extract = { json -> textOf(json) },
            bodyFor = { Router.bodyAudio(SYSTEM, prompt, mime, base64) },
            audio = true,
            onAttempt = { m, code -> Diag.log("router.try", "model" to m, "code" to code, "audio" to true) })
        if (!out.ok) {
            Diag.log("router.fail", "code" to out.code, "error" to errorLine(out.lastBody), "audio" to true)
            return RouterOut("unknown", "radio", "", false, out.model, out.code)
        }
        return parseRouter(out.text, out.model)
    }

    /**
     * خطوة الذاكرة: سؤال صغير للموديل يرجّع حقائق دائمة كـJSON.
     * مسار جوجل ومسار OpenAI-compatible الاتنين.
     */
    fun memoryNotes(apiKey: String, system: String, turn: String): String {
        val p = prov()
        val models = listModels(apiKey)
        if (models.isEmpty()) return ""
        return if (p.kind == Providers.Kind.OPENAI) {
            val m = pickOa(models)
            val (t, r) = Oa.chat(p.base, apiKey, m, system, turn, temperature = 0.1, json = true)
            Diag.log("memory.try", "provider" to p.id, "code" to r.code)
            t ?: ""
        } else {
            var text = ""
            for (m in Router.order(models)) {
                val out = Router.chat(base(), apiKey, listOf(m), system, turn,
                    extract = { json -> textOf(json) },
                    bodyFor = { Router.bodyStructured(system, turn) },
                    onAttempt = { mm, code -> Diag.log("memory.try", "model" to mm, "code" to code) })
                if (out.ok) { text = out.text; break }
            }
            text
        }
    }

    /**
     * The router turn. Chat models only, the native generateContent endpoint, and if a model is not
     * allowed for this key the next one is tried - the user hears which one answered.
     */
    fun route(apiKey: String, model: String, sentence: String, available: List<String> = emptyList()): RouterOut {
        val out = routeOne(apiKey, model, sentence, available)
        if (out.ok) return out
        return tryOther(out.code) { _, k -> routeOne(k, model, sentence, available) } ?: out
    }

    private fun routeOne(apiKey: String, model: String, sentence: String, available: List<String>): RouterOut {
        val p = prov()
        if (p.kind == Providers.Kind.OPENAI) return routeOa(apiKey, sentence, available)
        val avail = if (available.isEmpty()) listModels(apiKey) else available
        // the model is chosen here, not by the user: fastest chat model first
        val models = Router.order(avail)
        val out = Router.chat(base(), apiKey, models, SYSTEM, sentence,
            extract = { json -> textOf(json) },
            onAttempt = { m, code -> Diag.log("router.try", "model" to m, "code" to code) })
        if (!out.ok) {
            // the provider's own words: status and message, redacted - never the request body
            Diag.log("router.fail", "code" to out.code, "tried" to out.tried.size,
                "error" to errorLine(out.lastBody))
            return RouterOut("unknown", "radio", "", false, out.model, out.code)
        }
        return parseRouter(out.text, out.model)
    }

    /** the same turn, on a provider that speaks the OpenAI shape */
    private fun routeOa(apiKey: String, sentence: String, available: List<String>): RouterOut {
        val p = prov()
        val models = if (available.isEmpty()) listModels(apiKey) else available
        val order = if (models.isEmpty()) emptyList() else listOf(pickOa(models))
        if (order.isEmpty()) return RouterOut("unknown", "radio", "", false, "", 0)
        var last = 0
        for (m in order) {
            val (text, r) = Oa.chat(p.base, apiKey, m, SYSTEM, sentence)
            last = r.code
            Diag.log("router.try", "provider" to p.id, "model" to m, "code" to r.code)
            if (text != null) return parseRouter(text, m)
        }
        Diag.log("router.fail", "provider" to p.id, "code" to last, "error" to errorLineOf(last))
        return RouterOut("unknown", "radio", "", false, "", last)
    }

    /** the model that answers when the user did not pick one: the first the key offers */
    private fun pickOa(models: List<String>): String =
        models.firstOrNull { Router.isChatModel(it) } ?: models.first()

    private fun errorLineOf(code: Int): String = when (code) {
        401, 403 -> "unauthorized"
        402 -> "no credits"
        429 -> "rate limited"
        else -> "http " + code
    }
}
