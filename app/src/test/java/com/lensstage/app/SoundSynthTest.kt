package com.lensstage.app

import com.lensstage.app.audio.SoundCue
import com.lensstage.app.audio.SoundSynth
import org.junit.Assert.*
import org.junit.Test

class SoundSynthTest {
    @Test fun allCuesProduceValidNonSilentPcmWavHeadersAndPayloads() {
        for (cue in SoundCue.entries) {
            val wav = SoundSynth.synthesize(cue)
            assertTrue("WAV too short for $cue", wav.size > 44)
            assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
            assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))
            assertEquals("fmt ", String(wav, 12, 4, Charsets.US_ASCII))
            assertEquals("data", String(wav, 36, 4, Charsets.US_ASCII))
            val dataSize = (wav[40].toInt() and 0xFF) or
                ((wav[41].toInt() and 0xFF) shl 8) or
                ((wav[42].toInt() and 0xFF) shl 16) or
                ((wav[43].toInt() and 0xFF) shl 24)
            assertEquals(wav.size - 44, dataSize)
            assertEquals(0, dataSize % 2)
            var peak = 0
            for (i in 44 until wav.size step 2) {
                val sample = (wav[i].toInt() and 0xFF) or (wav[i + 1].toInt() shl 8)
                peak = maxOf(peak, kotlin.math.abs(sample))
            }
            assertTrue("Expected audible waveform for $cue, peak=$peak", peak > 500)
        }
    }
}
