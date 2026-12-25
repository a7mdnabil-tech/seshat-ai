package com.noshy.seshat.ui

import android.graphics.Bitmap
import com.noshy.seshat.core.Sat
import com.tom_roush.pdfbox.pdmodel.PDDocument

/**
 * «تشبع اللون» as a finishing choice: the hue and the brightness of every pixel stay, only the
 * distance from grey grows. Nothing is repainted, and a grey page stays grey.
 */
object SatOp {

    data class Numbers(val pages: Int, val changedPct: Float, val factor: Float)

    fun run(doc: PDDocument, factor: Float): Numbers {
        var pages = 0
        var changed = 0.0
        for (i in 0 until doc.numberOfPages) {
            if (!Pages.isScan(doc, i)) continue
            val bmp = Pages.render(doc, i) ?: continue
            val w = bmp.width
            val h = bmp.height
            val px = IntArray(w * h)
            bmp.getPixels(px, 0, w, 0, 0, w, h)
            bmp.recycle()
            val after = Sat.apply(px, factor)
            val ch = Sat.changedPct(px, after)
            if (ch <= 0f) continue
            val out = try {
                Bitmap.createBitmap(after, w, h, Bitmap.Config.ARGB_8888)
            } catch (e: Throwable) {
                Diag.log("sat.bitmap.fail", "page" to i)
                continue
            }
            try {
                Pages.replacePage(doc, i, out)
                pages++
                changed += ch
            } catch (e: Throwable) {
                Diag.log("sat.page.fail", "page" to i, "type" to e.javaClass.simpleName)
            } finally {
                out.recycle()
            }
        }
        return Numbers(pages, if (pages > 0) (changed / pages).toFloat() else 0f, factor)
    }
}
