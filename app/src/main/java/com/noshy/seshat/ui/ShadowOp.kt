package com.noshy.seshat.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.noshy.seshat.core.ShadowClean
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.rendering.PDFRenderer
import java.io.File
import java.io.FileOutputStream

/**
 * «شيل الظل»: a light word printed on the page is removed where it is, not by evening out the page.
 * The word's own pixels become a mask, and inside that mask only the pixels at or above the threshold
 * turn white. Everything outside the mask is left pixel for pixel as it was.
 *
 * The picture stays in colour: brightness is only the measuring channel, the page itself is never
 * converted to grey. A page that really is greyscale comes out greyscale because nothing changes its
 * colour, not because it was forced.
 *
 * Explicit tool only: nothing here runs on its own, and the file is never written in place.
 */
object ShadowOp {

    const val TH_MIN = 170
    const val TH_MAX = 245
    const val TH_DEFAULT = 235
    /** the mask edge is softened over this many pixels so no cut line shows */
    private const val FEATHER = 3

    data class Numbers(
        val maskPct: Float,
        val wordPixels: Int,
        val removedPixels: Int,
        val removalPct: Float,
        val changed: Int,
        val changedPct: Float,
        val visiblePct: Float,
        val outsideChanged: Int,
        val inkBefore: Float,
        val inkAfter: Float,
        /** ink inside the mask darker than the word's own range: real text, never touched */
        val darkLeft: Int
    )

    data class Preview(
        val beforePath: String,
        val afterPath: String,
        val maskPath: String,
        val width: Int,
        /** the threshold actually used, and whether it came from the word itself */
        val usedThreshold: Int,
        val suggested: Int,
        val numbers: Numbers
    )

    data class Report(val pages: Int, val done: Int, val numbers: Numbers)

    private fun writeJpeg(px: IntArray, w: Int, h: Int, f: File): Boolean = try {
        val bmp = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
        FileOutputStream(f).use { out -> bmp.compress(Bitmap.CompressFormat.JPEG, 88, out) }
        bmp.recycle()
        true
    } catch (e: Throwable) {
        Diag.log("shadow.preview.write", "type" to e.javaClass.simpleName)
        false
    }

