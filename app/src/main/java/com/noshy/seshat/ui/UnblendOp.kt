package com.noshy.seshat.ui

import android.graphics.Bitmap
import com.noshy.seshat.core.Unblend
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.rendering.PDFRenderer

/**
 * Inverts a light transparent layer (grey logo or watermark) instead of painting over it: the pixels
 * under the layer are recovered, so text that sits under it comes back.
 *
 * Explicit tool only: nothing runs it automatically.
 */
object UnblendOp {

    data class Report(
        val pages: Int,
        val done: Int,
        val alpha: Float,
        val gray: Float,
        val changedPct: Float,
        val why: String
    )

    fun run(doc: PDDocument, dpi: Float = 200f, maxPages: Int = 30): Report {
        val renderer = PDFRenderer(doc)
        val n = minOf(doc.numberOfPages, maxPages)
        var done = 0
        var changed = 0L
        var total = 0L
        var alpha = 0f
        var gray = 0f
        var why = ""
        for (i in 0 until n) {
            val bmp = try { renderer.renderImageWithDPI(i, dpi) } catch (e: Throwable) {
                Diag.log("unblend.render.fail", "page" to i)
                continue
            }
            val w = bmp.width
            val h = bmp.height
            if (w <= 0 || h <= 0) { bmp.recycle(); continue }
            val px = IntArray(w * h)
            bmp.getPixels(px, 0, w, 0, 0, w, h)
            val grayBuf = ByteArray(w * h)
            for (k in px.indices) {
                val v = px[k]
                grayBuf[k] = ((((v shr 16) and 0xFF) * 299 + ((v shr 8) and 0xFF) * 587 + (v and 0xFF) * 114) / 1000).toByte()
            }
            val mask = Unblend.lightMask(grayBuf, w, h)
            val fit = Unblend.estimate(grayBuf, w, h, mask)
            if (!fit.ok) {
                why = fit.why
                Diag.log("unblend.skip", "page" to i, "why" to fit.why)
                bmp.recycle()
                continue
            }
            val c = Unblend.apply(grayBuf, w, h, mask, fit.alpha, fit.gray)
            if (c == 0) { bmp.recycle(); continue }
            alpha = fit.alpha
            gray = fit.gray
            changed += c
            total += (w.toLong() * h)
            for (y in 0 until h) {
                for (x in 0 until w) {
                    val v = grayBuf[y * w + x].toInt() and 0xFF
                    px[y * w + x] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
                }
            }
            bmp.setPixels(px, 0, w, 0, 0, w, h)
            try {
                ImageClean.replacePage(doc, i, bmp)
                done++
            } catch (e: Throwable) {
                Diag.log("unblend.write.fail", "page" to i, "type" to e.javaClass.simpleName)
            }
            bmp.recycle()
        }
        val pct = if (total > 0) changed * 100f / total else 0f
        return Report(n, done, alpha, gray, pct, why)
    }
}
