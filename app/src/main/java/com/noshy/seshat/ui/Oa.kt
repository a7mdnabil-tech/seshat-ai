package com.noshy.seshat.ui

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import android.util.Base64

/**
 * The OpenAI-compatible half of the provider layer: one client for Groq, Cerebras and OpenRouter.
 * Everything it sends is JSON it builds here; the key only ever travels in a header.
 */
object Oa {

    data class Resp(val code: Int, val body: String, val ms: Long)

    private fun conn(url: String, key: String, contentType: String, accept: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            setRequestProperty("Authorization", "Bearer " + key)
            setRequestProperty("Content-Type", contentType)
            setRequestProperty("Accept", accept)
            connectTimeout = 15000
            readTimeout = 60000
        }

    /** one POST with the same patience as the Google path: 429 and 5xx are retried, then given up */
    fun post(base: String, path: String, body: String, key: String): Resp {
        val url = base.trimEnd('/') + path
        var attempt = 0
        var last = Resp(-1, "no attempt", 0)
        while (attempt < 4) {
            attempt++
            val t0 = System.currentTimeMillis()
            var c: HttpURLConnection? = null
            try {
                c = conn(url, key, "application/json", "application/json")
                c.requestMethod = "POST"
                c.doOutput = true
                c.outputStream.use { it.write(body.toByteArray()) }
                val code = c.responseCode
                val stream = if (code in 200..299) c.inputStream else c.errorStream
                val text = stream?.bufferedReader()?.use(BufferedReader::readText) ?: ""
                val r = Resp(code, text, System.currentTimeMillis() - t0)
                Diag.log("oa", "path" to path, "code" to code, "ms" to r.ms, "attempt" to attempt)
                if (code == 429 || code == 503 || code == 500 || code == 502) {
                    last = r
                    Thread.sleep(if (attempt == 1) 1200L else 3500L)
                    continue
                }
                return r
            } catch (e: Exception) {
                Diag.log("oa.error", "path" to path, "type" to e.javaClass.simpleName, "attempt" to attempt)
                last = Resp(-1, e.message ?: "error", System.currentTimeMillis() - t0)
                Thread.sleep(800L * attempt)
            } finally {
                try { c?.disconnect() } catch (_: Exception) { }
            }
        }
        return last
    }

