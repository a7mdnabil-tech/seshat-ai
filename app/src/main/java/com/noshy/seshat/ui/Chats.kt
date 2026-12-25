package com.noshy.seshat.ui

import android.content.Context
import androidx.core.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** One conversation: its own messages, its own document, its own place in a group. */
data class ChatSession(
    val id: String,
    val title: String,
    val groupId: String?,
    val created: Long,
    val updated: Long,
    val messages: List<Msg> = emptyList(),
    val doc: DocRef? = null,
    /** the model named it once: a manual rename or move is never overridden afterwards */
    val autoNamed: Boolean = false,
    /** ترتيب الشات جوه جروبه */
    val order: Int = 0
)

/** A folder of conversations. */
data class ChatGroup(
    val id: String,
    val name: String,
    /** الجروب الأب: null يعني في الجذر */
    val parentGroupId: String? = null,
    /** الترتيب بين إخوته */
    val order: Int = 0
)

/** A file the app made, with the conversation and the folder it came from. */
data class FileItem(
    val path: String,
    val name: String,
    val size: Long,
    val chat: String,
    val groupId: String?,
    val exists: Boolean,
    /** when the app wrote it, for the date under the name */
    val modified: Long = 0L
)

data class ChatsState(
    val sessions: List<ChatSession> = emptyList(),
    val groups: List<ChatGroup> = emptyList(),
    val currentId: String = ""
) {
    fun current(): ChatSession? = sessions.firstOrNull { it.id == currentId }
    fun newestFirst(): List<ChatSession> = sessions.sortedByDescending { it.updated }
    fun inGroup(g: String?): List<ChatSession> = newestFirst().filter { it.groupId == g }

    /** الجروبات المباشرة تحت جروب (أو في الجذر لو [parent] فاضي) */
    fun childrenOf(parent: String?): List<ChatGroup> =
        groups.filter { it.parentGroupId == parent }.sortedBy { it.order }

    fun groupById(id: String?): ChatGroup? = groups.firstOrNull { it.id == id }

    /** عمق الجروب: الجذر = 0 */
    fun depthOf(g: ChatGroup): Int {
        var d = 0
        var cur = g
        val seen = HashSet<String>()
        while (true) {
            val parent = cur.parentGroupId ?: return d
            if (!seen.add(cur.id)) return d
            cur = groupById(parent) ?: return d
            d++
            if (d > 12) return d
        }
    }

    /** هل [candidate] جوه [ancestor] (أو هو نفسه)؟ */
    fun isInside(candidate: String?, ancestor: String): Boolean {
        var cur = candidate
        val seen = HashSet<String>()
        while (cur != null) {
            if (cur == ancestor) return true
            if (!seen.add(cur)) return false
            cur = groupById(cur)?.parentGroupId
        }
        return false
    }

    /** المسار من الجذر للجروب: للـbreadcrumb */
    fun pathTo(id: String?): List<ChatGroup> {
        val out = ArrayList<ChatGroup>()
        var cur = groupById(id)
        val seen = HashSet<String>()
        while (cur != null && seen.add(cur.id)) {
            out.add(0, cur)
            cur = groupById(cur.parentGroupId)
        }
        return out
    }
}

/**
 * All conversations on the device, in one file. Messages are the same JSON the chat already knows,
 * so a restored conversation is the same conversation: its document, its results, its questions.
 */
object Chats {

    private const val FILE = "chats.json"
    private const val SCHEMA = 1
    const val DEFAULT_TITLE = "شات جديد"

    private fun file(ctx: Context): File = File(ctx.filesDir, FILE)

    fun newSession(title: String = DEFAULT_TITLE, groupId: String? = null): ChatSession {
        val now = System.currentTimeMillis()
        return ChatSession(
            id = UUID.randomUUID().toString().replace("-", "").take(10),
            title = title,
            groupId = groupId,
            created = now,
            updated = now
        )
    }

    fun newGroup(name: String): ChatGroup =
        ChatGroup(UUID.randomUUID().toString().replace("-", "").take(10), name)

