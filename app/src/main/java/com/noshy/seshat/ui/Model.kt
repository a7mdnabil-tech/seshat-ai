package com.noshy.seshat.ui

import org.json.JSONArray
import org.json.JSONObject

enum class Present { BUTTONS, RADIO, LIST, NUMBERED }

/** [note] is the small line under the description: one short word about cost or speed. */
data class Opt(val id: String, val label: String, val desc: String? = null, val note: String? = null)

data class DocRef(
    val id: String,
    val name: String,
    val path: String,
    val pages: Int,
    val size: Long,
    val fingerprint: String,
    /** where the user's original is (a content URI): the file itself is never copied into the app */
    val uri: String? = null
)

sealed interface Msg {
    val id: Long

    data class User(override val id: Long, val text: String) : Msg
    /** [sys] = سطر من التطبيق نفسه (نتيجة فعل أو حالة)، بيتعرض أخضر صغير من غير فقاعة */
    data class Bot(override val id: Long, val text: String, val sys: Boolean = false) : Msg
    data class FileMsg(
        override val id: Long,
        val doc: DocRef,
        val caption: String,
        val isOutput: Boolean,
        /** a file the user downloaded by link: it shows in «ملفاتي» like anything else */
        val isDownload: Boolean = false,
        /** one line about what this file is, from the same model turn that named the chat */
        val summary: String = "",
        /** the file was swept to save space: the bubble stays as a record, the link is gone */
        val removed: Boolean = false
    ) : Msg

    /** تسجيل صوتي: ملف على الجهاز + عينات الموجة + مدته */
    data class Voice(
        override val id: Long,
        val path: String,
        val ms: Long,
        val amps: List<Int> = emptyList()
    ) : Msg

    /** the answer is on its way: three dots, shown the instant the message is sent */
    data class Typing(override val id: Long) : Msg

    /** a download in progress: its bytes, and the two buttons that pause and resume it */
    data class Dl(
        override val id: Long,
        val jobId: String,
        val name: String,
        val url: String,
        val done: Long,
        val total: Long,
        /** running | paused | done | failed */
        val state: String
    ) : Msg

    /** an image shown inside the chat: used for the before/after preview */
    data class Img(override val id: Long, val path: String, val caption: String) : Msg

    /** a slider the user drags, with its own confirm buttons */
    data class Slider(
        override val id: Long,
        val text: String,
        val min: Int,
        val max: Int,
        val initial: Int,
        val action: String,
        val done: Boolean = false,
        val chosen: Int = -1
    ) : Msg

    data class Ask(
        override val id: Long,
        val text: String,
        val present: Present,
        val options: List<Opt>,
        val action: String,
        val answered: String? = null,
        val answerLabel: String? = null,
        val undoable: Boolean = false
    ) : Msg
}

/**
 * One page through the filter, before and after, shown only to approve the run over the whole file.
 * It is not a chat bubble: nothing else in the chat ever shows a page.
 */
data class PreviewAsk(
    val filterId: String,
    val filterName: String,
    val pageNo: Int,
    val pages: Int,
    val beforePath: String,
    val afterPath: String,
    val changedPct: Float,
    /** one line before a big run when space is tight; null when there is room */
    val spaceNote: String? = null
)

/**
 * After a run there is one thing left to offer: try the other filter. There is no "where does it go"
 * question any more - the app takes a file and gives a file, and the original is never written.
 */
internal fun backOption(): List<Opt> = listOf(
    Opt("back", "↩ تجربة فلتر آخر", "الملف اللي عملته هيفضل في الشات")
)

data class UiState(
    val messages: List<Msg> = emptyList(),
    val doc: DocRef? = null,
    val busy: String? = null,
    val viewerPath: String? = null,
    val savePending: String? = null,
    val preview: PreviewAsk? = null,
    /** معاينة التبييض: بتتعرض جوه المستعرض مش في الشات */
    val whiten: WhitenAsk? = null,
    /** قايمة الفلاتر مفتوحة جوه المستعرض */
    val filters: Boolean = false
)

/** صفحة واحدة قبل/بعد والأرقام المقيسة، وعدد الصفحات المصوّرة اللي هتتبيّض */
data class WhitenAsk(
    val level: String,
    val beforePath: String,
    val afterPath: String,
    val removedPct: Float,
    val inkPct: Float,
    val pages: Int,
    /** ملوّن: بيحافظ على ألوان الصفحة بدل ما يحوّلها رمادي */
    val colorful: Boolean = false,
    /** متوسط تغيّر التشبّع بالنسبة المئوية (للملوّن) */
    val satDelta: Float = 0f
)

