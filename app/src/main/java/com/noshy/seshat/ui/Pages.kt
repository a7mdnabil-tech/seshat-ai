package com.noshy.seshat.ui

import android.graphics.Bitmap
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.rendering.PDFRenderer
import java.io.File
import java.io.FileOutputStream

/**
 * Page raster helpers with one rule: a page is only ever drawn at the resolution its own scan has.
 * Nothing here downsamples. A page that the filter actually changed is written back once as JPEG at
 * [JPEG_QUALITY]; a page it did not change keeps its original image, byte for byte.
 */
object Pages {

    /** Never below this: under 40 the text starts to smear when it is printed. */
    const val QUALITY_FLOOR = 40

    /** The tight ceiling only has to be met at this quality or better. */
    const val GOOD_QUALITY = 68

    /**
     * The qualities tried, best first, until a page fits under its byte ceiling. The user asked for
     * automatic compression: as high a quality as the ceiling allows, never below [QUALITY_FLOOR].
     */
    val QUALITY_LADDER = intArrayOf(95, 88, 82, 78, 75, 72, 70, GOOD_QUALITY, 60, 52, 45, QUALITY_FLOOR)

    /** What one page came out as. */
    data class Encoded(val quality: Int, val bytes: ByteArray, val atFloor: Boolean,
                       val usedException: Boolean = false,
                       /** even the floor came out bigger than the page already was: keep the page */
                       val keepOriginal: Boolean = false) {
        val size: Int get() = bytes.size
    }

    /** The byte length of the page's own image stream, as it sits in the file now. */
    fun pageImageBytes(doc: PDDocument, index: Int): Int = try {
        val res = doc.getPage(index).resources
        var best: PDImageXObject? = null
        var area = 0
        if (res != null) {
            for (name in res.xObjectNames) {
                val x = try { res.getXObject(name) } catch (e: Throwable) { null }
                if (x is PDImageXObject && x.width * x.height > area) { area = x.width * x.height; best = x }
            }
        }
        best?.cosObject?.getInt(COSName.LENGTH) ?: 0
    } catch (e: Throwable) { 0 }

    /**
     * Encodes the page as the best quality that stays under [targetBytes]. Returns the last attempt
     * when even the floor does not fit, and says so.
     */
    fun encodeFor(bmp: Bitmap, primaryBytes: Int, exceptionBytes: Int, origBytes: Int): Encoded {
        val tight = if (origBytes > 0) minOf(primaryBytes, origBytes) else primaryBytes
        val loose = if (origBytes > 0) minOf(exceptionBytes, origBytes) else exceptionBytes
        val made = HashMap<Int, ByteArray>()

        fun bytesAt(q: Int): ByteArray = made.getOrPut(q) {
            val out = java.io.ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, q, out)
            out.toByteArray()
        }

