package com.noshy.seshat.ui

import org.json.JSONArray
import org.json.JSONObject

import java.io.BufferedReader
import java.net.HttpURLConnection
import java.net.URL

/**
 * The Gemini router request, built by hand and kept away from Android so its exact shape can be
 * tested on a plain JVM against a local server.
 *
 * The native endpoint is `v1beta/models/{model}:generateContent`, with `systemInstruction` and
 * `contents[].parts[].text`. It is not the OpenAI-compatible shape, and the chat models are not the
 * speech or embedding ones: picking a text-to-speech model is exactly why the router used to fail.
 */
object Router {

    /** Models that answer a chat turn. Anything for speech, images, embeddings or Gemma is out. */
    fun isChatModel(name: String): Boolean {
        val n = name.lowercase().removePrefix("models/")
        val bad = listOf("tts", "embedding", "embed", "image", "imagen", "vision", "audio", "veo",
            "aqa", "learnlm", "gemma", "live", "native-audio", "robotics", "computer-use")
        if (bad.any { n.contains(it) }) return false
        return n.startsWith("gemini-")
    }

    /** Text: the lite model first, it is the fastest; the bigger ones only if it cannot answer. */
    private val PREFERRED_TEXT = listOf(
        "gemini-flash-lite-latest", "gemini-flash-latest", "gemini-2.5-flash",
        "gemini-pro-latest", "gemini-2.5-pro", "gemini-2.0-flash"
    )

    /**
     * A recording needs a model that takes audio in. The list endpoint does not say so for every
     * model, so the order starts with the ones that do and the request itself is the proof: a model
     * that refuses the audio moves the turn to the next one.
     */
    private val PREFERRED_AUDIO = listOf(
        "gemini-flash-lite-latest", "gemini-flash-latest", "gemini-2.5-flash",
        "gemini-2.5-pro", "gemini-pro-latest"
    )

    /** Every chat model, best first: the preferred ones, then whatever else the key offers. */
    fun order(available: List<String>, audio: Boolean = false): List<String> {
        val chat = available.map { it.removePrefix("models/") }.filter { isChatModel(it) }
        val preferred = if (audio) PREFERRED_AUDIO else PREFERRED_TEXT
        val head = preferred.filter { p -> chat.any { it == p } }
        val rest = chat.filterNot { it in head }
        return (head + rest).distinct()
    }

    fun pick(available: List<String>): String? = order(available).firstOrNull()

    private fun esc(s: String): String {
        val b = StringBuilder()
        for (c in s) when (c) {
            '"' -> b.append("\\\"")
            '\\' -> b.append("\\\\")
            '\n' -> b.append("\\n")
            '\r' -> b.append("\\r")
            '\t' -> b.append("\\t")
            else -> if (c < ' ') b.append("\\u%04x".format(c.code)) else b.append(c)
        }
        return b.toString()
    }

    /** the exact request body for one turn */
    fun body(system: String, user: String, temperature: Double = 0.1): String = buildString {
        append("{\"systemInstruction\":{\"parts\":[{\"text\":\"").append(esc(system)).append("\"}]},")
        append("\"contents\":[{\"role\":\"user\",\"parts\":[{\"text\":\"").append(esc(user)).append("\"}]}],")
        append("\"generationConfig\":{\"temperature\":").append(temperature).append("}")
        append("}")
    }

    /** the naming turn: a JSON answer the model cannot dress up as prose */
    fun bodyStructured(system: String, prompt: String): String {
        val schema = JSONObject()
            .put("type", "OBJECT")
            .put("properties", JSONObject()
                .put("name", JSONObject().put("type", "STRING")
                    .put("description", "اسم قصير بالعربي بدون امتداد ولا شرطات سفلية"))
                .put("group", JSONObject().put("type", "STRING").put("nullable", true)
                    .put("description", "اسم جروب موجود بالحرف أو null"))
                .put("summary", JSONObject().put("type", "STRING")
                    .put("description", "سطر واحد قصير يوصف الملف بالعربي")))
            .put("required", JSONArray().put("name").put("summary"))
        val gen = JSONObject()
            .put("temperature", 0.2)
            .put("responseMimeType", "application/json")
            .put("responseSchema", schema)
        return turn(system, prompt, null, gen)
    }