fun Msg.toJson(): JSONObject = when (this) {
    is Msg.User -> JSONObject().put("t", "u").put("id", id).put("text", text)
    is Msg.Bot -> JSONObject().put("t", "b").put("id", id).put("text", text).put("sys", sys)
    is Msg.FileMsg -> JSONObject().put("t", "f").put("id", id).put("caption", caption)
        .put("out", isOutput).put("rm", removed).put("dl", isDownload).put("sum", summary)
        .put("doc", JSONObject().put("id", doc.id).put("name", doc.name).put("path", doc.path)
            .put("pages", doc.pages).put("size", doc.size).put("fp", doc.fingerprint)
            .put("uri", doc.uri))
    is Msg.Voice -> JSONObject().put("t", "v").put("id", id).put("path", path).put("ms", ms)
        .put("amps", org.json.JSONArray(amps))
    is Msg.Typing -> JSONObject().put("t", "ty").put("id", id)
    is Msg.Dl -> JSONObject().put("t", "dl").put("id", id).put("job", jobId).put("name", name)
        .put("url", url).put("done", done).put("total", total).put("state", state)
    is Msg.Img -> JSONObject().put("t", "i").put("id", id).put("path", path).put("caption", caption)
    is Msg.Slider -> JSONObject().put("t", "sl").put("id", id).put("text", text)
        .put("min", min).put("max", max).put("initial", initial).put("action", action)
        .put("done", done).put("chosen", chosen)
    is Msg.Ask -> JSONObject().put("t", "a").put("id", id).put("text", text)
        .put("present", present.name).put("action", action)
        .put("answered", answered).put("answerLabel", answerLabel)
        .put("opts", JSONArray().apply {
            options.forEach { o ->
                put(JSONObject().put("id", o.id).put("label", o.label).put("desc", o.desc))
            }
        })
}

fun msgFromJson(o: JSONObject): Msg? = try {
    when (o.getString("t")) {
        "u" -> Msg.User(o.getLong("id"), o.getString("text"))
        "b" -> Msg.Bot(o.getLong("id"), o.getString("text"), o.optBoolean("sys"))
        "v" -> {
            val arr = o.optJSONArray("amps")
            val amps = if (arr == null) emptyList()
            else (0 until arr.length()).map { arr.optInt(it, 0) }
            Msg.Voice(o.getLong("id"), o.getString("path"), o.optLong("ms", 0L), amps)
        }
        "f" -> {
            val d = o.getJSONObject("doc")
            Msg.FileMsg(
                o.getLong("id"),
                DocRef(d.getString("id"), d.getString("name"), d.getString("path"),
                    d.getInt("pages"), d.getLong("size"), d.getString("fp")),
                o.getString("caption"), o.getBoolean("out"), o.optBoolean("dl", false),
                o.optString("sum", ""), o.optBoolean("rm", false)
            )
        }
        "ty" -> Msg.Typing(o.getLong("id"))
        "dl" -> Msg.Dl(o.getLong("id"), o.getString("job"), o.getString("name"), o.getString("url"),
            o.getLong("done"), o.getLong("total"), o.getString("state"))
        "i" -> Msg.Img(o.getLong("id"), o.getString("path"), o.getString("caption"))
        "sl" -> Msg.Slider(o.getLong("id"), o.getString("text"), o.getInt("min"), o.getInt("max"),
            o.getInt("initial"), o.getString("action"), o.getBoolean("done"), o.getInt("chosen"))
        "a" -> {
            val arr = o.getJSONArray("opts")
            val opts = (0 until arr.length()).map { i ->
                val x = arr.getJSONObject(i)
                Opt(x.getString("id"), x.getString("label"), if (x.isNull("desc")) null else x.getString("desc"))
            }
            Msg.Ask(
                o.getLong("id"), o.getString("text"), Present.valueOf(o.getString("present")), opts,
                o.getString("action"),
                if (o.isNull("answered")) null else o.getString("answered"),
                if (o.isNull("answerLabel")) null else o.getString("answerLabel")
            )
        }
        else -> null
    }
} catch (e: Exception) {
    null
}

/** The same message under another id: used to guarantee unique list keys after a restore. */
fun Msg.withId(newId: Long): Msg = when (this) {
    is Msg.User -> copy(id = newId)
    is Msg.Bot -> copy(id = newId)
    is Msg.FileMsg -> copy(id = newId)
    is Msg.Dl -> copy(id = newId)
    is Msg.Voice -> copy(id = newId)
    is Msg.Typing -> copy(id = newId)
    is Msg.Img -> copy(id = newId)
    is Msg.Slider -> copy(id = newId)
    is Msg.Ask -> copy(id = newId)
}

fun bytes(n: Long): String = when {
    n >= 1024L * 1024L -> String.format("%.1f ميجا", n / 1048576.0)
    n >= 1024L -> String.format("%.0f كيلو", n / 1024.0)
    else -> "$n بايت"
}
