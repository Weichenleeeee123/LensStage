package com.lensstage.app.platform

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.coroutineContext
import kotlin.math.sqrt

internal const val VOICE_SAMPLE_RATE = 16_000

/** Encodes raw 16-bit mono PCM bytes into a standard 44-byte RIFF/WAVE payload. */
internal fun encodeWav(pcm16Mono: ByteArray, sampleRate: Int = VOICE_SAMPLE_RATE): ByteArray {
    val channels = 1
    val bitsPerSample = 16
    val byteRate = sampleRate * channels * (bitsPerSample / 8)
    val blockAlign = channels * (bitsPerSample / 8)
    val dataSize = pcm16Mono.size
    val riffSize = 36 + dataSize
    val out = ByteArray(44 + dataSize)

    fun ascii(offset: Int, value: String) {
        for (i in value.indices) out[offset + i] = value[i].code.toByte()
    }
    fun intLe(offset: Int, value: Int) {
        out[offset] = (value and 0xFF).toByte()
        out[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        out[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        out[offset + 3] = ((value ushr 24) and 0xFF).toByte()
    }
    fun shortLe(offset: Int, value: Int) {
        out[offset] = (value and 0xFF).toByte()
        out[offset + 1] = ((value ushr 8) and 0xFF).toByte()
    }

    ascii(0, "RIFF")
    intLe(4, riffSize)
    ascii(8, "WAVE")
    ascii(12, "fmt ")
    intLe(16, 16)
    shortLe(20, 1) // PCM
    shortLe(22, channels)
    intLe(24, sampleRate)
    intLe(28, byteRate)
    shortLe(32, blockAlign)
    shortLe(34, bitsPerSample)
    ascii(36, "data")
    intLe(40, dataSize)
    pcm16Mono.copyInto(out, 44)
    return out
}

/** Normalized RMS loudness in [0f, 1f] for 16-bit PCM samples. */
internal fun computeRms(samples: ShortArray, count: Int): Float {
    if (count <= 0) return 0f
    var sumSq = 0.0
    for (i in 0 until count) {
        val norm = samples[i] / 32768.0
        sumSq += norm * norm
    }
    return sqrt(sumSq / count).toFloat().coerceIn(0f, 1f)
}

internal class PcmAudioRecorder {
    private val stopRequested = AtomicBoolean(false)

    fun requestStop() {
        stopRequested.set(true)
    }

    @SuppressLint("MissingPermission")
    suspend fun record(
        maxDurationMs: Long = 15_000L,
        silenceAutoStopMs: Long = 1_800L,
        onProgress: (elapsedSec: Float, level: Float) -> Unit = { _, _ -> },
    ): ByteArray = withContext(Dispatchers.IO) {
        stopRequested.set(false)
        val minBytes = AudioRecord.getMinBufferSize(
            VOICE_SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(3200)
        val recorder = openRecorder(minBytes * 2)
            ?: throw IllegalStateException("无法初始化设备麦克风")
        val pcm = ByteArrayOutputStream()
        val shortBuf = ShortArray((minBytes / 2).coerceAtLeast(800))
        val byteBuf = ByteArray(shortBuf.size * 2)
        val startedMs = SystemClock.elapsedRealtime()
        var lastSpeechMs = startedMs
        var speechSeen = false
        var lastUiMs = 0L

        try {
            recorder.startRecording()
            if (recorder.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                throw IllegalStateException("麦克风启动失败")
            }
            while (!stopRequested.get()) {
                coroutineContext.ensureActive()
                val readSamples = recorder.read(shortBuf, 0, shortBuf.size)
                if (readSamples < 0) throw IllegalStateException("麦克风读取失败")
                val now = SystemClock.elapsedRealtime()
                val elapsedMs = now - startedMs
                if (readSamples > 0) {
                    for (i in 0 until readSamples) {
                        val s = shortBuf[i].toInt()
                        byteBuf[i * 2] = (s and 0xFF).toByte()
                        byteBuf[i * 2 + 1] = ((s ushr 8) and 0xFF).toByte()
                    }
                    pcm.write(byteBuf, 0, readSamples * 2)
                    val rms = computeRms(shortBuf, readSamples)
                    if (rms >= 0.015f) {
                        speechSeen = true
                        lastSpeechMs = now
                    }
                    if (now - lastUiMs >= 180L) {
                        lastUiMs = now
                        onProgress(elapsedMs / 1000f, rms)
                    }
                    if (speechSeen && elapsedMs >= 900L && now - lastSpeechMs >= silenceAutoStopMs) {
                        break
                    }
                }
                if (elapsedMs >= maxDurationMs) break
            }
        } finally {
            runCatching { recorder.stop() }
            runCatching { recorder.release() }
        }
        encodeWav(pcm.toByteArray(), VOICE_SAMPLE_RATE)
    }

    @SuppressLint("MissingPermission")
    private fun openRecorder(bufferBytes: Int): AudioRecord? {
        for (source in intArrayOf(MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC)) {
            val candidate = runCatching {
                AudioRecord(source, VOICE_SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufferBytes)
            }.getOrNull()
            if (candidate != null && candidate.state == AudioRecord.STATE_INITIALIZED) return candidate
            runCatching { candidate?.release() }
        }
        return null
    }
}
