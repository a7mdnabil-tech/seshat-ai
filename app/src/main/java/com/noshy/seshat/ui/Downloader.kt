package com.noshy.seshat.ui

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL

/**
 * A download that can stop anywhere and continue later.
 *
 * Nothing here touches Android: it is sockets and files, so the resume path can be tested on a
 * plain JVM. The app's service drives it and the chat only shows it.
 */
data class DlJob(
    val id: String,
    val url: String,
    val name: String,
    val partPath: String,
    val total: Long = -1L,
    val done: Long = 0L,
    val etag: String? = null,
    val lastMod: String? = null,
    /** running | paused | done | failed */
    val state: String = "running",
    val error: String? = null
) {
    val finished: Boolean get() = state == "done"
    val active: Boolean get() = state == "running" || state == "paused"
}

object Downloader {

    /** what a link says about itself before a single byte is saved */
    data class Probe(
        val ok: Boolean,
        val isFile: Boolean,
        val name: String,
        val total: Long = -1L,
        val type: String? = null,
        val etag: String? = null,
        val lastMod: String? = null,
        /** html | empty | http | net */
        val reason: String? = null,
        val code: Int = 0
    )

    private const val TIMEOUT = 20000

    private fun open(url: String): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.instanceFollowRedirects = true
        c.connectTimeout = TIMEOUT
        c.readTimeout = TIMEOUT
        c.setRequestProperty("User-Agent", "Seshat/1.0 (Android)")
        c.setRequestProperty("Accept", "*/*")
        return c
    }

    fun nameFrom(url: String, disposition: String?): String {
        // Content-Disposition wins: it is what the server calls the file
        val cd = disposition ?: ""
        val star = Regex("filename\\*=UTF-8''([^;]+)", RegexOption.IGNORE_CASE).find(cd)?.groupValues?.get(1)
        val plain = Regex("filename=\"?([^\";]+)\"?", RegexOption.IGNORE_CASE).find(cd)?.groupValues?.get(1)
        val fromHeader = (star ?: plain)?.let { java.net.URLDecoder.decode(it, "UTF-8") }
        val fromUrl = try {
            val p = URL(url).path.substringAfterLast('/')
            if (p.isBlank()) null else java.net.URLDecoder.decode(p, "UTF-8")
        } catch (e: Throwable) { null }
        return (fromHeader ?: fromUrl ?: "ملف").substringAfterLast('/').substringAfterLast('\\')
            .take(80).ifBlank { "ملف" }
    }

    /**
     * Ask the link what it is. A page is not a file: t.me/…, a Drive preview, a login wall - all of
     * them answer with HTML, and none of them is saved as if it were the document.
     */
    fun probe(url: String): Probe {
        var c: HttpURLConnection? = null
        return try {
            c = open(url)
            c.requestMethod = "GET"
            c.setRequestProperty("Range", "bytes=0-0")
            val code = c.responseCode
            if (code !in 200..299) {
                return Probe(false, false, nameFrom(url, null), reason = "http", code = code)
            }
            val type = c.contentType?.lowercase()
            val name = nameFrom(url, c.getHeaderField("Content-Disposition"))
            val len = c.getHeaderField("Content-Range")?.substringAfterLast('/')?.toLongOrNull()
                ?: c.contentLengthLong
            val html = type?.contains("text/html") == true || type?.contains("application/xhtml") == true
            if (html) {
                return Probe(false, false, name, len, type, reason = "html", code = code)
            }
            Probe(true, true, name, len, type,
                c.getHeaderField("ETag"), c.getHeaderField("Last-Modified"), null, code)
        } catch (e: Throwable) {
            Probe(false, false, nameFrom(url, null), reason = "net", code = 0)
        } finally {
            try { c?.disconnect() } catch (_: Throwable) { }
        }
    }

    /**
     * Downloads from wherever the part file got to. [stopped] is asked between chunks: when it says
     * yes the job comes back as paused with its byte count intact, ready for the next run.
     */
    fun download(
        job: DlJob,
        onProgress: (Long, Long) -> Unit,
        stopped: () -> Boolean
    ): DlJob {
        val part = File(job.partPath)
        part.parentFile?.mkdirs()
        var have = if (part.exists()) part.length() else 0L
        var c: HttpURLConnection? = null
        try {
            c = open(job.url)
            c.requestMethod = "GET"
            if (have > 0) {
                c.setRequestProperty("Range", "bytes=$have-")
                (job.etag ?: job.lastMod)?.let { c.setRequestProperty("If-Range", it) }
            }
            val code = c.responseCode
            if (code == 416) {
                // the part is already the whole thing
                return job.copy(done = have, total = have, state = "done")
            }
            if (code !in 200..299) {
                return job.copy(state = "failed", error = "http:$code")
            }
            val type = c.contentType?.lowercase()
            if (type?.contains("text/html") == true) {
                return job.copy(state = "failed", error = "html")
            }
            // the server ignored the range: start over rather than glue two different files together
            if (code == 200 && have > 0) {
                part.delete()
                have = 0
            }
            val total = when {
                code == 206 -> c.getHeaderField("Content-Range")?.substringAfterLast('/')?.toLongOrNull() ?: job.total
                else -> c.contentLengthLong
            }
            val etag = c.getHeaderField("ETag") ?: job.etag
            val lastMod = c.getHeaderField("Last-Modified") ?: job.lastMod
            var raf = RandomAccessFile(part, "rw")
            try {
                raf.seek(have)
                c.inputStream.use { input ->
                    val buf = ByteArray(64 * 1024)
                    var lastReport = 0L
                    while (true) {
                        if (stopped()) {
                            return job.copy(done = have, total = total, etag = etag, lastMod = lastMod, state = "paused")
                        }
                        val n = input.read(buf)
                        if (n <= 0) break
                        raf.write(buf, 0, n)
                        have += n
                        if (have - lastReport >= 512 * 1024) {
                            lastReport = have
                            onProgress(have, total)
                        }
                    }
                }
            } finally {
                try { raf.close() } catch (_: Throwable) { }
            }
            onProgress(have, total)
            if (total > 0 && have < total) {
                // the connection ended early: this is a pause, not a failure
                return job.copy(done = have, total = total, etag = etag, lastMod = lastMod, state = "paused")
            }
            val looksPdf = job.name.lowercase().endsWith(".pdf")
            if (looksPdf && !startsWithPdf(part)) {
                part.delete()
                return job.copy(state = "failed", error = "notpdf", done = 0)
            }
            return job.copy(done = have, total = if (total > 0) total else have,
                etag = etag, lastMod = lastMod, state = "done")
        } catch (e: IOException) {
            // no network, a dropped socket: keep what we have, it continues later
            return job.copy(state = "paused", error = "net")
        } catch (e: Throwable) {
            return job.copy(state = "failed", error = e.javaClass.simpleName)
        } finally {
            try { c?.disconnect() } catch (_: Throwable) { }
        }
    }

    /** the first five bytes of a PDF, checked on the file itself, not on its name */
    fun startsWithPdf(f: File): Boolean {
        return try {
            if (!f.exists() || f.length() < 5) false
            else RandomAccessFile(f, "r").use { r ->
                val b = ByteArray(5)
                r.readFully(b)
                String(b, Charsets.ISO_8859_1) == "%PDF-"
            }
        } catch (e: Throwable) { false }
    }
}
