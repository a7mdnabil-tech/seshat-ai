package com.noshy.seshat.ui

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.util.AtomicFile
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import java.io.File
import java.security.MessageDigest
import java.util.UUID

class DocStore(private val ctx: Context) {

    private fun ensureLib() {
        try {
            if (!ready) {
                com.tom_roush.pdfbox.android.PDFBoxResourceLoader.init(ctx.applicationContext)
                ready = true
            }
        } catch (e: Throwable) {
            Diag.log("pdfbox.init.fail", "msg" to e.message)
        }
    }

    companion object {
        @Volatile var ready = false
        /** bounded heap, temp-file backing for the rest */
        private val MEM: MemoryUsageSetting = MemoryUsageSetting.setupMixed(24L * 1024 * 1024)

        /** 200 KB a page: a 500-page book lands at 100 MB */
        const val DEFAULT_PAGE_CAP_KB = 200

        /** a page with many details or a picture may take this instead of the ceiling */
        const val EXCEPTION_PAGE_KB = 250

        /** two results per original, so the two filters can be compared */
        const val KEEP_PER_DOC = 2
        /** until the user picks their own: the whole results folder stays under this */
        const val DEFAULT_CAP_BYTES = 1024L * 1024 * 1024
        const val MIN_CAP_BYTES = 100L * 1024 * 1024
        const val MAX_CAP_BYTES = 20L * 1024 * 1024 * 1024
    }

    private val prefs = ctx.getSharedPreferences("seshat", Context.MODE_PRIVATE)

    /** copies made by older builds: nothing is stored here any more */
    private val dir: File = File(ctx.filesDir, "docs").apply { mkdirs() }

    /**
     * The only local path the PDF library gets: a scratch copy of the user's file in the cache.
     * It is not a stored copy - it is deleted as soon as the conversation moves on - and it is
     * re-made from the original URI whenever it is needed again.
     */
    private val scratch: File = File(ctx.cacheDir, "src").apply { mkdirs() }

    /** the space the user allowed the app to use, for everything it keeps */
    fun appCapBytes(): Long = prefs.getLong("appCapBytes", DEFAULT_CAP_BYTES)
        .coerceIn(MIN_CAP_BYTES, MAX_CAP_BYTES)

    fun setAppCapBytes(b: Long) {
        prefs.edit().putLong("appCapBytes", b.coerceIn(MIN_CAP_BYTES, MAX_CAP_BYTES)).apply()
    }

    fun onboarded(): Boolean = prefs.getBoolean("onboarded", false)
    fun setOnboarded(v: Boolean) { prefs.edit().putBoolean("onboarded", v).apply() }

    /**
     * Every result the app makes lives here and nowhere else: app-private, never the Downloads
     * folder, and only this directory is ever swept. The originals stay in [dir].
     */
    val results: File = File(ctx.filesDir, "results").apply { mkdirs() }
    private val chatFile: File = File(ctx.filesDir, "chat.json")
    private val chatAtomic: AtomicFile by lazy { AtomicFile(chatFile) }

