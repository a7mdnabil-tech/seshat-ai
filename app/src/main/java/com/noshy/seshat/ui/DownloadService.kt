package com.noshy.seshat.ui

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * A download that keeps going while the app is in the background.
 *
 * A foreground service, not WorkManager: the download must keep its socket open while the user is in
 * another app, and it must not be deferred by the system's job rules. The byte count, the ETag and
 * the part file are on disk, so a killed process resumes instead of starting over.
 */
class DownloadService : Service() {

    companion object {
        private const val CHANNEL = "downloads"
        private const val NOTIF = 4101

        /** what the chat watches: the list as the service sees it */
        val live = MutableStateFlow<List<DlJob>>(emptyList())

        /** set by the stop button; the running download reads it between chunks */
        private val stopFlags = ConcurrentHashMap<String, Boolean>()

        fun start(ctx: Context, id: String) {
            stopFlags.remove(id)
            val i = Intent(ctx, DownloadService::class.java).putExtra("id", id)
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        }

        fun stop(ctx: Context, id: String) {
            stopFlags[id] = true
            ctx.stopService(Intent(ctx, DownloadService::class.java))
        }

        fun isStopped(id: String): Boolean = stopFlags[id] == true
    }

    private fun channel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL, "التحميلات", NotificationManager.IMPORTANCE_LOW)
                )
            }
        }
    }

    private fun note(name: String, done: Long, total: Long): Notification {
        val mb = { b: Long -> String.format(java.util.Locale.US, "%.1f", b / (1024.0 * 1024.0)) }
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("بنزّل ${name}")
            .setContentText(if (total > 0) "${mb(done)} من ${mb(total)} ميجا" else "${mb(done)} ميجا")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val id = intent?.getStringExtra("id")
        if (id == null) { stopSelf(); return START_NOT_STICKY }
        val job = DlStore.get(this, id)
        if (job == null) { stopSelf(); return START_NOT_STICKY }
        channel()
        startForeground(NOTIF, note(job.name, job.done, job.total))
        Thread({
            var cur = job.copy(state = "running", error = null)
            DlStore.upsert(this, cur)
            val finished = Downloader.download(cur,
                onProgress = { d, t ->
                    cur = cur.copy(done = d, total = t)
                    DlStore.upsert(this, cur)
                    live.value = DlStore.load(this)
                    try {
                        getSystemService(NotificationManager::class.java)
                            .notify(NOTIF, note(cur.name, d, t))
                    } catch (_: Throwable) { }
                },
                stopped = { isStopped(id) }
            )
            val settled = if (finished.finished) land(finished) else finished
            DlStore.upsert(this, settled)
            live.value = DlStore.load(this)
            stopForegroundCompat()
            stopSelf()
        }, "seshat-download-$id").start()
        return START_NOT_STICKY
    }

    /** The finished file leaves the part name and lands in the app's files, as it arrived. */
    private fun land(job: DlJob): DlJob {
        return try {
            val part = File(job.partPath)
            if (!part.exists()) return job.copy(state = "failed", error = "gone")
            val dir = File(filesDir, "downloads").apply { mkdirs() }
            var target = File(dir, safeName(job.name))
            var i = 2
            while (target.exists()) {
                target = File(dir, "${safeName(job.name).substringBeforeLast('.')}-$i${ext(job.name)}")
                i++
            }
            if (!part.renameTo(target)) { part.copyTo(target, overwrite = true); part.delete() }
            job.copy(partPath = target.absolutePath, state = "done", done = target.length(),
                total = if (job.total > 0) job.total else target.length())
        } catch (e: Throwable) {
            job.copy(state = "failed", error = "save")
        }
    }

    private fun ext(name: String): String = name.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" }

    private fun safeName(name: String): String =
        name.substringAfterLast('/').substringAfterLast('\\')
            .filter { !it.isISOControl() }
            .replace(Regex("[\\\\/:*?\"<>|]"), "-")
            .trim().take(80).ifBlank { "ملف.pdf" }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE)
        else @Suppress("DEPRECATION") stopForeground(true)
    }
}