    /** Page 1 as three colour pictures: before, after, and the mask that will be touched. */
    fun preview(doc: PDDocument, threshold: Int, dir: File): Preview? {
        val src = Pages.render(doc, 0) ?: return null
        val w = src.width
        val h = src.height
        if (w <= 0 || h <= 0) { src.recycle(); return null }
        val px = IntArray(w * h)
        src.getPixels(px, 0, w, 0, 0, w, h)
        src.recycle()
        val mask = ShadowClean.findMask(px, w, h)
        val suggested = ShadowClean.suggestThreshold(px, mask)
        val used = if (threshold > 0) threshold else if (suggested > 0) suggested else TH_DEFAULT
        val after = ShadowClean.apply(px, w, h, mask, used, FEATHER)
        val st = ShadowClean.stats(px, after, mask, 120, used)
        val overlay = IntArray(w * h)
        for (i in px.indices) {
            val c = px[i]
            if (!mask.bits[i]) { overlay[i] = c; continue }
            val r = ((((c shr 16) and 0xFF) + 255) / 2).coerceAtMost(255)
            val g = ((((c shr 8) and 0xFF) + 40) / 2).coerceAtMost(255)
            val b = (((c and 0xFF) + 40) / 2).coerceAtMost(255)
            overlay[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        dir.mkdirs()
        val stamp = System.currentTimeMillis()
        val b = File(dir, "shadow-$stamp-before.png")
        val a = File(dir, "shadow-$stamp-after.png")
        val m = File(dir, "shadow-$stamp-mask.png")
        if (!Pages.writePng(px, w, h, b) || !Pages.writePng(after, w, h, a) || !Pages.writePng(overlay, w, h, m)) return null
        prune(dir, 18)
        val n = Numbers(
            st.maskPct, st.wordPixels, st.removedPixels, st.removalPct,
            st.changed, st.changedPct, st.visibleChangedPct,
            st.outsideChanged, st.inkBefore, st.inkAfter, st.darkPixels
        )
        return Preview(b.path, a.path, m.path, w, used, suggested, n)
    }

    /** One page at its own resolution. Returns the numbers, or null when there is nothing to do. */
    fun cleanPage(doc: PDDocument, index: Int, threshold: Int): Numbers? {
        if (!Pages.isScan(doc, index)) return null
        val bmp = Pages.render(doc, index) ?: return null
        val w = bmp.width
        val h = bmp.height
        if (w <= 0 || h <= 0) { bmp.recycle(); return null }
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        bmp.recycle()
        val mask = ShadowClean.findMask(px, w, h)
        if (mask.isEmpty()) return null
        val suggested = ShadowClean.suggestThreshold(px, mask)
        val used = if (threshold > 0) threshold else if (suggested > 0) suggested else TH_DEFAULT
        val after = ShadowClean.apply(px, w, h, mask, used, FEATHER)
        val st = ShadowClean.stats(px, after, mask, 120, used)
        if (st.changed == 0) return null
        val out = android.graphics.Bitmap.createBitmap(after, w, h, android.graphics.Bitmap.Config.ARGB_8888)
        try {
            Pages.replacePage(doc, index, out)
        } catch (e: Throwable) {
            Diag.log("shadow.write.fail", "page" to index, "type" to e.javaClass.simpleName)
            return null
        } finally {
            out.recycle()
        }
        return Numbers(st.maskPct, st.wordPixels, st.removedPixels, st.removalPct,
            st.changed, st.changedPct, st.visibleChangedPct, st.outsideChanged,
            st.inkBefore, st.inkAfter, st.darkPixels)
    }

    /**
     * Runs the tool on every scan page, in colour, at the page's own resolution, and stores the
     * result losslessly. A page that is not a scan (it has a real text layer) is left alone.
     */
    fun run(doc: PDDocument, threshold: Int, maxPages: Int = 400): Report {
        val n = minOf(doc.numberOfPages, maxPages)
        var done = 0
        var area = 0.0
        var maskArea = 0.0
        var changed = 0L
        var visible = 0L
        var outside = 0L
        var inkBefore = 0.0
        var inkAfter = 0.0
        var word = 0L
        var removed = 0L
        var dark = 0L
        var measured = 0
        for (i in 0 until n) {
            if (!Pages.isScan(doc, i)) continue
            val bmp = Pages.render(doc, i) ?: continue
            val w = bmp.width
            val h = bmp.height
            if (w <= 0 || h <= 0) { bmp.recycle(); continue }
            val px = IntArray(w * h)
            bmp.getPixels(px, 0, w, 0, 0, w, h)
            val mask = ShadowClean.findMask(px, w, h)
            val suggested = ShadowClean.suggestThreshold(px, mask)
            val used = if (threshold > 0) threshold else if (suggested > 0) suggested else TH_DEFAULT
            val after = ShadowClean.apply(px, w, h, mask, used, FEATHER)
            val st = ShadowClean.stats(px, after, mask, 120, used)
            area += px.size
            maskArea += mask.area
            changed += st.changed
            word += st.wordPixels
            removed += st.removedPixels
            visible += st.visibleChanged
            outside += st.outsideChanged
            dark += st.darkPixels
            if (st.inkBefore >= 0f) { inkBefore += st.inkBefore; inkAfter += st.inkAfter }
            measured++
            try {
                val out = android.graphics.Bitmap.createBitmap(after, w, h, android.graphics.Bitmap.Config.ARGB_8888)
                Pages.replacePage(doc, i, out)
                out.recycle()
                done++
            } catch (e: Throwable) {
                Diag.log("shadow.write.fail", "page" to i, "type" to e.javaClass.simpleName)
            }
            bmp.recycle()
        }
        val m = measured.coerceAtLeast(1)
        val a = area.coerceAtLeast(1.0)
        val numbers = Numbers(
            (100.0 * maskArea / a).toFloat(),
            word.toInt(),
            removed.toInt(),
            if (word > 0) (100.0 * removed / word).toFloat() else 0f,
            changed.toInt(),
            (100.0 * changed / a).toFloat(),
            (100.0 * visible / a).toFloat(),
            outside.toInt(),
            (inkBefore / m).toFloat(),
            (inkAfter / m).toFloat(),
            dark.toInt()
        )
        return Report(n, done, numbers)
    }

    /** Decodes a preview at a size a chat bubble can hold, so a big page never eats the heap. */
    fun decode(path: String, targetWidth: Int = 1000): Bitmap? = try {
        val f = File(path)
        if (!f.exists()) null else {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= targetWidth) sample *= 2
            BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
        }
    } catch (e: Throwable) {
        Diag.log("shadow.decode", "type" to e.javaClass.simpleName)
        null
    }

    private fun prune(dir: File, keep: Int) {
        val all = dir.listFiles()?.filter { it.name.startsWith("shadow-") }?.sortedBy { it.lastModified() } ?: return
        if (all.size <= keep) return
        all.take(all.size - keep).forEach { it.delete() }
    }
}
