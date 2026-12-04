package com.lensstage.app.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.SoundPool
import android.net.Uri
import android.util.Log
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.ObjectAudioComponent
import com.pico.spatial.core.ecs.resource.AudioResource
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

enum class SoundCue(val fileName: String) {
    SHUTTER("shutter.wav"),
    DROP_IN("drop_in.wav"),
    REC_START("rec_start.wav"),
    REC_STOP("rec_stop.wav"),
    BUILD_RISE("build_rise.wav"),
    BUILD_LAND("build_land.wav"),
    PROP_SETTLE("prop_settle.wav")
}

/** Pure-Kotlin zero-dependency DSP synthesizer generating 16-bit mono 22050 Hz RIFF WAV clips. */
internal object SoundSynth {
    const val SAMPLE_RATE = 22050

    fun synthesize(cue: SoundCue): ByteArray {
        val pcm = when (cue) {
            SoundCue.SHUTTER -> synthShutter()
            SoundCue.DROP_IN -> synthDropIn()
            SoundCue.REC_START -> synthPip(880.0, 1174.66)
            SoundCue.REC_STOP -> synthPip(1174.66, 659.25)
            SoundCue.BUILD_RISE -> synthBuild(rising = true)
            SoundCue.BUILD_LAND -> synthBuild(rising = false)
            SoundCue.PROP_SETTLE -> synthBuild(rising = false, level = .38)
        }
        return encodeWav(pcm, SAMPLE_RATE)
    }

    private fun synthShutter(): ShortArray {
        val count = (SAMPLE_RATE * 0.105).toInt()
        val out = ShortArray(count)
        var rng = 0x5EED1234L
        var lp = 0.0
        for (i in 0 until count) {
            val t = i.toDouble() / SAMPLE_RATE
            rng = (rng * 1664525L + 1013904223L) and 0xFFFFFFFFL
            val white = ((rng ushr 16).toDouble() / 32768.0) - 1.0
            lp = lp * 0.65 + white * 0.35
            val env1 = exp(-t * 155.0)
            val env2 = if (t >= 0.042) exp(-(t - 0.042) * 185.0) else 0.0
            val body = sin(2.0 * PI * 320.0 * t) * exp(-t * 95.0) * 0.32
            val click1 = (lp * 0.65 + sin(2.0 * PI * 2400.0 * t) * 0.35) * env1 * 0.85
            val click2 = (lp * 0.60 + sin(2.0 * PI * 1950.0 * t) * 0.40) * env2 * 0.62
            val sample = (click1 + click2 + body).coerceIn(-0.98, 0.98)
            out[i] = (sample * 32767.0).toInt().toShort()
        }
        return out
    }

    private fun synthDropIn(): ShortArray {
        val count = (SAMPLE_RATE * 0.38).toInt()
        val out = ShortArray(count)
        var rng = 0x13572468L
        var lp = 0.0
        for (i in 0 until count) {
            val t = i.toDouble() / SAMPLE_RATE
            val norm = t / 0.38
            rng = (rng * 1664525L + 1013904223L) and 0xFFFFFFFFL
            val white = ((rng ushr 16).toDouble() / 32768.0) - 1.0
            lp = lp * 0.90 + white * 0.10
            val env = sin(PI * norm) * exp(-norm * 1.4)
            val sweepFreq = 140.0 + 240.0 * norm
            val tone = sin(2.0 * PI * sweepFreq * t) * 0.40 + sin(2.0 * PI * 440.0 * t) * 0.18
            val sample = ((tone + lp * 0.38) * env * 0.72).coerceIn(-0.98, 0.98)
            out[i] = (sample * 32767.0).toInt().toShort()
        }
        return out
    }

    private fun synthPip(freqA: Double, freqB: Double): ShortArray {
        val count = (SAMPLE_RATE * 0.095).toInt()
        val out = ShortArray(count)
        val half = count / 2
        for (i in 0 until count) {
            val localT = (if (i < half) i else i - half).toDouble() / SAMPLE_RATE
            val freq = if (i < half) freqA else freqB
            val env = sin(PI * minOf(1.0, localT / 0.045)) * exp(-localT * 38.0)
            val sample = (sin(2.0 * PI * freq * localT) * env * 0.55).coerceIn(-0.98, 0.98)
            out[i] = (sample * 32767.0).toInt().toShort()
        }
        return out
    }

    private fun synthBuild(rising: Boolean, level: Double = 1.0): ShortArray {
        val seconds = if (rising) .32 else .16
        val duration = (SAMPLE_RATE * seconds).toInt()
        return ShortArray(duration) { i ->
            val t = i.toDouble() / SAMPLE_RATE
            val fraction = t / seconds
            val sweep = if (rising) 85 * t + 111 * t * t else 96 * t - 130 * t * t
            val body = sin(2 * PI * sweep) * .32 + sin(2 * PI * sweep * 2.71) * .12
            val envelope = if (rising) sin(PI * fraction) * exp(-fraction * .6) else
                (1 - exp(-fraction * 40)) * exp(-fraction * 5.5)
            (body * envelope * level * 32767).toInt().toShort()
        }
    }