    fun load(ctx: Context): ChatsState {
        val raw = try {
            val f = file(ctx)
            if (f.exists()) f.readText() else null
        } catch (e: Throwable) { null } ?: return ChatsState()
        return try {
            val root = JSONObject(raw)
            if (root.optInt("schema", 0) > SCHEMA) return ChatsState()
            val groups = ArrayList<ChatGroup>()
            val ga = root.optJSONArray("groups") ?: JSONArray()
            for (i in 0 until ga.length()) {
                val o = ga.getJSONObject(i)
                groups.add(
                    ChatGroup(
                        id = o.getString("id"),
                        name = o.getString("name"),
                        parentGroupId = if (o.isNull("parent")) null else o.optString("parent", null),
                        order = o.optInt("order", i)
                    )
                )
            }
            val sessions = ArrayList<ChatSession>()
            val sa = root.optJSONArray("sessions") ?: JSONArray()
            for (i in 0 until sa.length()) {
                val o = sa.getJSONObject(i)
                val msgs = ArrayList<Msg>()
                val ma = o.optJSONArray("msgs") ?: JSONArray()
                for (k in 0 until ma.length()) msgFromJson(ma.getJSONObject(k))?.let { msgs.add(it) }
                val doc = o.optJSONObject("doc")?.let {
                    DocRef(it.getString("id"), it.getString("name"), it.getString("path"),
                        it.getInt("pages"), it.getLong("size"), it.getString("fp"),
                        if (it.isNull("uri")) null else it.optString("uri", null))
                }
                sessions.add(
                    ChatSession(
                        id = o.getString("id"),
                        title = o.optString("title", DEFAULT_TITLE),
                        groupId = if (o.isNull("group")) null else o.optString("group", null),
                        created = o.optLong("created", 0L),
                        updated = o.optLong("updated", 0L),
                        messages = msgs,
                        doc = doc,
                        autoNamed = o.optBoolean("autoNamed", false),
                        order = o.optInt("order", i)
                    )
                )
            }
            ChatsState(sessions, groups, root.optString("current", ""))
        } catch (e: Throwable) {
            ChatsState()
        }
    }

    fun save(ctx: Context, s: ChatsState) {
        val root = JSONObject().put("schema", SCHEMA).put("current", s.currentId)
        root.put("groups", JSONArray().apply {
            s.groups.forEach { g ->
                put(JSONObject().put("id", g.id).put("name", g.name)
                    .put("parent", g.parentGroupId ?: JSONObject.NULL)
                    .put("order", g.order))
            }
        })
        root.put("sessions", JSONArray().apply {
            s.sessions.forEach { c ->
                put(JSONObject().apply {
                    put("id", c.id)
                    put("title", c.title)
                    put("group", c.groupId ?: JSONObject.NULL)
                    put("created", c.created)
                    put("order", c.order)
                    put("updated", c.updated)
                    put("msgs", JSONArray().apply { c.messages.takeLast(200).forEach { put(it.toJson()) } })
                    put("autoNamed", c.autoNamed)
                    c.doc?.let { d ->
                        put("doc", JSONObject().put("id", d.id).put("name", d.name).put("path", d.path)
                            .put("pages", d.pages).put("size", d.size).put("fp", d.fingerprint)
                            .put("uri", d.uri ?: JSONObject.NULL))
                    }
                })
            }
        })
        val f = file(ctx)
        val atomic = AtomicFile(f)
        var out: java.io.FileOutputStream? = null
        try {
            out = atomic.startWrite()
            out.write(root.toString().toByteArray(Charsets.UTF_8))
            out.flush()
            out.fd.sync()
            atomic.finishWrite(out)
        } catch (e: Throwable) {
            Diag.log("chats.save.fail", "msg" to e.message)
            if (out != null) try { atomic.failWrite(out) } catch (_: Throwable) { }
        }
    }

    /** The one-file chat of older builds becomes the first conversation instead of being lost. */
    fun migrateOldChat(ctx: Context, oldJson: String?): ChatSession? {
        if (oldJson.isNullOrBlank()) return null
        return try {
            val root = JSONObject(oldJson)
            val msgs = ArrayList<Msg>()
            val arr = root.optJSONArray("messages") ?: JSONArray()
            for (i in 0 until arr.length()) msgFromJson(arr.getJSONObject(i))?.let { msgs.add(it) }
            val doc = root.optJSONObject("doc")?.let {
                DocRef(it.getString("id"), it.getString("name"), it.getString("path"),
                    it.getInt("pages"), it.getLong("size"), it.getString("fp"),
                    if (it.isNull("uri")) null else it.optString("uri", null))
            }
            if (msgs.isEmpty()) return null
            val s = newSession(title = doc?.let { stem(it.name) } ?: "شات قديم")
            s.copy(messages = msgs, doc = doc)
        } catch (e: Throwable) { null }
    }

    /** A file name without its extension: the conversation takes the name of what it worked on. */
    fun stem(name: String): String =
        name.substringAfterLast('/').substringAfterLast('\\')
            .removeSuffix(".pdf").removeSuffix(".PDF").trim().ifBlank { DEFAULT_TITLE }
}
