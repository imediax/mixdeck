package com.mixdeck.dj.analysis

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class KeyAnalyzerTest {

    private fun synthesizeChord(freqs: DoubleArray, durationSec: Double = 3.0, sr: Int = 44100): FloatArray {
        val n = (durationSec * sr).toInt()
        val out = FloatArray(n)
        val amp = 1.0 / freqs.size
        for (i in 0 until n) {
            val t = i.toDouble() / sr
            var s = 0.0
            for (f in freqs) {
                s += sin(2.0 * PI * f * t) + 0.25 * sin(4.0 * PI * f * t)
            }
            out[i] = (s * amp * 0.7).toFloat()
        }
        return out
    }

    @Test
    fun detectsAMinorAs8A() {
        // A minor triad: A3 (220), C4 (261.63), E4 (329.63) + A4 (440)
        val mono = synthesizeChord(doubleArrayOf(220.0, 261.63, 329.63, 440.0))
        val res = KeyAnalyzer.analyzeMonoSamples(mono, 44100)
        assertEquals("8A", res.camelotKey)
        assertEquals("Am", res.musicalKey)
    }

    @Test
    fun detectsCMajorAs8B() {
        // C major triad: C4 (261.63), E4 (329.63), G4 (392.00) + C5 (523.25)
        val mono = synthesizeChord(doubleArrayOf(261.63, 329.63, 392.00, 523.25))
        val res = KeyAnalyzer.analyzeMonoSamples(mono, 44100)
        assertEquals("8B", res.camelotKey)
        assertEquals("C", res.musicalKey)
    }
}
