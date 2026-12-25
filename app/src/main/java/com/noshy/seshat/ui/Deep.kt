package com.noshy.seshat.ui

import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.File

/**
 * التحليل العميق: بيتنفّذ لما المستخدم يطلبه هو، مش مع الفتح.
 * بيقرا الملف كله مرة واحدة ويرجّع أرقام، وكل حاجة بتحصل في الخلفية.
 */
object Deep {

    data class Report(val lines: List<String>)

    fun pdf(doc: PDDocument, name: String, size: Long): Report {
        val pages = doc.numberOfPages
        val text = try {
            PDFTextStripper().apply { startPage = 1; endPage = pages }.getText(doc)
        } catch (e: Throwable) { "" }
        val words = text.split(Regex("\\s+")).count { it.isNotBlank() }
        var images = 0
        var emptyPages = 0
        var scanPages = 0
        for (i in 0 until pages) {
            val page = try { doc.getPage(i) } catch (e: Throwable) { continue }
            var has = false
            try {
                val res = page.resources
                if (res != null) for (nm in res.xObjectNames) {
                    val x = try { res.getXObject(nm) } catch (e: Throwable) { null }
                    if (x is PDImageXObject) { images++; has = true }
                }
            } catch (e: Throwable) { }
            if (has) scanPages++
            val pageText = try {
                PDFTextStripper().apply { startPage = i + 1; endPage = i + 1 }.getText(doc)
            } catch (e: Throwable) { "" }
            if (pageText.isBlank()) emptyPages++
        }
        val lines = ArrayList<String>()
        // الاسم والحجم بس في السطر الأول: عدد الصفحات بيتقال مرة واحدة تحت
        lines.add("$name — ${bytes(size)}")
        if (words == 0) {
            // سكان: مفيش نص خالص
            lines.add("${Ar.of(pages)} صفحة · ${Ar.of(scanPages)} صفحة فيها صور · ${Ar.of(emptyPages)} صفحة فاضية")
        } else {
            lines.add("${Ar.of(pages)} صفحة · ${Ar.of(words)} كلمة · ${Ar.of(images)} صورة")
            lines.add("نص قابل للبحث: " + if (words > 0) "أيوه" else "لأ")
            lines.add("اللغة: " + language(text))
        }
        return Report(lines)
    }

    fun textFile(f: File): Report {
        val raw = try { f.readText() } catch (e: Throwable) { "" }
        val lines = raw.lines()
        val words = raw.split(Regex("\\s+")).count { it.isNotBlank() }
        val out = ArrayList<String>()
        out.add("${f.name} — ${Ar.of(lines.size)} سطر · ${Ar.of(words)} كلمة · ${Ar.of(raw.length)} حرف")
        out.add("اللغة: " + language(raw))
        val head = lines.filter { it.isNotBlank() }.take(3)
        if (head.isNotEmpty()) out.add("أول ٣ سطور:\n" + head.joinToString("\n") { "• " + it.take(80) })
        return Report(out)
    }

    fun image(f: File): Report {
        val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeFile(f.path, o)
        val out = ArrayList<String>()
        out.add("${f.name} — ${Ar.of(o.outWidth)}×${Ar.of(o.outHeight)} بكسل · ${bytes(f.length())}")
        return Report(out)
    }

    /** عربي لو أغلب الحروف في نطاق العربي */
    fun language(text: String): String {
        var ar = 0
        var en = 0
        for (c in text) {
            if (c in '\u0600'..'\u06FF') ar++ else if (c in 'a'..'z' || c in 'A'..'Z') en++
        }
        if (ar == 0 && en == 0) return "غير معروفة"
        if (ar >= en) return "عربي"
        return "إنجليزي"
    }

    private fun bytes(n: Long): String = when {
        n >= 1024 * 1024 -> Ar.digits(String.format(java.util.Locale.US, "%.1f", n / (1024.0 * 1024.0))) + " ميجا"
        n >= 1024 -> Ar.of(n / 1024) + " كيلو"
        else -> Ar.of(n) + " بايت"
    }
}