    /** the first turn: the tools are offered with the question */
    fun bodyWithTools(system: String, user: String, tools: String): String {
        val gen = JSONObject().put("temperature", 0.2)
        return turn(system, user, tools, gen)
    }

    /** the second turn: the model's call, and what the app found when it ran it */
    fun bodyWithToolResult(
        system: String,
        user: String,
        tools: String,
        callName: String,
        callArgs: String,
        result: String
    ): String {
        val gen = JSONObject().put("temperature", 0.2)
        val contents = JSONArray()
        contents.put(JSONObject().put("role", "user")
            .put("parts", JSONArray().put(JSONObject().put("text", user))))
        contents.put(JSONObject().put("role", "model").put("parts", JSONArray().put(
            JSONObject().put("functionCall", JSONObject()
                .put("name", callName)
                .put("args", argsOf(callArgs)))
        )))
        contents.put(JSONObject().put("role", "user").put("parts", JSONArray().put(
            JSONObject().put("functionResponse", JSONObject()
                .put("name", callName)
                .put("response", argsOf(result)))
        )))
        val root = JSONObject()
            .put("systemInstruction", JSONObject().put("parts",
                JSONArray().put(JSONObject().put("text", system))))
            .put("contents", contents)
            .put("generationConfig", gen)
        if (tools.isNotBlank()) root.put("tools", JSONArray().put(
            JSONObject().put("functionDeclarations", JSONArray(tools))))
        return root.toString()
    }

    /** وسيطة الفعل أو نتيجة الفعل: JSON زي ما هو، أو نص لو مش JSON */
    private fun argsOf(raw: String): Any = try {
        if (raw.isBlank()) JSONObject() else JSONObject(raw)
    } catch (e: Throwable) {
        raw
    }

    /** جسم واحد مبني بـJSONObject: مفيش لزق نصوص ولا أقواس زيادة */
    private fun turn(system: String, user: String, tools: String?, gen: JSONObject): String {
        val contents = JSONArray().put(
            JSONObject().put("role", "user")
                .put("parts", JSONArray().put(JSONObject().put("text", user)))
        )
        val root = JSONObject()
            .put("systemInstruction", JSONObject().put("parts",
                JSONArray().put(JSONObject().put("text", system))))
            .put("contents", contents)
            .put("generationConfig", gen)
        if (tools != null) root.put("tools", JSONArray().put(
            JSONObject().put("functionDeclarations", JSONArray(tools))))
        return root.toString()
    }

    fun url(base: String, model: String): String =
        "$base/models/${model.removePrefix("models/")}:generateContent"

    data class Resp(val code: Int, val text: String)

