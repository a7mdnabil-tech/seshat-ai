package com.noshy.seshat.ui

import android.graphics.Bitmap
import android.graphics.Color
import com.noshy.seshat.core.ImageOps
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import java.io.ByteArrayOutputStream
import java.io.IOException

/** PDFBox-Android hands back a Bitmap, so re-encoding stays on the platform side. */
class AndroidImageOps : ImageOps {

    override fun toJpeg(img: PDImageXObject, targetW: Int, targetH: Int, quality: Int): ByteArray {
        val tw = targetW.coerceAtLeast(1)
        val th = targetH.coerceAtLeast(1)
        val src = decode(img, tw, th)
        val scaled = if (src.width == tw && src.height == th) src
        else Bitmap.createScaledBitmap(src, tw, th, true)
        val out = ByteArrayOutputStream()
        val ok = scaled.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(20, 95), out)
        // only bitmaps we allocated are recycled; PDFBox may still hold and reuse its own
        if (scaled !== src) scaled.recycle()
        if (!ok) throw IOException("jpeg encode failed")
        return out.toByteArray()
    }

    /**
     * PDFBox-Android can decode at a subsampling step, so a 600-dpi A4 page never has to exist as a
     * full ARGB bitmap: ask for the smallest power-of-two step that still covers the target size.
     */
    private fun decode(img: PDImageXObject, tw: Int, th: Int): Bitmap {
        var sub = 1
        var guard = 0
        while (guard++ < 8 && img.width / (sub * 2) >= tw && img.height / (sub * 2) >= th) sub *= 2
        return try {
            img.getImage(null, sub)
        } catch (e: OutOfMemoryError) {
            Diag.log("img.oom", "w" to img.width, "h" to img.height, "sub" to sub)
            try {
                img.getImage(null, sub * 2)
            } catch (e2: Throwable) {
                throw IOException("decode: " + e2.message)
            }
        } catch (e: Throwable) {
            throw IOException("decode: " + e.message)
        }
    }

    override fun whiteJpeg(): ByteArray {
        val bmp = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.WHITE)
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 90, out)
        bmp.recycle()
        return out.toByteArray()
    }
}
