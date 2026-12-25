package com.noshy.seshat.ui

import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * The local server, actually running: a real socket on 127.0.0.1, a real HTTP request, and the
 * contract the app promises - a token opens the door, no token does not.
 */
class LocalMcpTest {

    private fun get(port: Int, path: String, token: String?): Pair<Int, String> {
        val c = URL("http://127.0.0.1:$port$path").openConnection() as HttpURLConnection
        c.requestMethod = "GET"
        c.connectTimeout = 5000
        c.readTimeout = 5000
        if (token != null) c.setRequestProperty("Authorization", "Bearer $token")
        val code = c.responseCode
        val stream = if (code in 200..299) c.inputStream else c.errorStream
        val body = stream?.bufferedReader()?.use { it.readText() } ?: ""
        c.disconnect()
        return code to body
    }

    @Test
    fun tokenOpensTheDoorAndNothingElseDoes() {
        val pdf = File.createTempFile("seshat-mcp", ".pdf")
        PDDocument().use { d ->
            d.addPage(PDPage())
            d.save(pdf)
        }
        val ref = DocRef("t1", "اختبار.pdf", pdf.absolutePath, 1, pdf.length(), "fp")
        LocalMcp.init(null) { ref }
        val port = LocalMcp.start(8791)
        assertNotNull("the server did not open a port", port)
        try {
            val token = LocalMcp.token
            assertTrue("the token is too short to be a door: $token", token.length >= 16)

            val noToken = get(port!!, "/status", null)
            assertEquals("no token must be refused", 401, noToken.first)
            assertEquals("a wrong token must be refused", 401, get(port, "/status", "deadbeef").first)

            val status = get(port, "/status", token)
            assertEquals("a valid token must open /status", 200, status.first)
            assertTrue("status must name the app: ${status.second}", status.second.contains("\"seshat\""))
            assertTrue("status must carry the open file: ${status.second}", status.second.contains("\"pages\":1"))

            val pages = get(port, "/pages", token)
            assertEquals("a valid token must open /pages", 200, pages.first)
            assertTrue("pages must list page 0: ${pages.second}", pages.second.contains("\"index\":0"))

            assertEquals("an unknown path is 404", 404, get(port, "/nope", token).first)
        } finally {
            LocalMcp.stop()
            pdf.delete()
        }
    }

    @Test
    fun withNoFileOpenStatusStillAnswers() {
        LocalMcp.init(null) { null }
        val port = LocalMcp.start(8811)
        assertNotNull(port)
        try {
            val status = get(port!!, "/status", LocalMcp.token)
            assertEquals(200, status.first)
            assertTrue("file must be null: ${status.second}", status.second.contains("\"file\":null"))
        } finally {
            LocalMcp.stop()
        }
    }
}
