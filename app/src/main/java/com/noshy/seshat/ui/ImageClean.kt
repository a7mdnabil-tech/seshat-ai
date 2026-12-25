package com.noshy.seshat.ui

import android.graphics.Bitmap
import android.graphics.Color
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.rendering.PDFRenderer
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/**
 * Second-pass cleanup that works on the pixels of the scan itself: repeated regions are found by
 * comparing all pages at low resolution, then erased from the page bitmap and written back.
 * Header/footer/logo regions are painted with the local paper colour; a watermark that overlaps
 * text only loses its light pixels, so dark strokes survive.
 *
 * The page is rebuilt around the cleaned bitmap: old operators and old resources are replaced, so
 * nothing is drawn twice. Page rotation is folded into the new page box.
 */
object ImageClean {

    data class Region(val x0: Float, val y0: Float, val x1: Float, val y1: Float, val kind: String)

    private const val GW = 96
    private const val GH = 136
    private const val REPEAT = 0.65f

    /** Repeated regions across the whole file, in normalised page coordinates. */
    fun detect(doc: PDDocument, maxPages: Int = 120): List<Region> {
        val renderer = PDFRenderer(doc)
        val pages = minOf(doc.numberOfPages, maxPages)
        if (pages < 3) return emptyList()
        val counts = IntArray(GW * GH)
        val used = IntArray(pages)
        for (i in 0 until pages) {
            val bmp = try { renderer.renderImage(i, 0.22f) } catch (e: Exception) { continue }
            used[i] = 1
            val small = Bitmap.createScaledBitmap(bmp, GW, GH, true)
            val px = IntArray(GW * GH)
            small.getPixels(px, 0, GW, 0, 0, GW, GH)
            for (c in 0 until GW * GH) {
                val v = px[c]
                val lum = (0.299f * Color.red(v) + 0.587f * Color.green(v) + 0.114f * Color.blue(v))
                if (lum < 190f) counts[c]++
            }
            if (small !== bmp) small.recycle()
            bmp.recycle()
        }
        val n = used.sum().coerceAtLeast(1)
        // counts are row-major: index = y * GW + x
        val hit = BooleanArray(GW * GH) { counts[it].toFloat() / n >= REPEAT }

        fun rowHits(y: Int): Int {
            var k = 0
            val base = y * GW
            for (x in 0 until GW) if (hit[base + x]) k++
            return k
        }

        val out = ArrayList<Region>()
        var y = 0
        while (y < GH) {
            if (rowHits(y) < 2) { y++; continue }
            var y2 = y
            while (y2 + 1 < GH && rowHits(y2 + 1) >= 2) y2++
            val cols = BooleanArray(GW)
            for (x in 0 until GW) {
                for (yy in y..y2) if (hit[yy * GW + x]) { cols[x] = true; break }
            }
            var x = 0
            while (x < GW) {
                if (!cols[x]) { x++; continue }
                var x2 = x
                while (x2 + 1 < GW && cols[x2 + 1]) x2++
                val w = (x2 - x + 1).toFloat() / GW
                val h = (y2 - y + 1).toFloat() / GH
                val cx = (x + x2) / 2f / GW
                val cy = (y + y2) / 2f / GH
                val kind = when {
                    cy < 0.15f -> "header"
                    cy > 0.85f -> "footer"
                    w < 0.25f && h < 0.15f -> "logo"
                    w * h > 0.08f -> "watermark"
                    else -> "mark"
                }
                out.add(Region(x.toFloat() / GW, y.toFloat() / GH, (x2 + 1f) / GW, (y2 + 1f) / GH, kind))
                x = x2 + 1
            }
            y = y2 + 1
        }
        return out
    }

    /** Erases the given regions from every page bitmap and rebuilds the page around it. */
    fun clean(doc: PDDocument, regions: List<Region>): Int {
        if (regions.isEmpty()) return 0
        var changed = 0
        for (i in 0 until doc.numberOfPages) {
            val page = doc.getPage(i)
            if (!Pages.isScan(doc, i)) continue
            val bmp = Pages.render(doc, i) ?: continue
            val mutable = try {
                bmp.copy(Bitmap.Config.ARGB_8888, true)
            } catch (e: Throwable) {
                Diag.log("img.page.oom", "page" to i)
                null
            }
            if (mutable == null) { bmp.recycle(); continue }
            var touched = 0
            for (r in regions) touched += erase(mutable, r)
            if (touched == 0) { mutable.recycle(); bmp.recycle(); continue }
            try {
                Pages.replacePage(doc, i, mutable)
                changed++
            } catch (e: Exception) {
                Diag.log("img.flatten.fail", "page" to i, "msg" to e.message)
            } finally {
                mutable.recycle(); bmp.recycle()
            }
        }
        return changed
    }

