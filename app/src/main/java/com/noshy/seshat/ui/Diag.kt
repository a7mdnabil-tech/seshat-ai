package com.noshy.seshat.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.content.FileProvider
import com.noshy.seshat.BuildConfig
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Development-only diagnostic log. Never carries extracted text, file names or images:
 * step names, counts, sizes, durations, memory and error messages only.
 * Compiled out of a distribution build (BuildConfig.DEBUG_LOG = false).
 *
 * Crash text is separate and always written: it is how a crash on a phone with no adb reaches us.
 */
object Diag {

    private const val MAX_BYTES = 5 * 1024 * 1024

    /** the last few user actions, kept in memory so a crash report can say what led to it */
    private const val CRUMBS = 40
    private val crumbs = ArrayDeque<String>(CRUMBS)
    private var file: File? = null
    private val fmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    /** Anything that looks like an API key is masked before it can reach a file we hand out. */
    private val KEY_PATTERNS = listOf(
        Regex("AIza[0-9A-Za-z_\\-]{10,}"),
        Regex("AQ\\.[0-9A-Za-z_.\\-]{10,}"),
        Regex("(?i)(api[_-]?key|key|token|authorization)(\\s*[=:]\\s*)([^&\\s]{8,})")
    )

    fun redact(text: String): String {
        var out = text
        out = KEY_PATTERNS[0].replace(out, "***")
        out = KEY_PATTERNS[1].replace(out, "***")
        out = KEY_PATTERNS[2].replace(out) { m -> m.groupValues[1] + m.groupValues[2] + "***" }
        return out
    }

    fun init(ctx: Context) {
        if (file == null) file = File(ctx.filesDir, "diag.log")
        log("app.start", "model" to Build.MODEL, "sdk" to Build.VERSION.SDK_INT,
            "version" to BuildConfig.VERSION_NAME)
    }

    /**
     * One line per user action (a tap, a screen change, a message, a tool). Step names and counts
     * only: never message text, file names or images. The tail goes into every crash report, so a
     * crash says what happened just before it without adb.
     */
    @Synchronized
    fun crumb(event: String, vararg kv: Pair<String, Any?>) {
        val line = buildString {
            append(fmt.format(Date())).append(' ').append(event)
            for ((k, v) in kv) append(' ').append(k).append('=').append(v?.toString() ?: "-")
        }
        crumbs.addLast(redact(line))
        while (crumbs.size > CRUMBS) crumbs.removeFirst()
        log("crumb", "e" to event)
    }

    @Synchronized
    fun crumbTail(n: Int = 30): String =
        crumbs.toList().takeLast(n).joinToString("\n")

    @Synchronized
    fun log(event: String, vararg kv: Pair<String, Any?>) {
        // السجل بقى جزء من التقرير اللي المستخدم بيبعته: بيتكتب دايمًا، ومحتواه مفيش فيه نص مستخدم

        val f = file ?: return
        val rt = Runtime.getRuntime()
        val usedMb = (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024)
        val maxMb = rt.maxMemory() / (1024 * 1024)
        val line = buildString {
            append(fmt.format(Date())).append(" | ").append(event)
            for ((k, v) in kv) append(" | ").append(k).append("=").append(v?.toString() ?: "-")
            append(" | mem=").append(usedMb).append("/").append(maxMb).append("MB")
        }
        try {
            val old = if (f.exists()) f.readText() else ""
            var body = old + redact(line) + "\n"
            if (body.length > MAX_BYTES) body = body.substring(body.length - MAX_BYTES / 2)
            writeAtomic(f, body)
        } catch (_: Throwable) { }
    }

    /**
     * Full stack trace, written before the process dies. One file per crash, newest first, and the
     * last five are kept: a second crash while the app is dying must never hide the first one.
     */
    fun writeCrash(ctx: Context, t: Throwable) {
        try {
            val body = buildString {
                append("time=").append(SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())).append('\n')
                append("version=").append(BuildConfig.VERSION_NAME)
                append(" sdk=").append(Build.VERSION.SDK_INT).append(" model=").append(Build.MODEL).append('\n')
                append("thread=").append(Thread.currentThread().name).append('\n')
                append("----- breadcrumbs (last 30) -----\n")
                append(crumbTail(30)).append('\n')
                append("----- stack -----\n")
                append(redact(t.stackTraceToString()))
            }
            writeAtomic(File(ctx.filesDir, "crash-" + System.currentTimeMillis() + ".txt"), body)
            val all = crashFiles(ctx)
            all.drop(5).forEach { try { it.delete() } catch (_: Throwable) { } }
        } catch (_: Throwable) { }
        log("crash", "type" to t.javaClass.name, "msg" to t.message)
    }

    fun crashFiles(ctx: Context): List<File> =
        (ctx.filesDir.listFiles { f -> f.name.startsWith("crash-") && f.name.endsWith(".txt") } ?: emptyArray())
            .sortedByDescending { it.name }

    fun crashCount(ctx: Context): Int = crashFiles(ctx).size

    /** Newest crash text, or all of them when more than one is stored. */
    fun peekCrash(ctx: Context): String? {
        val all = crashFiles(ctx)
        if (all.isEmpty()) return null
        return try {
            all.mapIndexed { i, f ->
                if (all.size == 1) f.readText()
                else "----- crash " + (i + 1) + " of " + all.size + " -----\n" + f.readText()
            }.joinToString("\n\n")
        } catch (_: Throwable) { null }
    }

    fun clearCrash(ctx: Context) {
        crashFiles(ctx).forEach { try { it.delete() } catch (_: Throwable) { } }
    }

    /** Write to a temp file, flush to disk, then swap. The old file is never deleted first. */
    private fun writeAtomic(target: File, body: String) {
        val tmp = File(target.parentFile, target.name + ".tmp")
        FileOutputStream(tmp).use { out ->
            out.write(body.toByteArray(Charsets.UTF_8))
            out.flush()
            out.fd.sync()
        }
        if (!tmp.renameTo(target)) {
            target.writeText(body)
            tmp.delete()
        }
    }

    fun size(): Long = try { file?.takeIf { it.exists() }?.length() ?: 0L } catch (e: Exception) { 0L }

    fun clear(ctx: Context) {
        try { file?.let { if (it.exists()) it.writeText("") } } catch (_: Throwable) { }
    }

    fun text(): String = try {
        file?.takeIf { it.exists() }?.readText() ?: ""
    } catch (e: Exception) { "" }

    fun shareIntent(ctx: Context, body: String? = null): Intent? {
        val f = file?.takeIf { it.exists() }
        return try {
            val i = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "سشات — تقرير")
                putExtra(Intent.EXTRA_TEXT, body ?: text())
            }
            if (f != null && body == null) {
                val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
                i.putExtra(Intent.EXTRA_STREAM, uri)
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            i
        } catch (e: Exception) {
            null
        }
    }

    fun copy(ctx: Context, body: String? = null): Boolean = try {
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("سشات", body ?: text()))
        true
    } catch (e: Exception) { false }
}