    fun post(url: String, body: String, key: String): Resp {
        // الجسم لازم يكون JSON صالح قبل ما يتبعت: ٤٠٠ من جوجل على جسم مقطوع مش خطأ موديل
        try {
            JSONObject(body)
        } catch (e: Throwable) {
            Diag.log("router.json_invalid", "len" to body.length, "head" to body.take(200),
                "type" to e.javaClass.simpleName)
            return Resp(400, "invalid json")
        }
        var c: HttpURLConnection? = null
        return try {
            c = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                setRequestProperty("x-goog-api-key", key)
                setRequestProperty("Content-Type", "application/json")
                connectTimeout = 15000
                readTimeout = 40000
                doOutput = true
            }
            c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = c.responseCode
            val stream = if (code in 200..299) c.inputStream else c.errorStream
            val text = stream?.bufferedReader()?.use(BufferedReader::readText) ?: ""
            Resp(code, text)
        } catch (e: Throwable) {
            Resp(-1, e.javaClass.simpleName)
        } finally {
            try { c?.disconnect() } catch (_: Throwable) { }
        }
    }

    data class Out(
        val ok: Boolean, val text: String, val model: String, val code: Int,
        val tried: List<String>, val lastBody: String = ""
    )

    /**
     * Asks the models in order and stops at the first one that answers. A model the key may not use
     * (404/403) or a rejected request (400) moves to the next model instead of failing the turn.
     */
    fun chat(
        base: String,
        key: String,
        models: List<String>,
        system: String,
        user: String,
        extract: (String) -> String?,
        onAttempt: (String, Int) -> Unit = { _, _ -> },
        bodyFor: (String) -> String = { body(system, user) },
        audio: Boolean = false
    ): Out {
        val tried = ArrayList<String>()
        var lastCode = 0
        var lastBody = ""
        for (m in order(models, audio)) {
            tried.add(m)
            val r = post(url(base, m), bodyFor(m), key)
            lastCode = r.code
            lastBody = r.text
            onAttempt(m, r.code)
            if (r.code in 200..299) {
                val text = extract(r.text)
                if (text != null) return Out(true, text, m, r.code, tried)
            }
            // ٤٠٠ معناها الطلب نفسه غلط: مفيش فايدة نجرب عشرين موديل على نفس الطلب
            if (r.code == 400 || r.code == 401 || r.code == 403) break
        }
        return Out(false, "", tried.lastOrNull() ?: "", lastCode, tried, lastBody)
    }

    /** the request body when the turn carries a recording: inlineData, not a file reference */
    fun bodyAudio(system: String, prompt: String, mime: String, base64: String): String {
        val parts = JSONArray()
            .put(JSONObject().put("text", prompt))
            .put(JSONObject().put("inlineData", JSONObject().put("mimeType", mime).put("data", base64)))
        val root = JSONObject()
            .put("systemInstruction", JSONObject().put("parts",
                JSONArray().put(JSONObject().put("text", system))))
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
            .put("generationConfig", JSONObject().put("temperature", 0.2))
        return root.toString()
    }

    /**
     * The same turn, streamed: `:streamGenerateContent?alt=sse`, one delta at a time. [onDelta] is
     * called as text arrives so the chat can show the first word long before the last one.
     */
    fun stream(
        base: String,
        key: String,
        models: List<String>,
        bodyFor: (String) -> String,
        extract: (String) -> String?,
        onDelta: (String) -> Unit,
        onAttempt: (String, Int) -> Unit = { _, _ -> },
        cancelled: () -> Boolean = { false },
        audio: Boolean = false
    ): Out {
        val tried = ArrayList<String>()
        var lastCode = 0
        var lastBody = ""
        for (m in order(models, audio)) {
            if (cancelled()) break
            tried.add(m)
            var c: HttpURLConnection? = null
            try {
                c = (URL("$base/models/${m.removePrefix("models/")}:streamGenerateContent?alt=sse")
                    .openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    setRequestProperty("x-goog-api-key", key)
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("Accept", "text/event-stream")
                    connectTimeout = 15000
                    readTimeout = 60000
                    doOutput = true
                }
                c.outputStream.use { it.write(bodyFor(m).toByteArray(Charsets.UTF_8)) }
                val code = c.responseCode
                lastCode = code
                onAttempt(m, code)
                if (code !in 200..299) {
                    lastBody = c.errorStream?.bufferedReader()?.use(BufferedReader::readText) ?: ""
                    continue
                }
                val sb = StringBuilder()
                c.inputStream.bufferedReader().use { r ->
                    while (true) {
                        val line = r.readLine() ?: break
                        if (cancelled()) break
                        if (!line.startsWith("data:")) continue
                        val payload = line.removePrefix("data:").trim()
                        if (payload.isEmpty() || payload == "[DONE]") continue
                        val delta = extract(payload) ?: continue
                        if (delta.isEmpty()) continue
                        sb.append(delta)
                        onDelta(delta)
                    }
                }
                return Out(true, sb.toString(), m, code, tried, "")
            } catch (e: Throwable) {
                lastBody = e.javaClass.simpleName
            } finally {
                try { c?.disconnect() } catch (_: Throwable) { }
            }
        }
        return Out(false, "", tried.lastOrNull() ?: "", lastCode, tried, lastBody)
    }
}
