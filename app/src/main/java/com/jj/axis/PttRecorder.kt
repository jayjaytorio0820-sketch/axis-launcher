package com.jj.axis

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.io.File

/**
 * Records your voice from the moment you press until you let go, as small compressed AAC
 * (~3 KB per second, about 10x smaller than WAV) so it uploads fast even on weak data.
 */
class PttRecorder(private val ctx: Context, private val onLevel: (Float) -> Unit) {
    private var rec: MediaRecorder? = null
    private val file = File(ctx.cacheDir, "axis_ptt.aac")
    private val handler = Handler(Looper.getMainLooper())
    @Volatile var peak = 0
        private set
    var startedAt = 0L
        private set
    val mime = "audio/aac"

    private val poll = object : Runnable {
        override fun run() {
            val r = rec ?: return
            val amp = try { r.maxAmplitude } catch (e: Exception) { 0 }
            if (amp > peak) peak = amp
            onLevel((amp / 12000f).coerceIn(0f, 1f))
            handler.postDelayed(this, 70)
        }
    }

    fun start(): Boolean {
        return try {
            file.delete()
            @Suppress("DEPRECATION")
            val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(ctx) else MediaRecorder()
            // VOICE_COMMUNICATION turns on echo cancellation + noise suppression on most phones
            r.setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
            r.setOutputFormat(MediaRecorder.OutputFormat.AAC_ADTS)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioChannels(1)
            r.setAudioSamplingRate(16000)
            r.setAudioEncodingBitRate(24000)
            r.setMaxDuration(45_000)
            r.setOutputFile(file.absolutePath)
            r.prepare()
            r.start()
            rec = r; peak = 0
            startedAt = System.currentTimeMillis()
            handler.postDelayed(poll, 70)
            true
        } catch (e: Exception) {
            try { rec?.release() } catch (_: Exception) {}
            rec = null
            false
        }
    }

    /** Stops and returns the AAC bytes (or null if too short / nothing recorded). */
    fun stop(): ByteArray? {
        handler.removeCallbacks(poll)
        val r = rec ?: return null
        rec = null
        val longEnough = System.currentTimeMillis() - startedAt >= 350
        try { r.stop() } catch (e: Exception) { r.release(); return null }
        r.release()
        if (!longEnough || !file.exists() || file.length() < 600) return null
        return file.readBytes()
    }

    fun cancel() {
        handler.removeCallbacks(poll)
        try { rec?.stop() } catch (_: Exception) {}
        try { rec?.release() } catch (_: Exception) {}
        rec = null
    }
}
