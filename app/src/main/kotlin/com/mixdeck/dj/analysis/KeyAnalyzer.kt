package com.mixdeck.dj.analysis

import com.mixdeck.dj.model.AudioConstants
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class KeyDetectionResult(
    val camelotKey: String,
    val musicalKey: String,
)

/**
 * Detects musical key in Camelot notation (1A..12B) using a 4096-point Hann FFT
 * chromagram correlated against Krumhansl-Schmuckler major & minor key profiles.
 */
object KeyAnalyzer {
    private const val FFT_SIZE = 4096

    // Krumhansl-Schmuckler profiles starting at C (index 0)
    private val MAJOR_PROFILE = doubleArrayOf(
        6.35, 2.23, 3.48, 2.33, 4.38, 4.09, 2.52, 5.19, 2.39, 3.66, 2.29, 2.88,
    )
    private val MINOR_PROFILE = doubleArrayOf(
        6.33, 2.68, 3.52, 5.38, 2.60, 3.53, 2.54, 4.75, 3.98, 2.69, 3.34, 3.17,
    )

    private val PITCH_NAMES = arrayOf("C", "Db", "D", "Eb", "E", "F", "F#", "G", "Ab", "A", "Bb", "B")
    private val CAMELOT_MAJOR = arrayOf("8B", "3B", "10B", "5B", "12B", "7B", "2B", "9B", "4B", "11B", "6B", "1B")
    private val CAMELOT_MINOR = arrayOf("5A", "12A", "7A", "2A", "9A", "4A", "11A", "6A", "1A", "8A", "3A", "10A")

    fun analyzeFile(pcmFile: File, sampleRate: Int = AudioConstants.SAMPLE_RATE): KeyDetectionResult {
        val totalFrames = pcmFile.length() / AudioConstants.BYTES_PER_FRAME
        if (totalFrames < FFT_SIZE * 2) return KeyDetectionResult("8A", "Am")

        val startFrame = (totalFrames * 0.1).toLong()
        val endFrame = (totalFrames * 0.9).toLong() - FFT_SIZE
        if (endFrame <= startFrame) return KeyDetectionResult("8A", "Am")

        val maxSlices = 96
        val stepFrames = max(FFT_SIZE.toLong(), (endFrame - startFrame) / maxSlices)
        val window = FftMath.hannWindow(FFT_SIZE)
        val real = FloatArray(FFT_SIZE)
        val imag = FloatArray(FFT_SIZE)
        val rawBytes = ByteArray(FFT_SIZE * AudioConstants.BYTES_PER_FRAME)
        val chroma = DoubleArray(12)

        RandomAccessFile(pcmFile, "r").use { raf ->
            var pos = startFrame
            var slices = 0
            while (pos <= endFrame && slices < maxSlices) {
                raf.seek(pos * AudioConstants.BYTES_PER_FRAME)
                raf.readFully(rawBytes)
                var off = 0
                for (i in 0 until FFT_SIZE) {
                    val l = ((rawBytes[off].toInt() and 0xFF) or (rawBytes[off + 1].toInt() shl 8)).toShort()
                    val r = ((rawBytes[off + 2].toInt() and 0xFF) or (rawBytes[off + 3].toInt() shl 8)).toShort()
                    off += 4
                    real[i] = (((l.toFloat() + r.toFloat()) * 0.5f) / 32768f) * window[i]
                    imag[i] = 0f
                }
                accumulateChroma(real, imag, sampleRate, chroma)
                pos += stepFrames
                ++slices
            }
        }
        return classifyChroma(chroma)
    }

    fun analyzeMonoSamples(mono: FloatArray, sampleRate: Int = AudioConstants.SAMPLE_RATE): KeyDetectionResult {
        if (mono.size < FFT_SIZE) return KeyDetectionResult("8A", "Am")
        val window = FftMath.hannWindow(FFT_SIZE)
        val real = FloatArray(FFT_SIZE)
        val imag = FloatArray(FFT_SIZE)
        val chroma = DoubleArray(12)
        val hop = max(FFT_SIZE / 2, (mono.size - FFT_SIZE) / 64).coerceAtLeast(1)
        var pos = 0
        while (pos + FFT_SIZE <= mono.size) {
            for (i in 0 until FFT_SIZE) {
                real[i] = mono[pos + i] * window[i]
                imag[i] = 0f
            }
            accumulateChroma(real, imag, sampleRate, chroma)
            pos += hop
        }
        return classifyChroma(chroma)
    }

    private fun accumulateChroma(real: FloatArray, imag: FloatArray, sampleRate: Int, chroma: DoubleArray) {
        FftMath.fft(real, imag)
        val minBin = ((65.0 * FFT_SIZE) / sampleRate).toInt().coerceAtLeast(1)
        val maxBin = min(FFT_SIZE / 2, ((2093.0 * FFT_SIZE) / sampleRate).toInt())
        for (k in minBin..maxBin) {
            val magSq = (real[k] * real[k] + imag[k] * imag[k]).toDouble()
            if (magSq < 1e-6) continue
            val freq = (k.toDouble() * sampleRate) / FFT_SIZE
            val midi = 69.0 + 12.0 * (ln(freq / 440.0) / ln(2.0))
            var pc = midi.roundToInt() % 12
            if (pc < 0) pc += 12
            chroma[pc] += sqrt(magSq)
        }
    }

    private fun classifyChroma(chroma: DoubleArray): KeyDetectionResult {
        var bestCorr = Double.NEGATIVE_INFINITY
        var bestRoot = 9 // A
        var bestMinor = true

        for (root in 0 until 12) {
            val majCorr = pearsonShifted(chroma, MAJOR_PROFILE, root)
            if (majCorr > bestCorr) {
                bestCorr = majCorr
                bestRoot = root
                bestMinor = false
            }
            val minCorr = pearsonShifted(chroma, MINOR_PROFILE, root)
            if (minCorr > bestCorr) {
                bestCorr = minCorr
                bestRoot = root
                bestMinor = true
            }
        }

        val camelot = if (bestMinor) CAMELOT_MINOR[bestRoot] else CAMELOT_MAJOR[bestRoot]
        val name = if (bestMinor) "${PITCH_NAMES[bestRoot]}m" else PITCH_NAMES[bestRoot]
        return KeyDetectionResult(camelotKey = camelot, musicalKey = name)
    }

    private fun pearsonShifted(x: DoubleArray, profile: DoubleArray, root: Int): Double {
        var mx = 0.0
        var my = 0.0
        for (i in 0 until 12) {
            mx += x[i]
            my += profile[i]
        }
        mx /= 12.0
        my /= 12.0
        var num = 0.0
        var dx = 0.0
        var dy = 0.0
        for (i in 0 until 12) {
            val a = x[(root + i) % 12] - mx
            val b = profile[i] - my
            num += a * b
            dx += a * a
            dy += b * b
        }
        val denom = sqrt(dx * dy)
        return if (denom > 1e-12) num / denom else 0.0
    }
}