    /**
     * The page becomes exactly this one image: old content stream and old resource dictionary are
     * dropped, so no original operator can draw on top of the cleaned bitmap.
     */
    fun flatten(doc: PDDocument, page: PDPage, image: PDImageXObject, a4: Boolean = false) {
        val rot = ((page.rotation % 360) + 360) % 360
        if (rot == 90 || rot == 270) {
            val mb = page.mediaBox
            val cb = page.cropBox
            page.mediaBox = PDRectangle(mb.height, mb.width)
            page.cropBox = PDRectangle(cb.height, cb.width)
        }
        page.rotation = 0
        val res = PDResources()
        res.put(COSName.getPDFName("Im0"), image)
        page.resources = res
        val old = page.mediaBox
        // with [a4] the page box becomes A4 in its own orientation and the old page is drawn inside
        // it at one uniform scale, centred: no crop, no stretch, the rest is white margin
        val box = if (a4) a4Box(old) else old
        val scale = minOf(box.width / old.width, box.height / old.height)
        val dw = old.width * scale
        val dh = old.height * scale
        val dx = (box.width - dw) / 2f
        val dy = (box.height - dh) / 2f
        if (a4) {
            page.mediaBox = box
            page.cropBox = box
        }
        PDPageContentStream(doc, page, PDPageContentStream.AppendMode.OVERWRITE, true, true).use { cs ->
            cs.drawImage(image, dx, dy, dw, dh)
        }
    }

    /** A4 in the page's own orientation: 210x297 mm, never turned round. */
    fun a4Box(old: PDRectangle): PDRectangle =
        if (old.width > old.height) PDRectangle(841.89f, 595.28f) else PDRectangle(595.28f, 841.89f)

    /** true when the page is already A4 (within 2 mm) in either orientation. */
    fun isA4(box: PDRectangle): Boolean {
        val w = box.width * 25.4f / 72f
        val h = box.height * 25.4f / 72f
        val lo = minOf(w, h)
        val hi = maxOf(w, h)
        return Math.abs(lo - 210f) < 2f && Math.abs(hi - 297f) < 2f
    }

    /** Replaces a page with one bitmap, stored losslessly: no JPEG, no quality setting. */
    fun replacePage(doc: PDDocument, index: Int, bmp: Bitmap) {
        Pages.replacePage(doc, index, bmp)
    }

    private fun erase(bmp: Bitmap, r: Region): Int {
        val w = bmp.width
        val h = bmp.height
        val x0 = (r.x0 * w).toInt().coerceIn(0, w - 1)
        val x1 = (r.x1 * w).toInt().coerceIn(x0 + 1, w)
        val y0 = (r.y0 * h).toInt().coerceIn(0, h - 1)
        val y1 = (r.y1 * h).toInt().coerceIn(y0 + 1, h)
        val paper = paperColour(bmp, x0, y0, x1, y1)
        val paperLum = lum(paper)
        var touched = 0
        val strict = r.kind == "watermark"
        for (y in y0 until y1) {
            for (x in x0 until x1) {
                val c = bmp.getPixel(x, y)
                val l = lum(c)
                if (l > paperLum - 12f) continue
                // a watermark that crosses text only loses its light ink; dark strokes stay
                if (strict && l < paperLum - 120f) continue
                bmp.setPixel(x, y, paper)
                touched++
            }
        }
        return touched
    }

    private fun paperColour(bmp: Bitmap, x0: Int, y0: Int, x1: Int, y1: Int): Int {
        var r = 0L; var g = 0L; var b = 0L; var n = 0
        for (x in x0 until x1) {
            listOf(y0, y1 - 1).forEach { y ->
                if (y in 0 until bmp.height) {
                    val c = bmp.getPixel(x, y)
                    if (lum(c) > 150f) { r += Color.red(c); g += Color.green(c); b += Color.blue(c); n++ }
                }
            }
        }
        return if (n == 0) Color.WHITE else Color.rgb((r / n).toInt(), (g / n).toInt(), (b / n).toInt())
    }

    private fun lum(c: Int): Float = 0.299f * Color.red(c) + 0.587f * Color.green(c) + 0.114f * Color.blue(c)
}
