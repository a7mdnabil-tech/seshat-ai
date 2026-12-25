package com.noshy.seshat.ui

import android.graphics.Bitmap
import com.noshy.seshat.core.Unblend2
import com.tom_roush.pdfbox.pdmodel.PDDocument
import java.io.File

/**
 * The cleaning pass: a light mark printed over the page is inverted out of the picture, channel by
 * channel, instead of being painted over. Detection runs on a small copy of the page; the numbers
 * and the work itself run on the page at its own scan resolution.
 */
object UnblendOp2 {

    data class Numbers(
        val pages: Int,
        val skipped: Int,
        val maskPct: Float,
        val changedPct: Float,
        val inkBefore: Float,
        val inkAfter: Float
    )

    data class Preview(val beforePath: String, val afterPath: String, val numbers: Numbers)

    /** how much of a small page has to carry the mark before the page is worth working on */
    private const val MIN_MASK_PCT = 0.02f

    fun hasMark(px: IntArray, w: Int, h: Int): Boolean {
        val bg = Unblend2.background(px, w, h)
        val cand = Unblend2.candidates(px, bg, w, h)
        var n = 0
        for (b in cand) if (b) n++
        return 100f * n / px.size >= MIN_MASK_PCT
    }

    fun preview(doc: PDDocument, dir: File): Preview? {
        val idx = (0 until doc.numberOfPages).firstOrNull { Pages.isScan(doc, it) } ?: return null
        val bmp = Pages.render(doc, idx) ?: return null
        val w = bmp.width
        val h = bmp.height
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        bmp.recycle()
        val bg = Unblend2.background(px, w, h)
        val mask = Unblend2.letters(Unblend2.candidates(px, bg, w, h), px, w, h)
        val after = Unblend2.apply(px, bg, mask)
        val st = Unblend2.stats(px, after, mask)
        dir.mkdirs()
        val stamp = System.currentTimeMillis()
        val b = File(dir, "unblend-$stamp-before.png")
        val a = File(dir, "unblend-$stamp-after.png")
        if (!Pages.writePng(px, w, h, b) || !Pages.writePng(after, w, h, a)) return null
        return Preview(b.path, a.path,
            Numbers(1, 0, st.maskPct, st.changedPct, st.inkBefore, st.inkAfter))
    }

    /**
     * Every scan page that carries a mark; pages without one are never rendered again.
     * One page lives in memory at a time, and a page the phone cannot hold is skipped, not fatal:
     * the run carries on with the next one and says how many it left.
     */
    fun run(doc: PDDocument): Numbers {
        var pages = 0
        var skipped = 0
        var tooBig = 0
        var maskPct = 0f
        var changedPct = 0f
        var inkB = 0f
        var inkA = 0f
        var measured = 0
        val n = doc.numberOfPages
        for (i in 0 until n) {
            if (!Pages.isScan(doc, i)) continue
            // the page's own pixels are dropped the moment the next page starts: nothing piles up
            val st = try {
                onePage(doc, i)
            } catch (e: OutOfMemoryError) {
                tooBig++
                Diag.log("unblend.oom", "page" to i, "pages" to n)
                // the phone just refused a page: let the collector take it back before the next one
                System.gc()
                null
            } catch (e: Throwable) {
                Diag.log("unblend.page.fail", "page" to i, "type" to e.javaClass.simpleName)
                null
            }
            if (st == null) { skipped++; continue }
            if (st.changed == 0) { skipped++; continue }
            pages++
            maskPct += st.maskPct
            changedPct += st.changedPct
            if (st.inkBefore >= 0f) { inkB += st.inkBefore; inkA += st.inkAfter; measured++ }
        }
        if (tooBig > 0) Diag.log("unblend.toobig", "pages" to tooBig)
        val m = pages.coerceAtLeast(1)
        val im = measured.coerceAtLeast(1)
        return Numbers(pages, skipped, maskPct / m, changedPct / m,
            if (measured > 0) inkB / im else -1f, if (measured > 0) inkA / im else -1f)
    }

    /**
     * One page, start to finish: a small copy to decide, then the page at its own resolution, and
     * every bitmap and pixel array of this page is released before it returns.
     */
    private fun onePage(doc: PDDocument, i: Int): Unblend2.Stats? {
        var quick: Bitmap? = null
        try {
            quick = Pages.quickPage(doc, i)
            if (quick != null) {
                val qw = quick.width
                val qh = quick.height
                val qp = IntArray(qw * qh)
                quick.getPixels(qp, 0, qw, 0, 0, qw, qh)
                quick.recycle()
                quick = null
                if (!hasMark(qp, qw, qh)) return null
            }
        } finally {
            try { quick?.recycle() } catch (_: Throwable) { }
        }

        val bmp = Pages.render(doc, i) ?: return null
        val w = bmp.width
        val h = bmp.height
        if (w <= 0 || h <= 0) { bmp.recycle(); return null }
        val px = IntArray(w * h)
        try {
            bmp.getPixels(px, 0, w, 0, 0, w, h)
        } finally {
            bmp.recycle()
        }
        val bg = Unblend2.background(px, w, h)
        val mask = Unblend2.letters(Unblend2.candidates(px, bg, w, h), px, w, h)
        val after = Unblend2.apply(px, bg, mask)
        val st = Unblend2.stats(px, after, mask)
        if (st.changed == 0) return st
        val out = Bitmap.createBitmap(after, w, h, Bitmap.Config.ARGB_8888)
        try {
            Pages.replacePage(doc, i, out)
        } catch (e: Throwable) {
            Diag.log("unblend.page.fail", "page" to i, "type" to e.javaClass.simpleName)
            return null
        } finally {
            out.recycle()
        }
        return st
    }
}
