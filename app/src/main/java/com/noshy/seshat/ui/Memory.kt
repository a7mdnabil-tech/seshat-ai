package com.noshy.seshat.ui

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * ذاكرة سشات: سطور قصيرة عن المستخدم، على الجهاز، من غير سيرفر.
 * بتتكتب من المحادثات، وبتتقرا قبل كل طلب — بس اللي له علاقة بالطلب، مش كل حاجة.
 */
object Memory {

    data class Note(
        val id: String,
        val text: String,
        /** تفضيل / اسم / قاعدة تنظيم / قرار / معلومة */
        val kind: String,
        val at: Long,
        val uses: Int = 0,
        /** آخر مرة اتستخدم فيها السطر */
        val lastUsed: Long = 0L,
        /** الشات اللي اتكوّنت منه */
        val source: String = ""
    )

    /** أقصى عدد سطور: الأقدم والأقل استخدامًا بيتشال لما يتملى */
    const val CAP = 200

    private const val FILE = "memory.json"

    private fun file(ctx: Context) = File(ctx.filesDir, FILE)

    fun enabled(ctx: Context): Boolean =
        ctx.getSharedPreferences("seshat", Context.MODE_PRIVATE).getBoolean("memory_on", true)

    fun setEnabled(ctx: Context, on: Boolean) {
        ctx.getSharedPreferences("seshat", Context.MODE_PRIVATE).edit().putBoolean("memory_on", on).apply()
        Diag.crumb("memory.toggle", "on" to on)
    }

