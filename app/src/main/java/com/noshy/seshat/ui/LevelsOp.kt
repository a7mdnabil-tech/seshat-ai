package com.noshy.seshat.ui

import android.graphics.Bitmap
import com.noshy.seshat.core.Levels
import com.tom_roush.pdfbox.pdmodel.PDDocument
import java.io.File

/**
 * The clean itself: a levels curve per colour channel, measured on each page. Paper goes pure white,
 * ink goes darker, and a light word printed on the page goes white with the paper. Colour is kept
 * because every channel has its own curve and nothing is ever turned into grey.
 */
object LevelsOp {

    data class Numbers(
        val strength: Int,
        val pages: Int,
        val skipped: Int,
        val changedPct: Float,
        val paperBefore: Int,
        val paperAfter: Int
    )

    data class Preview(val beforePath: String, val afterPath: String, val numbers: Numbers)

    /** A page is worth cleaning when its paper is not already white, or it carries a light mass. */
    fun needs(px: IntArray): Boolean {
        val p = Levels.measure(px)
        val paper = minOf(p.paper[0], minOf(p.paper[1], p.paper[2]))
        if (paper < 247) return true
        var light = 0
        for (c in px) {
            val l = Levels.luma(c)
            if (l in 150..240) light++
        }
        return light > px.size / 500
    }

    fun preview(doc: PDDocument, strength: Int, dir: File, page: Int = -1): Preview? {
        val idx = if (page >= 0) page else (0 until doc.numberOfPages).firstOrNull { Pages.isScan(doc, it) } ?: return null
        val bmp = Pages.render(doc, idx) ?: return null
        val w = bmp.width
        val h = bmp.height
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        bmp.recycle()
        val pts = Levels.measure(px)
        val t = Levels.tables(pts, strength)
        val after = Levels.apply(px, t[0], t[1], t[2])
        dir.mkdirs()
        val stamp = System.currentTimeMillis()
        val b = File(dir, "levels-$stamp-before.png")
        val a = File(dir, "levels-$stamp-after.png")
        if (!Pages.writePng(px, w, h, b) || !Pages.writePng(after, w, h, a)) return null
        val n = Numbers(strength, 1, 0, Levels.changedPct(px, after),
            minOf(pts.paper[0], minOf(pts.paper[1], pts.paper[2])), 255)
        return Preview(b.path, a.path, n)
    }

    /** Every scan page that needs it. Pages whose paper is already white are left alone. */
    fun run(doc: PDDocument, strength: Int): Numbers {
        var pages = 0
        var skipped = 0
        var changed = 0.0
        var paperBefore = 255
        for (i in 0 until doc.numberOfPages) {
            if (!Pages.isScan(doc, i)) continue
            val quick = Pages.quickPage(doc, i)
            if (quick != null) {
                val qw = quick.width
                val qh = quick.height
                val qp = IntArray(qw * qh)
                quick.getPixels(qp, 0, qw, 0, 0, qw, qh)
                quick.recycle()
                if (!needs(qp)) { skipped++; continue }
            }
            val bmp = Pages.render(doc, i) ?: continue
            val w = bmp.width
            val h = bmp.height
            val px = IntArray(w * h)
            bmp.getPixels(px, 0, w, 0, 0, w, h)
            bmp.recycle()
            val pts = Levels.measure(px)
            paperBefore = minOf(paperBefore, minOf(pts.paper[0], minOf(pts.paper[1], pts.paper[2])))
            val t = Levels.tables(pts, strength)
            val after = Levels.apply(px, t[0], t[1], t[2])
            val out = try {
                Bitmap.createBitmap(after, w, h, Bitmap.Config.ARGB_8888)
            } catch (e: Throwable) {
                Diag.log("levels.bitmap.fail", "page" to i)
                continue
            }
            try {
                Pages.replacePage(doc, i, out)
                pages++
                changed += Levels.changedPct(px, after)
            } catch (e: Throwable) {
                Diag.log("levels.page.fail", "page" to i, "type" to e.javaClass.simpleName)
            } finally {
                out.recycle()
            }
        }
        return Numbers(strength, pages, skipped,
            if (pages > 0) (changed / pages).toFloat() else 0f, paperBefore, 255)
    }
}