    /** the ids this key can chat with, without the audio and embedding models */
    fun models(base: String, key: String): List<String> {
        var c: HttpURLConnection? = null
        val r = try {
            c = conn(base.trimEnd('/') + "/models", key, "application/json", "application/json")
            c.requestMethod = "GET"
            val code = c.responseCode
            val stream = if (code in 200..299) c.inputStream else c.errorStream
            Resp(code, stream?.bufferedReader()?.use(BufferedReader::readText) ?: "", 0)
        } catch (e: Exception) {
            Resp(-1, e.message ?: "error", 0)
        } finally {
            try { c?.disconnect() } catch (_: Exception) { }
        }
        Diag.log("oa.models", "code" to r.code)
        if (r.code != 200) return emptyList()
        return try {
            val arr = JSONObject(r.body).optJSONArray("data") ?: JSONArray()
            (0 until arr.length()).mapNotNull { i ->
                val id = arr.getJSONObject(i).optString("id").trim()
                if (id.isBlank()) null
                else if (id.contains("whisper") || id.contains("tts") || id.contains("embed") ||
                    id.contains("guard") || id.contains("rerank")) null
                else id
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    private fun messages(system: String, user: String): JSONArray = JSONArray().apply {
        if (system.isNotBlank()) put(JSONObject().put("role", "system").put("content", system))
        put(JSONObject().put("role", "user").put("content", user))
    }

    private fun body(model: String, system: String, user: String, temperature: Double, json: Boolean): String {
        val o = JSONObject()
            .put("model", model)
            .put("messages", messages(system, user))
            .put("temperature", temperature)
        if (json) o.put("response_format", JSONObject().put("type", "json_object"))
        return o.toString()
    }

    /** the words of one answer, or the reason it did not come */
    fun chat(base: String, key: String, model: String, system: String, user: String,
             temperature: Double = 0.2, json: Boolean = false): Pair<String?, Resp> {
        val r = post(base, "/chat/completions", body(model, system, user, temperature, json), key)
        if (r.code !in 200..299) return null to r
        return contentOf(r.body) to r
    }

    fun contentOf(json: String): String? = try {
        JSONObject(json).getJSONArray("choices").getJSONObject(0)
            .getJSONObject("message").optString("content").ifBlank { null }
    } catch (e: Exception) {
        null
    }

    /** a function call inside an answer, if the model made one */
    fun callOf(json: String): Tools.Call? = try {
        val msg = JSONObject(json).getJSONArray("choices").getJSONObject(0).getJSONObject("message")
        val calls = msg.optJSONArray("tool_calls") ?: JSONArray()
        var found: Tools.Call? = null
        for (i in 0 until calls.length()) {
            val fn = calls.getJSONObject(i).optJSONObject("function") ?: continue
            val name = fn.optString("name")
            if (Tools.known(name)) found = Tools.Call(name, fn.optString("arguments").ifBlank { "{}" })
        }
        found
    } catch (e: Exception) {
        null
    }

    /** one turn with the tools on the table, in the shape these providers expect */
    fun turnWithTools(base: String, key: String, model: String, system: String, user: String,
                      call: Tools.Call? = null, result: String = ""): Pair<String, Tools.Call?> {
        val msgs = messages(system, user)
        if (call != null) {
            msgs.put(JSONObject().put("role", "assistant").put("content", JSONObject.NULL)
                .put("tool_calls", JSONArray().put(JSONObject()
                    .put("id", "call_1").put("type", "function")
                    .put("function", JSONObject().put("name", call.name).put("arguments", call.args.ifBlank { "{}" })))))
            msgs.put(JSONObject().put("role", "tool").put("tool_call_id", "call_1")
                .put("content", result.ifBlank { "{}" }))
        }
        val o = JSONObject()
            .put("model", model)
            .put("messages", msgs)
            .put("temperature", 0.2)
            .put("tools", JSONArray(Tools.openAi()))
        val r = post(base, "/chat/completions", o.toString(), key)
        Diag.log("oa.turn", "model" to model, "code" to r.code, "call" to (call?.name ?: "-"))
        if (r.code !in 200..299) return "" to null
        val c = callOf(r.body)
        if (c != null) return "" to c
        return (contentOf(r.body) ?: "") to null
    }

    /**
     * A recording, in the words of a speech model (Groq's Whisper): the audio is posted once and the
     * transcript goes back into the same router turn as typed text.
     */
    fun transcribe(base: String, key: String, model: String, mime: String, base64: String): String? {
        val boundary = "seshat" + System.currentTimeMillis()
        val audio = try { Base64.decode(base64, Base64.DEFAULT) } catch (e: Exception) { return null }
        val ext = when {
            mime.contains("mpeg") || mime.contains("mp3") -> "mp3"
            mime.contains("wav") -> "wav"
            mime.contains("ogg") -> "ogg"
            else -> "m4a"
        }
        val head = ("--$boundary\r\n" +
            "Content-Disposition: form-data; name=\"model\"\r\n\r\n$model\r\n" +
            "--$boundary\r\n" +
            "Content-Disposition: form-data; name=\"response_format\"\r\n\r\njson\r\n" +
            "--$boundary\r\n" +
            "Content-Disposition: form-data; name=\"file\"; filename=\"voice.$ext\"\r\n" +
            "Content-Type: $mime\r\n\r\n").toByteArray()
        val tail = "\r\n--$boundary--\r\n".toByteArray()
        var c: HttpURLConnection? = null
        val r = try {
            c = conn(base.trimEnd('/') + "/audio/transcriptions", key,
                "multipart/form-data; boundary=$boundary", "application/json")
            c.requestMethod = "POST"
            c.doOutput = true
            c.setFixedLengthStreamingMode(head.size + audio.size + tail.size)
            c.outputStream.use { out ->
                out.write(head); out.write(audio); out.write(tail)
            }
            val code = c.responseCode
            val stream = if (code in 200..299) c.inputStream else c.errorStream
            Resp(code, stream?.bufferedReader()?.use(BufferedReader::readText) ?: "", 0)
        } catch (e: Exception) {
            Resp(-1, e.message ?: "error", 0)
        } finally {
            try { c?.disconnect() } catch (_: Exception) { }
        }
        Diag.log("oa.speech", "code" to r.code, "bytes" to audio.size)
        if (r.code !in 200..299) return null
        return try { JSONObject(r.body).optString("text").trim().ifBlank { null } } catch (e: Exception) { null }
    }

    /**
     * The same answer, arriving in pieces: the provider sends one JSON object per line and the words
     * are handed over as they land. Returns the whole text, or null if the stream never opened.
     */
    fun stream(base: String, key: String, model: String, system: String, user: String,
               onDelta: (String) -> Unit): String? {
        val payload = JSONObject()
            .put("model", model)
            .put("messages", messages(system, user))
            .put("temperature", 0.2)
            .put("stream", true)
            .toString()
        var c: HttpURLConnection? = null
        val sb = StringBuilder()
        try {
            c = conn(base.trimEnd('/') + "/chat/completions", key, "application/json", "text/event-stream")
            c.requestMethod = "POST"
            c.doOutput = true
            c.outputStream.use { it.write(payload.toByteArray()) }
            val code = c.responseCode
            Diag.log("oa.stream", "code" to code)
            if (code !in 200..299) return null
            BufferedReader(InputStreamReader(c.inputStream)).use { r ->
                var line = r.readLine()
                while (line != null) {
                    if (line.startsWith("data:")) {
                        val chunk = line.removePrefix("data:").trim()
                        if (chunk == "[DONE]") break
                        val piece = try {
                            JSONObject(chunk).optJSONArray("choices")?.optJSONObject(0)
                                ?.optJSONObject("delta")?.optString("content") ?: ""
                        } catch (e: Exception) { "" }
                        if (piece.isNotEmpty()) { sb.append(piece); onDelta(piece) }
                    }
                    line = r.readLine()
                }
            }
            return sb.toString().ifBlank { null }
        } catch (e: Exception) {
            Diag.log("oa.stream.error", "type" to e.javaClass.simpleName)
            return sb.toString().ifBlank { null }
        } finally {
            try { c?.disconnect() } catch (_: Exception) { }
        }
    }
}
