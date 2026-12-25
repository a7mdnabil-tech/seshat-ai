package com.noshy.seshat.ui

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/**
 * The router request, checked against a local server with a fake key: the endpoint, the body shape
 * and the header. No real key, no Google.
 */
class RouterTest {

    private val server = ServerSocket(0)
    private var lastPath = ""
    private var lastBody = ""
    private var lastKey = ""
    private var answerCode = 200
    private var answerBody = """{"candidates":[{"content":{"parts":[{"text":"{\"action\":\"analyze\",\"present\":\"buttons\",\"reply\":\"تمام\"}"}]}}]}"""
    private var perModel: MutableMap<String, Pair<Int, String>> = HashMap()

    @After
    fun down() { try { server.close() } catch (_: Throwable) { } }

    private fun start() {
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val s = try { server.accept() } catch (e: Throwable) { break }
                thread(isDaemon = true) { serve(s) }
            }
        }
    }

    private fun serve(s: Socket) {
        try {
            val input = s.getInputStream()
            val head = StringBuilder()
            var last4 = 0
            while (true) {
                val b = input.read()
                if (b < 0) break
                head.append(b.toChar())
                last4 = (last4 shl 8) or b
                if (last4 == 0x0D0A0D0A) break
            }
            val lines = head.toString().split("\r\n")
            val path = lines.firstOrNull()?.split(" ")?.getOrNull(1) ?: "/"
            var len = 0
            var key = ""
            for (l in lines.drop(1)) {
                val low = l.lowercase()
                if (low.startsWith("content-length:")) len = l.substringAfter(":").trim().toIntOrNull() ?: 0
                if (low.startsWith("x-goog-api-key:")) key = l.substringAfter(":").trim()
            }
            val raw = ByteArray(len)
            var read = 0
            while (read < len) {
                val n = input.read(raw, read, len - read)
                if (n <= 0) break
                read += n
            }
            lastPath = path
            lastBody = String(raw, 0, read, Charsets.UTF_8)
            lastKey = key
            if (path.contains("streamGenerateContent")) {
                val out = s.getOutputStream()
                out.write(("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\n" +
                    "Connection: close\r\n\r\n").toByteArray())
                out.flush()
                repeat(10) {
                    val chunk = "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"كلمة \"}]}}]}\r\n\r\n"
                    out.write(chunk.toByteArray(Charsets.UTF_8))
                    out.flush()
                    Thread.sleep(120)
                }
                return
            }
            val model = path.substringAfter("models/").substringBefore(":generateContent")
            val (code, body) = perModel[model] ?: (answerCode to answerBody)
            val bytes = body.toByteArray()
            val out = s.getOutputStream()
            out.write(("HTTP/1.1 $code OK\r\nContent-Type: application/json\r\n" +
                "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n").toByteArray())
            out.write(bytes)
            out.flush()
        } catch (e: Throwable) {
        } finally {
            try { s.close() } catch (_: Throwable) { }
        }
    }

    private fun base(): String = "http://127.0.0.1:${server.localPort}/v1beta"

    @Test
    fun theRequestIsTheNativeGenerateContentShape() {
        start()
        val out = Router.chat(base(), "fake-key", listOf("gemini-flash-latest"), "sys", "مرحبا",
            extract = { "ok" })
        assertTrue(out.ok)
        assertEquals("the endpoint must be generateContent",
            "/v1beta/models/gemini-flash-latest:generateContent", lastPath)
        assertEquals("the key travels in the header", "fake-key", lastKey)
        assertTrue("systemInstruction must be there", lastBody.contains("\"systemInstruction\""))
        assertTrue("contents must be there", lastBody.contains("\"contents\""))
        assertTrue("parts must carry text", lastBody.contains("\"parts\":[{\"text\":\"مرحبا\"}]"))
        assertFalse("the OpenAI shape must be gone", lastBody.contains("\"messages\""))
        assertFalse("no model field inside the body", lastBody.contains("\"model\":"))
    }

    @Test
    fun aModelTheKeyCannotUseFallsThroughToTheNextOne() {
        start()
        perModel["gemini-2.5-flash"] = 404 to """{"error":{"status":"NOT_FOUND","message":"model not found"}}"""
        perModel["gemini-flash-latest"] = 404 to """{"error":{"status":"NOT_FOUND","message":"nope"}}"""
        val out = Router.chat(base(), "fake-key",
            listOf("gemini-2.5-flash", "gemini-flash-latest", "gemini-2.5-pro"), "s", "u",
            extract = { "answered" })
        assertTrue("a later model must answer: ${out.tried}", out.ok)
        assertEquals("gemini-2.5-pro", out.model)
        assertEquals(3, out.tried.size)
    }

    @Test
    fun speechAndEmbeddingModelsAreNeverChosen() {
        val offered = listOf(
            "gemini-2.5-flash-preview-tts", "gemini-2.5-pro-preview-tts", "gemma-4-26b-a4b-it",
            "gemma-4-31b-it", "gemini-flash-latest", "gemini-flash-lite-latest",
            "gemini-pro-latest", "gemini-2.5-pro", "text-embedding-004"
        )
        // the fastest chat model comes first: the lite one
        assertEquals("gemini-flash-lite-latest", Router.pick(offered))
        val order = Router.order(offered)
        assertFalse(order.any { it.contains("tts") })
        assertFalse(order.any { it.contains("gemma") })
        assertFalse(order.any { it.contains("embedding") })
        assertEquals(listOf("gemini-flash-lite-latest", "gemini-flash-latest", "gemini-pro-latest",
            "gemini-2.5-pro"), order)
        // a recording asks for the audio-capable order first
        assertTrue(Router.order(offered, audio = true).first() == "gemini-flash-lite-latest")
    }
    /** the first word must land long before the last one: that is the whole point of streaming */
    @Test
    fun streamingShowsTheFirstWordLongBeforeTheEnd() {
        start()
        val t0 = System.currentTimeMillis()
        var first = 0L
        var chunks = 0
        val out = Router.stream(base(), "fake-key", listOf("gemini-flash-latest"),
            bodyFor = { Router.body("s", "u") },
            extract = { "كلمة " },
            onDelta = { chunks++; if (first == 0L) first = System.currentTimeMillis() - t0 })
        val total = System.currentTimeMillis() - t0
        assertTrue("the stream must be ok: ${out.code}", out.ok)
        assertEquals("every chunk must be counted", 10, chunks)
        assertTrue("the first word must arrive early, was $first ms", first < 500)
        assertTrue("the whole answer takes longer, was $total ms", total > 900)
        assertEquals(10 * "كلمة ".length, out.text.length)
    }
    /** the naming turn asks for JSON with a schema, so the answer cannot come back as prose */
    @Test
    fun theNamingTurnAsksForStructuredJson() {
        // org.json بيهرّب الشرطة المائلة ("application\/json") وده JSON صالح، فبنفكّها قبل المقارنة
        val body = Router.bodyStructured("sys", "اسم الملف: ورقة.pdf").replace("\\/", "/")
        assertTrue(body.contains("\"responseMimeType\":\"application/json\""))
        assertTrue(body.contains("\"responseSchema\""))
        assertTrue(body.contains("\"name\""))
        assertTrue(body.contains("\"group\""))
        assertTrue(body.contains("\"required\":[\"name\",\"summary\"]"))
        assertFalse(body.contains("\"messages\""))
    }
}
