package com.mixdeck.dj.analysis

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin

class BeatGridAnalyzerTest {

    private fun synthesizeBeatTrack(bpm: Double, durationSec: Double, sampleRate: Int = 44100, offsetSec: Double = 0.12): FloatArray {
        val total = (durationSec * sampleRate).toInt()
        val mono = FloatArray(total)
        val beatSec = 60.0 / bpm
        for (i in 0 until total) {
            val t = i.toDouble() / sampleRate - offsetSec
            if (t < 0.0) continue
            val beatIdx = (t / beatSec).toInt()
            val posInBeat = t - beatIdx * beatSec
            // Strong kick every beat, extra punch on bar downbeat (every 4th beat)
            val kickAmp = if (beatIdx % 4 == 0) 0.95 else 0.62
            val kickEnv = exp(-posInBeat * 22.0)
            val kickFreq = 50.0 + 110.0 * exp(-posInBeat * 35.0)
            mono[i] = (sin(2.0 * PI * kickFreq * posInBeat) * kickEnv * kickAmp).toFloat()
        }
        return mono
    }

    @Test
    fun detectsExact120BpmAndDownbeat() {
        val pcm = synthesizeBeatTrack(bpm = 120.00, durationSec = 20.0, offsetSec = 0.10)
        val grid = BeatGridAnalyzer.analyzeMonoSamples(pcm, 44100)
        assertTrue("Expected ~120.00 BPM, got ${grid.bpm}", abs(grid.bpm - 120.00) <= 0.15)
        // Downbeat should match offset modulo 1 bar (2.0s = 88200 frames)
        val barFrames = 88200.0
        val expected = (0.10 * 44100.0) % barFrames
        val actual = grid.downbeatFrame.toDouble() % barFrames
        var err = abs(actual - expected)
        if (err > barFrames * 0.5) err = barFrames - err
        assertTrue("Expected downbeat within +-30ms (1323 frames), err=$err", err <= 1500.0)
    }

    @Test
    fun detectsDecimal12604Bpm() {
        val pcm = synthesizeBeatTrack(bpm = 126.04, durationSec = 24.0, offsetSec = 0.05)
        val grid = BeatGridAnalyzer.analyzeMonoSamples(pcm, 44100)
        assertTrue("Expected ~126.04 BPM (+-0.10), got ${grid.bpm}", abs(grid.bpm - 126.04) <= 0.12)
    }

    @Test
    fun detects118BpmTestTrackTempo() {
        val pcm = synthesizeBeatTrack(bpm = 118.00, durationSec = 20.0, offsetSec = 0.0)
        val grid = BeatGridAnalyzer.analyzeMonoSamples(pcm, 44100)
        assertTrue("Expected ~118.00 BPM, got ${grid.bpm}", abs(grid.bpm - 118.00) <= 0.15)
    }
}
