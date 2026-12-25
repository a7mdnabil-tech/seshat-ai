package com.noshy.seshat.ui

import com.noshy.seshat.core.PixelScan
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.rendering.PDFRenderer

/**
 * Renders pages to grey so PixelScan can look at the pixels. A scan has no structure to inspect,
 * so this is the only way to see a header, a footer or a watermark.
 */
object AndroidPixel {

    fun pages(doc: PDDocument, maxPages: Int = 12, targetW: Int = 900): List<PixelScan.Page> {
        val renderer = PDFRenderer(doc)
        val out = ArrayList<PixelScan.Page>()
        val n = minOf(doc.numberOfPages, maxPages)
        for (i in 0 until n) {
            val box = try { doc.getPage(i).mediaBox } catch (e: Throwable) { continue }
            val scale = (targetW / box.width).coerceIn(0.5f, 4f)
            val bmp = try { renderer.renderImage(i, scale) } catch (e: Throwable) {
                Diag.log("pixel.render.fail", "page" to i)
                continue
            }
            val w = bmp.width
            val h = bmp.height
            if (w <= 0 || h <= 0) { bmp.recycle(); continue }
            val px = IntArray(w * h)
            bmp.getPixels(px, 0, w, 0, 0, w, h)
            bmp.recycle()
            val gray = ByteArray(w * h)
            for (k in px.indices) {
                val v = px[k]
                val lum = (((v shr 16) and 0xFF) * 299 + ((v shr 8) and 0xFF) * 587 + (v and 0xFF) * 114) / 1000
                gray[k] = lum.toByte()
            }
            out.add(PixelScan.Page(w, h, gray, box.width, box.height))
        }
        return out
    }
}