    private fun encodeWav(samples: ShortArray, sampleRate: Int): ByteArray {
        val dataSize = samples.size * 2
        val out = ByteArrayOutputStream(44 + dataSize)
        fun writeAscii(s: String) = out.write(s.toByteArray(Charsets.US_ASCII))
        fun writeIntLE(v: Int) {
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
            out.write((v ushr 16) and 0xFF)
            out.write((v ushr 24) and 0xFF)
        }
        fun writeShortLE(v: Int) {
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
        }
        writeAscii("RIFF")
        writeIntLE(36 + dataSize)
        writeAscii("WAVE")
        writeAscii("fmt ")
        writeIntLE(16)
        writeShortLE(1) // PCM
        writeShortLE(1) // Mono
        writeIntLE(sampleRate)
        writeIntLE(sampleRate * 2)
        writeShortLE(2)
        writeShortLE(16)
        writeAscii("data")
        writeIntLE(dataSize)
        for (s in samples) {
            val v = s.toInt()
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
        }
        return out.toByteArray()
    }
}

/** Plays locally synthesized spatial cues via PICO ObjectAudioComponent with SoundPool fallback. */
object StudioAudio {
    private val files = mutableMapOf<SoundCue, File>()
    private val spatialClips = mutableMapOf<SoundCue, AudioResource>()
    private var soundPool: SoundPool? = null
    private val poolIds = mutableMapOf<SoundCue, Int>()

    @Synchronized
    private fun ensureFiles(ctx: Context) {
        if (files.size == SoundCue.entries.size) return
        val dir = File(ctx.cacheDir, "sfx").apply { mkdirs() }
        for (cue in SoundCue.entries) {
            val f = File(dir, cue.fileName)
            if (!f.isFile || f.length() < 44L) {
                f.writeBytes(SoundSynth.synthesize(cue))
            }
            files[cue] = f
        }
    }

    @Synchronized
    private fun ensurePool(ctx: Context) {
        ensureFiles(ctx)
        if (soundPool != null) return
        val pool = SoundPool.Builder()
            .setMaxStreams(4)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            .build()
        soundPool = pool
        for (cue in SoundCue.entries) {
            val path = files.getValue(cue).absolutePath
            poolIds[cue] = pool.load(path, 1)
        }
    }

    fun warmup(ctx: Context) {
        runCatching { ensurePool(ctx.applicationContext) }
    }

    fun play(ctx: Context, cue: SoundCue, anchor: Entity? = null) {
        val appCtx = ctx.applicationContext
        if (cue == SoundCue.BUILD_RISE || cue == SoundCue.BUILD_LAND || cue == SoundCue.PROP_SETTLE) {
            val audio = appCtx.getSystemService(AudioManager::class.java)
            if (audio != null && (audio.ringerMode != AudioManager.RINGER_MODE_NORMAL ||
                    audio.isStreamMute(AudioManager.STREAM_MUSIC) || audio.getStreamVolume(AudioManager.STREAM_MUSIC) == 0)) return
        }
        ensureFiles(appCtx)
        if (anchor != null && anchor.valid) {
            val playedSpatial = runCatching {
                if (anchor.components.get<ObjectAudioComponent>() == null) {
                    anchor.components.set(ObjectAudioComponent())
                }
                val res = spatialClips.getOrPut(cue) {
                    AudioResource.load("lensstage_${cue.name.lowercase()}", Uri.fromFile(files.getValue(cue)), appCtx)
                        .also { it.toGlobal() }
                }
                anchor.playAudio(res)
            }.onFailure {
                Log.w("LensStageAudio", "Spatial play failed for $cue, falling back to SoundPool", it)
            }.isSuccess
            if (playedSpatial) {
                Log.i("LensStageAudio", "Cue=$cue mode=spatial")
                return
            }
        }
        runCatching {
            ensurePool(appCtx)
            val id = poolIds[cue] ?: return
            soundPool?.play(id, 0.8f, 0.8f, 1, 0, 1f)
            Log.i("LensStageAudio", "Cue=$cue mode=soundpool")
        }.onFailure {
            Log.w("LensStageAudio", "Fallback audio failed for $cue", it)
        }
    }

    @Synchronized
    fun release() {
        spatialClips.values.forEach { if (it.valid) it.close() }
        spatialClips.clear()
        soundPool?.release()
        soundPool = null
        poolIds.clear()
    }
}