    fun all(ctx: Context): List<Note> = try {
        val f = file(ctx)
        if (!f.exists()) emptyList() else {
            val arr = JSONArray(f.readText())
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.getJSONObject(i)
                val t = o.optString("text").trim()
                if (t.isBlank()) null else Note(
                    o.optString("id"), t, o.optString("kind", "معلومة"),
                    o.optLong("at", 0L), o.optInt("uses", 0), o.optLong("lastUsed", 0L),
                    o.optString("source", "")
                )
            }
        }
    } catch (e: Throwable) {
        emptyList()
    }

    fun save(ctx: Context, notes: List<Note>) {
        try {
            val arr = JSONArray()
            notes.forEach { n ->
                arr.put(
                    JSONObject().put("id", n.id).put("text", n.text).put("kind", n.kind)
                        .put("at", n.at).put("uses", n.uses).put("source", n.source)
                        .put("lastUsed", n.lastUsed)
                )
            }
            val tmp = File(ctx.filesDir, "$FILE.tmp")
            tmp.writeText(arr.toString())
            val target = file(ctx)
            if (!tmp.renameTo(target)) { tmp.copyTo(target, overwrite = true); tmp.delete() }
        } catch (e: Throwable) {
            Diag.log("memory.save.fail", "type" to e.javaClass.simpleName)
        }
    }

    /** تطبيع عربي بسيط: تشكيل، أ/إ/آ، ى/ي، ة/ه */
    fun norm(s: String): String {
        val sb = StringBuilder()
        for (ch in s) {
            when (ch) {
                in '\u064B'..'\u0652' -> { }        // التشكيل
                '\u0623', '\u0625', '\u0622', '\u0671' -> sb.append('\u0627')
                '\u0649' -> sb.append('\u064A')
                '\u0629' -> sb.append('\u0647')
                else -> sb.append(ch.lowercaseChar())
            }
        }
        return sb.toString()
    }

    /**
     * كلمات السطر: أطول من حرفين، من غير «ال» في أوله، ومن غير الأرقام —
     * عشان «سطر رقم 1» و«سطر رقم 11» ميبقوش نفس الحاجة.
     */
    private fun words(s: String): Set<String> =
        norm(s).split(' ', '،', ',', '.', '؟', '?', '!', ':', '(', ')', '\n')
            .map { it.removePrefix("ال") }
            // كلمة أطول من حرفين، أو رقم (الرقم بيفرّق بين «الصف ٦» و«الصف ٣»)
            .filter { it.length > 2 || it.any { c -> c.isDigit() } }
            .toSet()

    /** كلمتين متساويتين، أو واحدة بداية التانية (جروب/جروبات) */
    private fun alike(a: String, b: String): Boolean {
        if (a == b) return true
        val n = minOf(a.length, b.length, 4)
        return n >= 3 && a.take(n) == b.take(n)
    }

    private fun overlap(x: Set<String>, y: Set<String>): Int {
        var n = 0
        for (a in x) if (y.any { alike(a, it) }) n++
        return n
    }

    /**
     * أقرب السطور للطلب الحالي: تشابه كلمات بعد التطبيع.
     * بيرجع [] لو مفيش حاجة قريبة — مفيش حشر للذاكرة كلها في كل طلب.
     */
    fun relevant(notes: List<Note>, query: String, limit: Int = 8): List<Note> {
        val q = words(query)
        if (q.isEmpty() || notes.isEmpty()) return emptyList()
        val scored = notes.mapNotNull { n ->
            val hit = overlap(words(n.text), q)
            if (hit == 0) null else n to (hit * 10 - n.uses)
        }
        return scored.sortedByDescending { it.second }.take(limit).map { it.first }
    }

    /** السطر اللي بيتحط في التعليمات قبل الطلب */
    fun block(notes: List<Note>): String {
        if (notes.isEmpty()) return ""
        return "\n\n**اللي فاكره عن المستخدم (من محادثات سابقة):**\n" +
            notes.joinToString("\n") { "• " + it.text }
    }

    /** السطر ده موجود قبل كده بنفس المعنى؟ */
    fun same(a: String, b: String): Boolean {
        val x = words(a)
        val y = words(b)
        if (x.isEmpty() || y.isEmpty()) return false
        val common = overlap(x, y)
        if (common < 2) return false
        // نفس المعنى تقريبًا: ٨٠٪ من كلمات أقصر سطر. التعارض الحقيقي بتحسمه المراجعة
        return common.toDouble() / minOf(x.size, y.size) >= 0.8
    }

    /**
     * دمج حقيقة جديدة: لو فيها نفس المعنى لسطر قديم بتحدّثه (وتسجل إنها اتغيّرت)،
     * وإلا بتتضاف. ولما يتملى السقف، بيتشال الأقدم والأقل استخدامًا.
     */
    fun merge(existing: List<Note>, incoming: List<Note>, now: Long): List<Note> {
        val out = ArrayList(existing)
        for (n in incoming) {
            if (n.text.isBlank()) continue
            val i = out.indexOfFirst { same(it.text, n.text) }
            if (i >= 0) {
                val old = out[i]
                if (norm(old.text) != norm(n.text)) {
                    out[i] = old.copy(text = n.text, kind = n.kind, at = now, source = n.source)
                }
            } else {
                out.add(n)
            }
        }
        if (out.size <= CAP) return out
        // الأقدم والأقل استخدامًا الأول للخروج
        return out.sortedWith(compareByDescending<Note> { it.uses }.thenByDescending { it.at })
            .take(CAP)
    }

    fun note(text: String, kind: String, now: Long, source: String): Note =
        Note(UUID.randomUUID().toString().take(10), text.trim().take(160), kind, now, 0, 0L, source)

    /** سطر مالوش استخدام من ٣ شهور بيتشال في المراجعة */
    const val STALE_MS = 90L * 24 * 3600 * 1000

    fun stale(notes: List<Note>, now: Long): List<Note> =
        notes.filter { it.uses == 0 && it.lastUsed == 0L && it.at in 1 until (now - STALE_MS) }

    /**
     * تطبيق نتيجة المراجعة: الموديل بيرجّع السطور اللي المفروض تفضل.
     * السطر اللي نصه زي ما هو بيحتفظ بمعرّفه وعدّ استخدامه؛ الجديد بياخد معرّف جديد.
     */
    fun afterReview(existing: List<Note>, keepTexts: List<String>, now: Long): List<Note> {
        val out = ArrayList<Note>()
        for (t in keepTexts) {
            val clean = t.trim()
            if (clean.isBlank()) continue
            if (out.any { same(it.text, clean) }) continue
            val old = existing.firstOrNull { norm(it.text) == norm(clean) }
                ?: existing.firstOrNull { same(it.text, clean) }
            out.add(old?.copy(text = clean) ?: note(clean, "معلومة", now, ""))
        }
        return out.take(CAP)
    }

    val REVIEW_SYSTEM = """
        بتراجع ذاكرة تطبيق عن المستخدم. عندك السطور الحالية، ورجّع النسخة النظيفة منها بس.
        رجّع JSON فقط: {"notes":["سطر","سطر"]}
        قواعد:
        - امسح المتكرر: نفس المعنى مكتوب مرتين يبقى سطر واحد.
        - امسح اللي بقى غلط أو قديم أو مش مؤكد.
        - ادمج السطور اللي بتقول نفس الحاجة في سطر واحد أوضح.
        - امسح أي حاجة مالهاش لازمة للشغل.
        - متضيفش حاجة جديدة، ومتغيّرش معنى حاجة صح.
        - لو مفيش حاجة تتشال، رجّع نفس السطور زي ما هي.
    """.trimIndent()

    /** خطوة الاستخراج: الحقائق الدائمة بس، ورد واحد لكل سطر */
    val EXTRACT_SYSTEM = """
        بتستخرج الحقائق الدائمة عن المستخدم من محادثة، مش ملخصها.
        رجّع JSON فقط: {"notes":[{"text":"...","kind":"تفضيل|اسم|قاعدة تنظيم|قرار|معلومة"}]}
        قواعد صارمة:
        - سطر واحد قصير لكل حقيقة، بالعربي، من غير شرح.
        - تفضيلات ثابتة، أسماء وتسميات، قواعد تنظيم، قرارات، ومعلومات عنه هو.
        - ممنوع: مفاتيح أو كلمات سر أو أرقام بطاقات، وممنوع أي حاجة عن أشخاص تانيين.
        - ممنوع كلام مؤقت («دلوقتي»، «الملف ده»)، وممنوع ملخص المحادثة.
        - لو مفيش حقيقة دائمة، رجّع {"notes":[]}.
    """.trimIndent()
}
