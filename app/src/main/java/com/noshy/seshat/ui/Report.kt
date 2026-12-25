package com.noshy.seshat.ui

import android.os.Build
import com.noshy.seshat.BuildConfig
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * تقرير واحد يتبعت: كل حاجة مهمة عن التطبيق، من غير أي سر.
 * الأرقام كلها من سجل التشخيص الفعلي، والمحادثات من الملف المحفوظ.
 */
object DiagReport {

    data class Line(val time: String, val event: String, val fields: Map<String, String>) {
        fun f(k: String): String = fields[k] ?: ""
        fun int(k: String): Int = fields[k]?.toIntOrNull() ?: -1
    }

    /** سطور السجل: "وقت | حدث | مفتاح=قيمة | …" */
    fun parse(log: String): List<Line> = log.lineSequence().mapNotNull { raw ->
        val parts = raw.split(" | ")
        if (parts.size < 2) null
        else {
            val fields = LinkedHashMap<String, String>()
            for (i in 2 until parts.size) {
                val kv = parts[i].split("=", limit = 2)
                if (kv.size == 2) fields[kv[0]] = kv[1]
            }
            Line(parts[0].trim(), parts[1].trim(), fields)
        }
    }.toList()

    private fun okCode(code: Int) = code in 200..299

    /**
     * @param log سجل التشخيص
     * @param chats كل الشاتات
     * @param extra معلومات إضافية (المزوّد الحالي، عدد سطور الذاكرة)
     */
    fun build(
        log: String,
        chats: ChatsState,
        provider: String,
        memoryLines: Int,
        crashText: String?
    ): String {
        val lines = parse(log)
        val fmt = SimpleDateFormat("d MMM yyyy، HH:mm", Locale("ar", "EG"))
        val sb = StringBuilder()

        sb.append("# تقرير سشات\n\n")
        sb.append("اتولد: ").append(fmt.format(Date())).append("\n\n")

        // ١) البيانات
        sb.append("## ١. البيانات\n\n")
        sb.append("| | |\n|---|---|\n")
        sb.append("| إصدار التطبيق | ").append(BuildConfig.VERSION_NAME)
            .append(" (").append(BuildConfig.VERSION_CODE).append(") |\n")
        sb.append("| المزوّد الحالي | ").append(provider).append(" |\n")
        sb.append("| الجهاز | ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append(" |\n")
        sb.append("| أندرويد | ").append(Build.VERSION.RELEASE).append(" (SDK ").append(Build.VERSION.SDK_INT).append(") |\n")
        val rt = Runtime.getRuntime()
        sb.append("| الذاكرة | ").append((rt.totalMemory() - rt.freeMemory()) / (1024 * 1024))
            .append(" من ").append(rt.maxMemory() / (1024 * 1024)).append(" ميجا |\n")
        sb.append("| الشاتات | ").append(chats.sessions.size).append(" في ").append(chats.groups.size).append(" جروب |\n")
        sb.append("| سطور الذاكرة | ").append(memoryLines).append(" |\n")
        sb.append("| سطور السجل | ").append(lines.size).append(" |\n\n")

        // ٢) ملخص
        val calls = lines.filter { it.event in setOf("net", "oa", "router.try", "oa.stream", "tool.turn", "memory.try", "title.try") }
        val okCalls = calls.count { okCode(it.int("code")) }
        val failures = calls.filter { it.int("code") > 0 && !okCode(it.int("code")) }
        val ms = calls.mapNotNull { it.f("ms").toIntOrNull() }.filter { it > 0 }
        sb.append("## ٢. ملخص\n\n")
        sb.append("- طلبات للموديل: ").append(calls.size).append("\n")
        sb.append("- نجحت: ").append(okCalls).append(if (calls.isEmpty()) "" else
            " (" + (okCalls * 100 / calls.size) + "%)").append("\n")
        if (ms.isNotEmpty()) sb.append("- متوسط زمن الرد: ").append(ms.average().toInt()).append(" مللي\n")
        val byCode = failures.groupingBy { it.f("code") }.eachCount().entries
            .sortedByDescending { it.value }.take(5)
        if (byCode.isNotEmpty()) {
            sb.append("- أكتر أكواد فشل: ").append(byCode.joinToString("، ") { it.key + " (" + it.value + ")" }).append("\n")
        }
        sb.append("\n")

        // ٣) محاولات المزوّد
        sb.append("## ٣. محاولات المزوّد\n\n")
        if (calls.isEmpty()) sb.append("مفيش محاولات مسجلة.\n\n")
        else {
            sb.append("| الوقت | الحدث | المزوّد | الموديل | الكود | مللي | النتيجة |\n|---|---|---|---|---|---|---|\n")
            calls.takeLast(200).forEach { l ->
                sb.append("| ").append(l.time).append(" | ").append(l.event)
                    .append(" | ").append(l.f("provider").ifBlank { "جوجل" })
                    .append(" | ").append(l.f("model").ifBlank { "-" })
                    .append(" | ").append(l.f("code").ifBlank { "-" })
                    .append(" | ").append(l.f("ms").ifBlank { "-" })
                    .append(" | ").append(if (okCode(l.int("code"))) "نجح" else "فشل")
                    .append(" |\n")
            }
            sb.append("\n")
        }

        // ٤) الأفعال
        val tools = lines.filter { it.event in setOf("tool.call", "tool.ok", "tool.error") }
        sb.append("## ٤. الأفعال\n\n")
        if (tools.isEmpty()) sb.append("مفيش أفعال مسجلة.\n\n")
        else {
            sb.append("| الوقت | الفعل | النتيجة | السبب |\n|---|---|---|---|\n")
            tools.takeLast(200).forEach { l ->
                sb.append("| ").append(l.time).append(" | ").append(l.f("name").ifBlank { "-" })
                    .append(" | ").append(l.event.removePrefix("tool."))
                    .append(" | ").append(l.f("why").ifBlank { "-" }).append(" |\n")
            }
            sb.append("\n")
        }

        // ٥) المحادثات
        sb.append("## ٥. المحادثات\n\n")
        val groups = chats.groups.associateBy { it.id }
        chats.sessions.sortedBy { it.created }.forEach { c ->
            sb.append("### ").append(c.title)
            sb.append(" — ").append(groups[c.groupId]?.name ?: "بدون جروب")
            sb.append(" · ").append(fmt.format(Date(c.created))).append("\n\n")
            c.messages.forEach { m ->
                when (m) {
                    is Msg.User -> sb.append("- **المستخدم:** ").append(m.text.replace("\n", " ")).append("\n")
                    is Msg.Bot -> sb.append("- **سشات:** ").append(m.text.replace("\n", " ")).append("\n")
                    is Msg.FileMsg -> sb.append("- **ملف:** ").append(m.doc.name).append(" (").append(m.doc.pages).append(" صفحة)\n")
                    is Msg.Ask -> sb.append("- **سؤال:** ").append(m.text.replace("\n", " "))
                        .append(if (m.answered != null) " ← " + (m.answerLabel ?: m.answered) else " (محدش رد)").append("\n")
                    else -> { }
                }
            }
            sb.append("\n")
        }

        // ٦) العقبات
        sb.append("## ٦. العقبات\n\n")
        val problems = lines.filter {
            it.event.contains("fail") || it.event.contains("error") || it.event.contains("oom") ||
                it.event == "crash" || it.event == "provider.switch" || it.event == "tool.repeat"
        }
        if (problems.isEmpty() && crashText.isNullOrBlank()) sb.append("مفيش عقبات مسجلة.\n")
        else {
            problems.takeLast(80).forEach { l ->
                sb.append("- ").append(l.time).append(" `").append(l.event).append("` ")
                    .append(l.fields.entries.joinToString("، ") { e -> e.key + "=" + e.value }).append("\n")
            }
            if (!crashText.isNullOrBlank()) {
                sb.append("\n### آخر crash\n\n```\n").append(crashText.take(6000)).append("\n```\n")
            }
        }
        return sb.toString()
    }
}
