package com.noshy.seshat.ui

import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import java.io.File

/**
 * شغل المكتبة على PDF: دمج، تقسيم، ترتيب، تدوير، حذف صفحات، صور→PDF، PDF→صور.
 * كل عملية بتكتب ملف جديد، والأصل مايتلمسش.
 */
object PdfOps {

    /** "1-3,5,8-9" → [0,1,2,4,7,8] (فهارس من صفر) */
    fun parseRanges(text: String, pages: Int): List<Int> {
        val out = LinkedHashSet<Int>()
        for (part in text.split(",", "،", " ")) {
            val t = part.trim()
            if (t.isEmpty()) continue
            if (t.contains("-")) {
                val (a, b) = t.split("-", limit = 2)
                val from = a.trim().toIntOrNull() ?: continue
                val to = b.trim().toIntOrNull() ?: continue
                for (p in minOf(from, to)..maxOf(from, to)) if (p in 1..pages) out.add(p - 1)
            } else {
                val p = t.toIntOrNull() ?: continue
                if (p in 1..pages) out.add(p - 1)
            }
        }
        return out.toList()
    }

    /** دمج ملفات بالترتيب، والناتج ملف جديد */
    fun merge(sources: List<PDDocument>, out: File): Int {
        val target = PDDocument()
        var pages = 0
        try {
            for (src in sources) {
                for (i in 0 until src.numberOfPages) {
                    target.importPage(src.getPage(i))
                    pages++
                }
            }
            target.save(out)
        } finally {
            try { target.close() } catch (_: Throwable) { }
        }
        return pages
    }

    /** الصفحات المختارة بس، بترتيب النطاق */
    fun pick(doc: PDDocument, indexes: List<Int>, out: File): Int {
        val target = PDDocument()
        try {
            for (i in indexes) {
                if (i in 0 until doc.numberOfPages) target.importPage(doc.getPage(i))
            }
            target.save(out)
        } finally {
            try { target.close() } catch (_: Throwable) { }
        }
        return target.numberOfPages
    }

    /** ترتيب جديد للصفحات: القايمة فهارس من صفر */
    fun reorder(doc: PDDocument, order: List<Int>, out: File): Int = pick(doc, order, out)

    /** حذف صفحات: الباقي بترتيبه */
    fun without(doc: PDDocument, remove: Set<Int>, out: File): Int =
        pick(doc, (0 until doc.numberOfPages).filterNot { it in remove }, out)

    /** تدوير صفحات بدرجات (٩٠/١٨٠/٢٧٠) — على نسخة، والأصل مايتغيّرش */
    fun rotate(doc: PDDocument, indexes: List<Int>, degrees: Int, out: File): Int {
        val list = if (indexes.isEmpty()) (0 until doc.numberOfPages).toList() else indexes
        for (i in list) {
            if (i !in 0 until doc.numberOfPages) continue
            val page = doc.getPage(i)
            page.rotation = ((page.rotation + degrees) % 360 + 360) % 360
        }
        doc.save(out)
        return list.size
    }

    /** صور → PDF: كل صورة صفحة بمقاسها */
    fun imagesToPdf(images: List<File>, out: File): Int {
        val doc = PDDocument()
        try {
            for (f in images) {
                val bmp = android.graphics.BitmapFactory.decodeFile(f.path) ?: continue
                try {
                    val img = PDImageXObject.createFromFile(f.path, doc)
                    val page = PDPage(PDRectangle(bmp.width.toFloat(), bmp.height.toFloat()))
                    doc.addPage(page)
                    PDPageContentStream(doc, page).use { cs ->
                        cs.drawImage(img, 0f, 0f, bmp.width.toFloat(), bmp.height.toFloat())
                    }
                } finally {
                    bmp.recycle()
                }
            }
            doc.save(out)
        } finally {
            try { doc.close() } catch (_: Throwable) { }
        }
        return doc.numberOfPages
    }

    /** PDF → صور PNG في مجلد، ويرجع عدد الصور */
    fun toImages(doc: PDDocument, dir: File, longSide: Int = 1600): Int {
        dir.mkdirs()
        var n = 0
        for (i in 0 until doc.numberOfPages) {
            val bmp = Pages.look(doc, i) ?: continue
            val f = File(dir, String.format("page-%03d.png", i + 1))
            if (Pages.writePng(bmp, f)) n++
            bmp.recycle()
        }
        return n
    }
}