    fun displayName(uri: Uri, fallback: String = "مستند.pdf"): String {
        try {
            ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
                val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0 && c.moveToFirst()) {
                    val n = c.getString(idx)
                    if (!n.isNullOrBlank()) return n
                }
            }
        } catch (_: Exception) { }
        val last = uri.lastPathSegment ?: return fallback
        val cut = last.substringAfterLast('/')
        return if (cut.isBlank()) fallback else cut
    }

    /**
     * A file the user opened: the app keeps no copy of it. The original stays where it is, with a
     * permanent read permission so it can be read again after a restart; the scratch file in the
     * cache is the only local path, and it goes as soon as the conversation moves on.
     */
    fun importSource(uri: Uri, name: String): DocRef {
        ensureLib()
        try {
            ctx.contentResolver.takePersistableUriPermission(
                uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (e: Throwable) {
            // a file shared from another app has no lasting permission: it can be read now only
            Diag.log("import.perm", "type" to e.javaClass.simpleName)
        }
        val id = UUID.randomUUID().toString().replace("-", "").take(10)
        val target = File(scratch, "$id.pdf")
        val part = File(scratch, "$id.pdf.part")
        try {
            val input = ctx.contentResolver.openInputStream(uri)
                ?: throw IllegalStateException("مش قادر أقرا الملف")
            input.use { inp ->
                java.io.FileOutputStream(part).use { out ->
                    inp.copyTo(out, 64 * 1024)
                    out.flush()
                    out.fd.sync()
                }
            }
            val pages = PDDocument.load(part, MEM).use { it.numberOfPages }
            if (pages <= 0) throw IllegalStateException("الملف مفيهوش صفحات")
            if (!part.renameTo(target)) {
                part.copyTo(target, overwrite = true)
                part.delete()
            }
            return DocRef(id, name, target.absolutePath, pages, target.length(), sha256(target), uri.toString())
        } catch (e: Throwable) {
            try { part.delete() } catch (_: Throwable) { }
            try { target.delete() } catch (_: Throwable) { }
            throw e
        }
    }

    /**
     * A file shared to us by another app: its permission dies with the intent, so the app keeps one
     * copy of its own. This is the only place a copy is made at open time, and the chat says so.
     */
    fun keepCopy(ref: DocRef): DocRef {
        return try {
            val src = File(ref.path)
            if (!src.exists()) return ref
            val dir = File(ctx.filesDir, "downloads").apply { mkdirs() }
            val stem = safeStem(ref.name)
            var target = File(dir, "$stem.pdf")
            var i = 2
            while (target.exists()) { target = File(dir, "$stem-$i.pdf"); i++ }
            src.copyTo(target, overwrite = true)
            ref.copy(path = target.absolutePath, size = target.length())
        } catch (e: Throwable) {
            Diag.log("share.keep.fail", "type" to e.javaClass.simpleName)
            ref
        }
    }

    /** Puts the scratch file back from the original, for a conversation reopened later. */
    fun ensureScratch(ref: DocRef): Boolean {
        val f = File(ref.path)
        if (f.exists()) return true
        val u = ref.uri ?: return false
        return try {
            val uri = Uri.parse(u)
            val part = File(ref.path + ".part")
            val input = ctx.contentResolver.openInputStream(uri) ?: return false
            input.use { inp -> part.outputStream().use { out -> inp.copyTo(out, 64 * 1024) } }
            if (!part.renameTo(f)) { part.copyTo(f, overwrite = true); part.delete() }
            Diag.log("scratch.restore", "ok" to true)
            true
        } catch (e: Throwable) {
            Diag.log("scratch.restore", "type" to e.javaClass.simpleName)
            false
        }
    }

    /** Deletes the scratch copy of a file. Never touches a result and never touches the original. */
    fun dropScratch(ref: DocRef?) {
        if (ref == null) return
        try {
            val f = File(ref.path)
            val parent = f.parentFile?.absolutePath
            if (parent == scratch.absolutePath || parent == dir.absolutePath) f.delete()
        } catch (_: Throwable) { }
    }

    /** Keeps the files still on screen and drops every other scratch copy. */
    fun sweepScratchExcept(keep: Set<String>) {
        try {
            scratch.listFiles()?.forEach { f -> if (f.absolutePath !in keep) f.delete() }
        } catch (_: Throwable) { }
    }

    /** Scratch copies left behind by a crash or a killed app. */
    fun sweepScratch(keep: String?) {
        try {
            scratch.listFiles()?.forEach { f ->
                if (f.absolutePath != keep) f.delete()
            }
        } catch (_: Throwable) { }
    }

    /** The permanent copies older builds made when a file was opened. */
    fun dropLegacyCopies(): Int {
        var n = 0
        try {
            dir.listFiles()?.forEach { if (it.delete()) n++ }
        } catch (_: Throwable) { }
        return n
    }

    fun open(path: String): PDDocument {
        ensureLib()
        return PDDocument.load(File(path), MEM)
    }

    /** Provider names never become paths: keep a sanitised stem inside the app directory only. */
    /**
     * A new file for a result, named after the original it came from ([fingerprint]) so the two
     * newest results of one original can be told apart from everything else.
     */
    fun outputFile(fingerprint: String, baseName: String, suffix: String): File {
        val stem = safeStem(baseName)
        val key = fingerprint.take(8).ifBlank { "doc" }
        var f = File(results, "${key}__$stem-$suffix.pdf")
        var i = 2
        while (f.exists()) { f = File(results, "${key}__$stem-$suffix-$i.pdf"); i++ }
        return f
    }

    /** The most one page image may take, in kilobytes. The user's number, default 300. */
    fun pageCapKb(): Int = prefs.getInt("pageCapKb", DEFAULT_PAGE_CAP_KB)

    fun setPageCapKb(kb: Int) {
        prefs.edit().putInt("pageCapKb", kb.coerceIn(60, 2000)).apply()
    }

    /** Real bytes on disk, measured from the files themselves. */
    fun resultsSize(): Long = resultFiles().sumOf { it.length() }

    fun resultFiles(): List<File> =
        results.listFiles { f -> f.isFile && f.name.endsWith(".pdf") }?.toList() ?: emptyList()

    /** Free space where the app keeps its files. */
    fun freeBytes(): Long = try {
        android.os.StatFs(results.absolutePath).availableBytes
    } catch (e: Throwable) { -1L }

    data class Sweep(val gone: List<File> = emptyList(), val byCap: Int = 0)

    /**
     * The storage rule, in one place: the two newest results of each original are kept, and the
     * oldest results go while the whole folder is over [capBytes] - the space the user allowed.
     * Originals are never touched: they are not in this directory.
     */
    fun sweepResults(keepPerDoc: Int = KEEP_PER_DOC, capBytes: Long = appCapBytes(), delete: Boolean = false): Sweep {
        val all = resultFiles().sortedByDescending { it.lastModified() }
        val gone = ArrayList<File>()
        val seen = HashMap<String, Int>()
        val kept = ArrayList<File>()
        for (f in all) {
            val key = f.name.substringBefore("__", f.name)
            val n = (seen[key] ?: 0) + 1
            seen[key] = n
            if (n > keepPerDoc) {
                if (delete) { if (f.delete()) gone.add(f) } else gone.add(f)
            } else {
                kept.add(f)
            }
        }
        var total = kept.sumOf { it.length() }
        var byCap = 0
        for (f in kept.sortedBy { it.lastModified() }) {
            if (total <= capBytes) break
            val len = f.length()
            if (!delete) { gone.add(f); byCap++; total -= len; continue }
            if (f.delete()) {
                gone.add(f)
                byCap++
                total -= len
            }
        }
        return Sweep(gone, byCap)
    }

    /** The manual button: everything in the results folder goes. Returns what was deleted. */
    fun clearResults(): List<File> {
        val gone = ArrayList<File>()
        for (f in resultFiles()) if (f.delete()) gone.add(f)
        return gone
    }


    private fun safeStem(baseName: String): String {
        val cut = baseName.substringAfterLast('/').substringAfterLast('\\')
            .removeSuffix(".pdf").removeSuffix(".PDF")
        val cleaned = cut
            .filter { !it.isISOControl() }
            .replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001F]"), "-")
            .replace("..", "-")
            .trim()
            .trimEnd('.')
            .take(40)
        return cleaned.ifBlank { "مستند" }
    }

    fun refFor(file: File, pages: Int, name: String): DocRef =
        DocRef(UUID.randomUUID().toString().take(10), name, file.absolutePath, pages, file.length(), sha256(file))

    /**
     * Writes [sourcePath] over [targetPath] through a part file, so a failure can never leave a half
     * file behind. Returns the new size.
     */
    fun overwrite(targetPath: String, sourcePath: String): Long {
        val target = File(targetPath)
        val part = File("$targetPath.part")
        try {
            File(sourcePath).inputStream().use { inp ->
                java.io.FileOutputStream(part).use { out ->
                    inp.copyTo(out, 64 * 1024)
                    out.flush()
                    // the bytes must be on the disk before the name changes: a power cut here must not
                    // leave a file that looks complete and is not
                    out.fd.sync()
                }
            }
            // the part is opened again as a PDF: only a file that really reads goes over the old one
            val pages = PDDocument.load(part, MEM).use { it.numberOfPages }
            if (pages <= 0) throw IllegalStateException("الملف الجديد مفيهوش صفحات")
            if (!part.renameTo(target)) {
                part.copyTo(target, overwrite = true)
                part.delete()
            }
            Diag.log("save.ok", "bytes" to target.length(), "pages" to pages)
        } catch (e: Throwable) {
            try { part.delete() } catch (_: Throwable) { }
            Diag.log("save.fail", "type" to e.javaClass.simpleName)
            throw e
        }
        return target.length()
    }

    fun fingerprint(path: String): String = sha256(File(path))

    fun readBytes(path: String): ByteArray = File(path).readBytes()

    /** AtomicFile: writes chat.json.new, syncs, then renames over chat.json. */
    fun saveChat(json: String) {
        var out: java.io.FileOutputStream? = null
        try {
            out = chatAtomic.startWrite()
            out.write(json.toByteArray(Charsets.UTF_8))
            out.flush()
            out.fd.sync()
            chatAtomic.finishWrite(out)
        } catch (e: Throwable) {
            Diag.log("chat.save.fail", "msg" to e.message)
            if (out != null) try { chatAtomic.failWrite(out) } catch (_: Throwable) { }
        }
    }

    fun loadChat(): String? = try {
        if (chatFile.exists()) chatFile.readText() else null
    } catch (e: Throwable) { null }

    fun fileExists(path: String): Boolean = File(path).exists()

    private fun sha256(f: File): String = try {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            var n: Int
            while (true) {
                n = input.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        md.digest().joinToString("") { String.format("%02x", it) }.take(16)
    } catch (_: Exception) { "" }
}
