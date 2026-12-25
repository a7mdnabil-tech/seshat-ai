package com.noshy.seshat.ui

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** The download list, small enough to live in one file: what to fetch, how far it got, how to resume. */
object DlStore {

    private fun file(ctx: Context): File = File(ctx.filesDir, "downloads.json")

    fun load(ctx: Context): List<DlJob> {
        val raw = try {
            val f = file(ctx)
            if (f.exists()) f.readText() else null
        } catch (e: Throwable) { null } ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                DlJob(
                    id = o.getString("id"),
                    url = o.getString("url"),
                    name = o.optString("name", "ملف"),
                    partPath = o.getString("part"),
                    total = o.optLong("total", -1L),
                    done = o.optLong("done", 0L),
                    etag = if (o.isNull("etag")) null else o.optString("etag", null),
                    lastMod = if (o.isNull("lm")) null else o.optString("lm", null),
                    state = o.optString("state", "paused"),
                    error = if (o.isNull("err")) null else o.optString("err", null)
                )
            }
        } catch (e: Throwable) { emptyList() }
    }

    fun save(ctx: Context, jobs: List<DlJob>) {
        val arr = JSONArray()
        jobs.forEach { j ->
            arr.put(JSONObject().apply {
                put("id", j.id); put("url", j.url); put("name", j.name); put("part", j.partPath)
                put("total", j.total); put("done", j.done)
                put("etag", j.etag ?: JSONObject.NULL); put("lm", j.lastMod ?: JSONObject.NULL)
                put("state", j.state); put("err", j.error ?: JSONObject.NULL)
            })
        }
        try { file(ctx).writeText(arr.toString()) } catch (_: Throwable) { }
    }

    fun get(ctx: Context, id: String): DlJob? = load(ctx).firstOrNull { it.id == id }

    fun upsert(ctx: Context, job: DlJob) {
        val all = load(ctx).toMutableList()
        val i = all.indexOfFirst { it.id == job.id }
        if (i >= 0) all[i] = job else all.add(job)
        save(ctx, all)
    }

    fun remove(ctx: Context, id: String) {
        save(ctx, load(ctx).filterNot { it.id == id })
    }
}
