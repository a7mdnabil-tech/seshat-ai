package com.noshy.seshat.ui

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import java.io.File
import java.io.RandomAccessFile

/**
 * المايك: تسجيل PCM وتحويله WAV وقت الحفظ.
 *
 * WAV هو الصيغة اللي الموديلات بتفهمها من غير أي تفسير: مفيش container ولا codec يختلف من جهاز
 * لجهاز، وده اللي كان بيخلي التسجيل يوصل ويترد بـ«مش قادر أسمع». والقراءة من الـPCM نفسه بتدّي
 * الموجة عيّنات حقيقية.
 */
object Mic {

    private const val RATE = 16000
    private const val CHANNELS = AudioFormat.CHANNEL_IN_MONO
    private const val ENCODING = AudioFormat.ENCODING_PCM_16BIT

    private var record: AudioRecord? = null
    private var thread: Thread? = null
    private var target: File? = null
    private var pcmFile: File? = null
    private var startedAt = 0L
    @Volatile private var running = false
    /** عيّنة كل ~٥٠ مللي: منها بتترسم الموجة */
    private val amps = ArrayList<Int>()

    val active: Boolean get() = running

    fun seconds(): Int = if (!running) 0 else ((System.currentTimeMillis() - startedAt) / 1000).toInt()

    fun mime(): String = "audio/wav"

    fun amplitudes(): List<Int> = ArrayList(amps)

    fun durationMs(): Long = if (startedAt == 0L) 0L else System.currentTimeMillis() - startedAt

    /** بتتنادى من الواجهة كل نبضة — العيّنات بتتاخد من ثريد التسجيل نفسه */
    fun sample() { /* العيّنات بتتاخد في ثريد التسجيل */ }

    @SuppressLint("MissingPermission")
    fun start(ctx: Context, dir: File): Boolean {
        if (running) return true
        dir.mkdirs()
        val stamp = System.currentTimeMillis()
        val wav = File(dir, "voice-$stamp.wav")
        val pcm = File(dir, "voice-$stamp.pcm")
        val minBuf = AudioRecord.getMinBufferSize(RATE, CHANNELS, ENCODING)
        val bufSize = if (minBuf > 0) maxOf(minBuf, RATE) else RATE
        return try {
            val r = AudioRecord(MediaRecorder.AudioSource.MIC, RATE, CHANNELS, ENCODING, bufSize * 2)
            if (r.state != AudioRecord.STATE_INITIALIZED) {
                Diag.log("mic.start.fail", "why" to "not initialized")
                r.release()
                return false
            }
            amps.clear()
            r.startRecording()
            record = r
            target = wav
            pcmFile = pcm
            startedAt = System.currentTimeMillis()
            running = true
            thread = Thread {
                val buf = ShortArray(bufSize)
                try {
                    pcm.outputStream().use { out ->
                        while (running) {
                            val n = r.read(buf, 0, buf.size)
                            if (n <= 0) continue
                            var peak = 0
                            val bytes = ByteArray(n * 2)
                            for (i in 0 until n) {
                                val v = buf[i]
                                if (kotlin.math.abs(v.toInt()) > peak) peak = kotlin.math.abs(v.toInt())
                                bytes[i * 2] = (v.toInt() and 0xff).toByte()
                                bytes[i * 2 + 1] = ((v.toInt() shr 8) and 0xff).toByte()
                            }
                            out.write(bytes)
                            synchronized(amps) { amps.add(peak) }
                        }
                    }
                } catch (e: Throwable) {
                    Diag.log("mic.thread.fail", "type" to e.javaClass.simpleName)
                }
            }.also { it.start() }
            Diag.log("mic.start", "mime" to mime(), "rate" to RATE)
            true
        } catch (e: Throwable) {
            Diag.log("mic.start.fail", "type" to e.javaClass.simpleName, "msg" to e.message)
            try { record?.release() } catch (_: Throwable) { }
            record = null
            running = false
            false
        }
    }

    /** بيوقف ويحوّل الـPCM لـWAV ويرجّع الملف، أو null لو مفيش صوت */
    fun stop(): File? {
        if (!running) return null
        running = false
        val ms = durationMs()
        try { record?.stop() } catch (_: Throwable) { }
        try { record?.release() } catch (_: Throwable) { }
        record = null
        try { thread?.join(600) } catch (_: Throwable) { }
        thread = null
        val pcm = pcmFile
        val wav = target
        pcmFile = null
        target = null
        if (pcm == null || wav == null || !pcm.exists()) return null
        val ok = toWav(pcm, wav)
        try { pcm.delete() } catch (_: Throwable) { }
        val bytes = if (ok) wav.length() else 0L
        Diag.log("mic.stop", "bytes" to bytes, "ms" to ms, "samples" to amps.size)
        return if (ok && bytes > 2000) wav else { try { wav.delete() } catch (_: Throwable) { }; null }
    }

    fun cancel() {
        running = false
        try { record?.stop() } catch (_: Throwable) { }
        try { record?.release() } catch (_: Throwable) { }
        record = null
        try { thread?.join(400) } catch (_: Throwable) { }
        thread = null
        pcmFile?.delete()
        target?.delete()
        pcmFile = null
        target = null
        synchronized(amps) { amps.clear() }
        Diag.log("mic.cancel")
    }

    /** رأس WAV قياسي 44 بايت على بيانات PCM 16-bit mono */
    private fun toWav(pcm: File, wav: File): Boolean = try {
        val dataLen = pcm.length().toInt()
        RandomAccessFile(wav, "rw").use { out ->
            out.setLength(0)
            val byteRate = RATE * 2
            val header = ByteArray(44)
            fun putAscii(offset: Int, s: String) {
                for (i in s.indices) header[offset + i] = s[i].code.toByte()
            }
            fun putInt(offset: Int, v: Int) {
                header[offset] = (v and 0xff).toByte()
                header[offset + 1] = ((v shr 8) and 0xff).toByte()
                header[offset + 2] = ((v shr 16) and 0xff).toByte()
                header[offset + 3] = ((v shr 24) and 0xff).toByte()
            }
            fun putShort(offset: Int, v: Int) {
                header[offset] = (v and 0xff).toByte()
                header[offset + 1] = ((v shr 8) and 0xff).toByte()
            }
            putAscii(0, "RIFF"); putInt(4, 36 + dataLen); putAscii(8, "WAVE")
            putAscii(12, "fmt "); putInt(16, 16); putShort(20, 1); putShort(22, 1)
            putInt(24, RATE); putInt(28, byteRate); putShort(32, 2); putShort(34, 16)
            putAscii(36, "data"); putInt(40, dataLen)
            out.write(header)
            pcm.inputStream().use { inp ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = inp.read(buf)
                    if (n <= 0) break
                    out.write(buf, 0, n)
                }
            }
            out.fd.sync()
        }
        true
    } catch (e: Throwable) {
        Diag.log("mic.wav.fail", "type" to e.javaClass.simpleName)
        false
    }
}