        // 1) the ceiling itself, as long as the quality stays good
        for (q in QUALITY_LADDER) {
            if (q < GOOD_QUALITY) continue
            val b = bytesAt(q)
            if (b.size <= tight) return Encoded(q, b, false, false)
        }
        // 2) the same quality floor, but with the exception ceiling
        for (q in QUALITY_LADDER) {
            if (q < GOOD_QUALITY) continue
            val b = bytesAt(q)
            if (b.size <= loose) return Encoded(q, b, false, loose > tight)
        }
        // 3) quality drops below the good line: keep going down to the floor
        for (q in QUALITY_LADDER) {
            if (q >= GOOD_QUALITY) continue
            val b = bytesAt(q)
            if (b.size <= loose) return Encoded(q, b, false, loose > tight)
        }
        val floor = bytesAt(QUALITY_FLOOR)
        // a page is never written bigger than it already was, not even at the floor
        if (origBytes > 0 && floor.size > origBytes) {
            return Encoded(QUALITY_FLOOR, ByteArray(0), true, loose > tight, keepOriginal = true)
        }
        return Encoded(QUALITY_FLOOR, floor, true, loose > tight)
    }

    /** the most one page may occupy: a 300 dpi A4 scan (8.7M) fits, a huge one is scaled down */
    private const val MAX_PIXELS = 6_500_000.0

    /** looking at a page never needs more than this: a 3 megapixel copy is enough to find a mark */
    private const val LOOK_PIXELS = 3_000_000.0
    private const val LOOK_LONG_SIDE = 1600f

    /** true when the page is a scan: one image covering most of it. A text page is never rasterised. */
    fun isScan(doc: PDDocument, index: Int): Boolean {
        return try {
            val page = doc.getPage(index)
            val box = page.mediaBox
            val pageArea = box.width * box.height
            var best = 0f
            val res = page.resources
            if (res != null) {
                for (name in res.xObjectNames) {
                    val x = try { res.getXObject(name) } catch (e: Throwable) { null } ?: continue
                    if (x is PDImageXObject) {
                        val a = x.width.toFloat() * x.height.toFloat()
                        if (a > best) best = a
                    }
                }
            }
            pageArea > 0 && best / pageArea >= 0.4f
        } catch (e: Throwable) {
            false
        }
    }

    /** the scale at which the page's own scan is drawn 1:1, never below 72 dpi, never above 432 */
    fun nativeScale(doc: PDDocument, index: Int): Float {
        return try {
            val page: PDPage = doc.getPage(index)
            val box = page.mediaBox
            val w = box.width
            var px = 0
            val res = page.resources
            if (res != null) {
                for (name in res.xObjectNames) {
                    val x = try { res.getXObject(name) } catch (e: Throwable) { null } ?: continue
                    if (x is PDImageXObject && x.width > px) px = x.width
                }
            }
            if (w <= 0f || px <= 0) {
                1.0f
            } else {
                var scale = (px / w).coerceIn(1.0f, 6.0f)
                // one page at a time has to fit in memory: cap the raster, never the stored quality
                val area = box.width * box.height * scale * scale
                if (area > MAX_PIXELS) {
                    scale = (scale * Math.sqrt(MAX_PIXELS / area.toDouble())).toFloat()
                }
                scale.coerceAtLeast(1.0f)
            }
        } catch (e: Throwable) {
            1.0f
        }
    }

    /**
     * A small copy of the page for detection only. When the page is one big JPEG (the usual scan) the
     * bytes are decoded at a fraction of their size, which costs a fraction of a full render; anything
     * else falls back to a normal small render.
     */
    fun quickPage(doc: PDDocument, index: Int, targetW: Int = 700): Bitmap? {
        return try {
            val page = doc.getPage(index)
            val box = page.mediaBox
            val area = box.width * box.height
            val res = page.resources
            if (res != null && area > 0f) {
                var best: PDImageXObject? = null
                var bestArea = 0f
                for (name in res.xObjectNames) {
                    val x = try { res.getXObject(name) } catch (e: Throwable) { null } ?: continue
                    if (x is PDImageXObject) {
                        val a = x.width.toFloat() * x.height.toFloat()
                        if (a > bestArea) { bestArea = a; best = x }
                    }
                }
                val img = best
                if (img != null && bestArea / area >= 0.4f) {
                    val bytes = img.cosObject.createInputStream().use { it.readBytes() }
                    val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                    if (bounds.outWidth > 0) {
                        var sample = 1
                        while (bounds.outWidth / (sample * 2) >= targetW) sample *= 2
                        val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
                        val bmp = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                        if (bmp != null) return bmp
                    }
                }
            }
            render(doc, index, 1.2f)
        } catch (e: Throwable) {
            Diag.log("pages.quick.fail", "page" to index, "type" to e.javaClass.simpleName)
            render(doc, index, 1.2f)
        }
    }

    /**
     * The scale that draws a page with its long side about [longSide] pixels. The mark is found by a
     * window of 41 pixels, so a page drawn too small hides it: the preview is always this size or the
     * page's own size, never smaller.
     */
    fun previewScale(doc: PDDocument, index: Int, longSide: Int = 1100): Float = try {
        val box = doc.getPage(index).mediaBox
        val longest = Math.max(box.width, box.height)
        if (longest <= 0f) 1f else (longSide / longest).coerceIn(0.3f, 6f)
    } catch (e: Throwable) {
        1f
    }

    /**
     * The page's own image, decoded as it is stored — not the page drawn. The recipe works on these
     * pixels, because drawing the page shifts every colour (colour management), and the result then
     * stops matching what the same recipe gives on the raw image.
     */
    fun pageImage(doc: PDDocument, index: Int): Bitmap? = try {
        val page = doc.getPage(index)
        var best: PDImageXObject? = null
        var area = 0
        val res = page.resources
        if (res != null) {
            for (name in res.xObjectNames) {
                val x = try { res.getXObject(name) } catch (e: Throwable) { null }
                if (x is PDImageXObject && x.width * x.height > area) { area = x.width * x.height; best = x }
            }
        }
        best?.image
    } catch (e: Throwable) {
        Diag.log("pages.image.fail", "page" to index, "type" to e.javaClass.simpleName)
        null
    }

    /**
     * The scale for a pass that only looks: long side at most [LOOK_LONG_SIDE], area at most
     * [LOOK_PIXELS]. The page as it is written into the output file keeps its own resolution.
     */
    fun lookScale(doc: PDDocument, index: Int): Float = try {
        val box = doc.getPage(index).mediaBox
        val longest = Math.max(box.width, box.height)
        if (longest <= 0f) 1f else {
            var s = Math.min(nativeScale(doc, index), LOOK_LONG_SIDE / longest)
            val area = box.width * box.height * s * s
            if (area > LOOK_PIXELS) s = (s * Math.sqrt(LOOK_PIXELS / area.toDouble())).toFloat()
            s.coerceIn(0.3f, 6f)
        }
    } catch (e: Throwable) {
        1f
    }

    /** one page, small, for measuring: never the full-resolution page */
    fun look(doc: PDDocument, index: Int): Bitmap? = try {
        PDFRenderer(doc).renderImage(index, lookScale(doc, index))
    } catch (e: Throwable) {
        Diag.log("pages.look.fail", "page" to index, "type" to e.javaClass.simpleName)
        null
    }

    fun render(doc: PDDocument, index: Int, scale: Float = -1f): Bitmap? = try {
        PDFRenderer(doc).renderImage(index, if (scale > 0f) scale else nativeScale(doc, index))
    } catch (e: Throwable) {
        Diag.log("pages.render.fail", "page" to index, "type" to e.javaClass.simpleName)
        null
    }

    /** PNG: no quality setting, nothing thrown away. */
    fun writePng(px: IntArray, w: Int, h: Int, f: File): Boolean = try {
        val bmp = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
        FileOutputStream(f).use { out -> bmp.compress(Bitmap.CompressFormat.PNG, 100, out) }
        bmp.recycle()
        true
    } catch (e: Throwable) {
        Diag.log("pages.png.fail", "type" to e.javaClass.simpleName)
        false
    }

    fun writePng(bmp: Bitmap, f: File): Boolean = try {
        FileOutputStream(f).use { out -> bmp.compress(Bitmap.CompressFormat.PNG, 100, out) }
        true
    } catch (e: Throwable) {
        Diag.log("pages.png.fail", "type" to e.javaClass.simpleName)
        false
    }

    /**
     * The page becomes exactly this bitmap, saved as JPEG at [JPEG_QUALITY]: the page keeps its size
     * and its position, and the bytes are written once — the JPEG is embedded as it is, never
     * re-encoded a second time.
     */
    fun replacePage(doc: PDDocument, index: Int, bmp: Bitmap, primaryBytes: Int = Int.MAX_VALUE,
                    exceptionBytes: Int = Int.MAX_VALUE, origBytes: Int = 0,
                    a4: Boolean = false): Encoded {
        val encoded = encodeFor(bmp, primaryBytes, exceptionBytes, origBytes)
        if (encoded.bytes.isNotEmpty()) {
            val image = JPEGFactory.createFromStream(doc, java.io.ByteArrayInputStream(encoded.bytes))
            ImageClean.flatten(doc, doc.getPage(index), image, a4)
        }
        return encoded
    }

    fun resourceName(): COSName = COSName.getPDFName("Im0")
}
