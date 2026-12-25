package com.noshy.seshat.ui

import android.app.Application
import android.graphics.Bitmap
import com.tom_roush.pdfbox.pdmodel.PDDocument
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom

/**
 * A local server for other agents on the phone.
 *
 * It listens on 127.0.0.1 only, it is closed until the user opens it, and it stops the moment the
 * screen goes away. Every request must carry the token of this run; the port alone means nothing,
 * because any app on the phone can reach a local port.
 *
 * Read only: the one file it can see is the file the user opened in the app, and nothing here writes.
 */
object LocalMcp {

    private var server: ServerSocket? = null
    private var worker: Thread? = null
    private var app: Application? = null
    private var doc: () -> DocRef? = { null }

    var port: Int = 0
        private set
    var token: String = ""
        private set
    var running: Boolean = false
        private set

    fun init(application: Application?, provider: () -> DocRef?) {
        app = application
        doc = provider
    }

    /** Opens the server on the first free port near [preferred]; returns the port or null. */
    fun start(preferred: Int = 8765): Int? {
        if (running) return port
        val random = SecureRandom()
        val bytes = ByteArray(18)
        random.nextBytes(bytes)
        token = bytes.joinToString("") { String.format("%02x", it) }
        var bound: ServerSocket? = null
        for (p in preferred until preferred + 20) {
            bound = try {
                ServerSocket(p, 8, InetAddress.getByName("127.0.0.1"))
            } catch (e: Throwable) {
                null
            }
            if (bound != null) { port = p; break }
        }
        val s = bound ?: run {
            Diag.log("mcp.bind.fail")
            return null
        }
        server = s
        running = true
        Diag.log("mcp.start", "port" to port)
        worker = Thread({
            while (running) {
                val socket = try { s.accept() } catch (e: Throwable) { null } ?: break
                try { handle(socket) } catch (e: Throwable) {
                    Diag.log("mcp.request.fail", "type" to e.javaClass.simpleName)
                } finally {
                    try { socket.close() } catch (_: Throwable) { }
                }
            }
        }, "seshat-mcp").also { it.isDaemon = true; it.start() }
        return port
    }

    fun stop() {
        if (!running) return
        running = false
        try { server?.close() } catch (_: Throwable) { }
        server = null
        worker = null
        Diag.log("mcp.stop")
    }

    private fun handle(socket: Socket) {
        val input = BufferedInputStream(socket.getInputStream())
        val head = StringBuilder()
        var last4 = 0
        // read until the blank line that ends the request head
        while (true) {
            val b = input.read()
            if (b < 0) break
            head.append(b.toChar())
            last4 = (last4 shl 8) or b
            if (last4 == 0x0D0A0D0A || last4 == 0x0A0A) break
            if (head.length > 8192) break
        }
        val lines = head.toString().split("\r\n", "\n")
        val request = lines.firstOrNull()?.split(" ") ?: emptyList()
        val method = request.getOrNull(0) ?: ""
        val target = request.getOrNull(1) ?: "/"
        val auth = lines.drop(1).firstOrNull { it.startsWith("Authorization:", true) }
            ?.substringAfter(":", "")?.trim()
        val given = auth?.removePrefix("Bearer ")?.removePrefix("bearer ")?.trim()

        if (token.isEmpty() || given != token) {
            write(socket.getOutputStream(), 401, "application/json",
                """{"error":"unauthorized","hint":"Authorization: Bearer <token>"}""".toByteArray())
            return
        }
        if (method != "GET") {
            write(socket.getOutputStream(), 405, "application/json",
                """{"error":"only GET is allowed"}""".toByteArray())
            return
        }
        val path = target.substringBefore('?')
        val query = target.substringAfter('?', "")
        when (path) {
            "/status" -> {
                val d = doc()
                val body = if (d == null) {
                    """{"app":"seshat","file":null}"""
                } else {
                    """{"app":"seshat","file":{"name":${quote(d.name)},"pages":${d.pages},"bytes":${d.size}}}"""
                }
                write(socket.getOutputStream(), 200, "application/json", body.toByteArray())
            }
            "/pages" -> {
                val d = doc()
                val body = if (d == null) {
                    """{"error":"no file is open in the app"}"""
                } else {
                    val list = StringBuilder()
                    try {
                        PDDocument.load(File(d.path)).use { pd ->
                            for (i in 0 until pd.numberOfPages) {
                                if (i > 0) list.append(',')
                                list.append("""{"index":$i,"scan":${Pages.isScan(pd, i)}}""")
                            }
                        }
                        """{"pages":[$list]}"""
                    } catch (e: Throwable) {
                        """{"error":"cannot read the file"}"""
                    }
                }
                write(socket.getOutputStream(), 200, "application/json", body.toByteArray())
            }
            "/preview" -> {
                val d = doc()
                val index = query.split('&').firstOrNull { it.startsWith("page=") }
                    ?.substringAfter("page=")?.toIntOrNull() ?: 0
                val png = if (d == null) null else renderPng(d.path, index)
                if (png == null) {
                    write(socket.getOutputStream(), 404, "application/json",
                        """{"error":"no page"}""".toByteArray())
                } else {
                    write(socket.getOutputStream(), 200, "image/png", png)
                }
            }
            else -> write(socket.getOutputStream(), 404, "application/json",
                """{"error":"unknown path","paths":["/status","/pages","/preview?page=0"]}""".toByteArray())
        }
    }

    private fun renderPng(path: String, index: Int): ByteArray? = try {
        PDDocument.load(File(path)).use { pd ->
            if (index < 0 || index >= pd.numberOfPages) return null
            val bmp: Bitmap = Pages.render(pd, index, Pages.previewScale(pd, index, 900)) ?: return null
            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            bmp.recycle()
            out.toByteArray()
        }
    } catch (e: Throwable) {
        Diag.log("mcp.preview.fail", "type" to e.javaClass.simpleName)
        null
    }

    private fun write(out: OutputStream, code: Int, type: String, body: ByteArray) {
        val head = buildString {
            append("HTTP/1.1 $code ${if (code == 200) "OK" else "Error"}\r\n")
            append("Content-Type: $type\r\n")
            append("Content-Length: ${body.size}\r\n")
            append("Connection: close\r\n\r\n")
        }
        out.write(head.toByteArray())
        out.write(body)
        out.flush()
    }

    private fun quote(s: String): String =
        '"' + s.replace("\\", "\\\\").replace("\"", "\\\"") + '"'
}
