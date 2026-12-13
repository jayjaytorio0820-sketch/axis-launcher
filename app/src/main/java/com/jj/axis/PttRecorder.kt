package com.jj.axis

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Records your voice from the moment you press until you let go (nothing is lost at the start),
 * then hands back a small WAV for Gemini to understand.
 */
class PttRecorder(private val onLevel: (Float) -> Unit) {
    private val rate = 16000
    private var rec: AudioRecord? = null
    private var thread: Thread? = null
    @Volatile private var running = false
    private val pcm = ByteArrayOutputStream()
    @Volatile var peak = 0
        private set
    var startedAt = 0L
        private set

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (min <= 0) return false
        val r = try {
            AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, min * 4)
        } catch (e: Exception) { return false }
        if (r.state != AudioRecord.STATE_INITIALIZED) { r.release(); return false }
        rec = r; pcm.reset(); peak = 0
        running = true
        startedAt = System.currentTimeMillis()
        r.startRecording()
        thread = Thread {
            val buf = ShortArray(min / 2)
            val bb = ByteBuffer.allocate(buf.size * 2).order(ByteOrder.LITTLE_ENDIAN)
            while (running) {
                val n = r.read(buf, 0, buf.size)
                if (n <= 0) continue
                bb.clear()
                var sum = 0.0
                for (i in 0 until n) {
                    val v = buf[i].toInt()
                    if (abs(v) > peak) peak = abs(v)
                    sum += v * v.toDouble()
                    bb.putShort(buf[i])
                }
                synchronized(pcm) { pcm.write(bb.array(), 0, n * 2) }
                onLevel((sqrt(sum / n) / 3000.0).toFloat().coerceIn(0f, 1f))
                if (pcm.size() > rate * 2 * 45) running = false   // 45 s max
            }
        }.also { it.start() }
        return true
    }

    /** Stops and returns WAV bytes (or null if nothing useful was recorded). */
    fun stop(): ByteArray? {
        running = false
        try { thread?.join(400) } catch (_: Exception) {}
        try { rec?.stop() } catch (_: Exception) {}
        rec?.release(); rec = null
        val data = synchronized(pcm) { pcm.toByteArray() }
        if (data.size < rate * 2 * 3 / 10) return null    // shorter than 0.3 s
        return wav(data)
    }

    fun cancel() { running = false; try { rec?.stop() } catch (_: Exception) {}; rec?.release(); rec = null }

    private fun wav(pcmData: ByteArray): ByteArray {
        val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        h.put("RIFF".toByteArray()); h.putInt(36 + pcmData.size); h.put("WAVE".toByteArray())
        h.put("fmt ".toByteArray()); h.putInt(16); h.putShort(1); h.putShort(1); h.putInt(rate); h.putInt(rate * 2); h.putShort(2); h.putShort(16)
        h.put("data".toByteArray()); h.putInt(pcmData.size)
        return h.array() + pcmData
    }
}
