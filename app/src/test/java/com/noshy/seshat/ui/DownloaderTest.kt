package com.noshy.seshat.ui

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.ServerSocket
import java.net.Socket
import java.util.Random
import kotlin.concurrent.thread

/**
 * The download, for real: a local HTTP server that speaks Range, and a client that stops in the
 * middle and continues from the byte it reached. No Android, no network.
 */
class DownloaderTest {

    private val body: ByteArray = ByteArray(900_000).also { b ->
        Random(7).nextBytes(b)
        // the signature goes on last: random bytes would overwrite it otherwise
        "%PDF-1.4\n".toByteArray().copyInto(b, 0)
    }

    private val server = ServerSocket(0)
    private val mode = HashMap<String, String>()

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
            val r = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.ISO_8859_1))
            val first = r.readLine() ?: return
            val path = first.split(" ").getOrNull(1) ?: "/"
            var range: String? = null
            while (true) {
                val line = r.readLine() ?: break
                if (line.isEmpty()) break
                if (line.lowercase().startsWith("range:")) range = line.substringAfter(":").trim()
            }
            val out = s.getOutputStream()
            when {
                path.startsWith("/page") -> {
                    val html = "<html><body>t.me channel page</body></html>".toByteArray()
                    out.write(("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\n" +
                        "Content-Length: ${html.size}\r\nConnection: close\r\n\r\n").toByteArray())
                    out.write(html)
                }
                path.startsWith("/fake.pdf") -> {
                    val bad = "this is not a pdf at all".toByteArray()
                    out.write(("HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\n" +
                        "Content-Length: ${bad.size}\r\nConnection: close\r\n\r\n").toByteArray())
                    out.write(bad)
                }
                else -> {
                    if (range == null) {
                        out.write(("HTTP/1.1 200 OK\r\nContent-Type: application/pdf\r\n" +
                            "ETag: \"abc\"\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n").toByteArray())
                        out.write(body)
                    } else {
                        val from = range.substringAfter("bytes=").substringBefore("-").toIntOrNull() ?: 0
                        val slice = body.copyOfRange(from, body.size)
                        out.write(("HTTP/1.1 206 Partial Content\r\nContent-Type: application/pdf\r\n" +
                            "ETag: \"abc\"\r\nContent-Range: bytes $from-${body.size - 1}/${body.size}\r\n" +
                            "Content-Length: ${slice.size}\r\nConnection: close\r\n\r\n").toByteArray())
                        out.write(slice)
                    }
                }
            }
            out.flush()
        } catch (e: Throwable) {
        } finally {
            try { s.close() } catch (_: Throwable) { }
        }
    }

    private fun base(): String = "http://127.0.0.1:${server.localPort}"

    @Test
    fun stopsInTheMiddleAndContinuesFromThere() {
        start()
        val part = File.createTempFile("dljob", ".part").apply { delete() }
        val url = base() + "/file.pdf"
        val probe = Downloader.probe(url)
        assertTrue("probe must see a file", probe.isFile)
        assertEquals("probe must read the length", body.size.toLong(), probe.total)

        var seen = 0L
        val first = Downloader.download(
            DlJob("t1", url, "file.pdf", part.absolutePath, probe.total, 0L, probe.etag, probe.lastMod),
            { d, _ -> seen = d }, { seen >= 200_000 })
        assertEquals("the first run must stop, not fail: ${first.state} ${first.error}", "paused", first.state)
        val atPause = part.length()
        assertTrue("something must be on disk: $atPause", atPause in 1 until body.size.toLong())

        val second = Downloader.download(first.copy(state = "running"), { _, _ -> }, { false })
        assertEquals("the second run must finish", "done", second.state)
        assertEquals("the file must be whole", body.size.toLong(), part.length())
        assertTrue("the bytes must be the same bytes", part.readBytes().contentEquals(body))
        part.delete()
    }

    @Test
    fun aPageIsNotAFile() {
        start()
        val probe = Downloader.probe(base() + "/page")
        assertFalse(probe.ok)
        assertEquals("html", probe.reason)
        val part = File.createTempFile("dljob2", ".part").apply { delete() }
        val res = Downloader.download(
            DlJob("t2", base() + "/page", "page", part.absolutePath), { _, _ -> }, { false })
        assertEquals("a page must not be saved as a file", "failed", res.state)
        assertEquals("html", res.error)
    }

    @Test
    fun aFileNamedPdfWithoutTheSignatureIsThrownAway() {
        start()
        val part = File.createTempFile("dljob3", ".part").apply { delete() }
        val res = Downloader.download(
            DlJob("t3", base() + "/fake.pdf", "fake.pdf", part.absolutePath), { _, _ -> }, { false })
        assertEquals("notpdf", res.error)
        assertFalse("the bad file must be gone", part.exists())
    }
}
