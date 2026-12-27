package com.mixdeck.dj.analysis

import com.mixdeck.dj.model.AudioConstants
import com.mixdeck.dj.model.BeatGrid
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Decimal-accurate BPM (0.01 precision) and bar-downbeat analyzer using:
 *  1) STFT half-wave rectified spectral flux onset envelope + bass (<180 Hz) onset envelope
 *  2) Harmonic-weighted autocorrelation over 70..180 BPM with DJ-range prior
 *  3) Complex DFT tempogram phase-coherent sweep at 0.01 BPM resolution
 *  4) Bass kick energy scoring across 4 bar phases to find the true downbeat offset
 */
object BeatGridAnalyzer {
    private const val FFT_SIZE = 1024
    private const val HOP_SIZE = 512
    private const val MIN_BPM = 70.0
    private const val MAX_BPM = 180.0

    fun analyzeFile(pcmFile: File, sampleRate: Int = AudioConstants.SAMPLE_RATE): BeatGrid {
        val totalFrames = (pcmFile.length() / AudioConstants.BYTES_PER_FRAME).toInt().coerceAtLeast(0)
        if (totalFrames < FFT_SIZE * 4) return BeatGrid(bpm = 120.0, downbeatFrame = 0L)

        // Read mono samples (capped at first 120 seconds for ultra-fast consistent analysis on huge mixes)
        val maxAnalyzeFrames = min(totalFrames, sampleRate * 120)
        val mono = FloatArray(maxAnalyzeFrames)
        BufferedInputStream(FileInputStream(pcmFile), 65536).use { input ->
            val buf = ByteArray(65536)
            var outIdx = 0
            var leftover = 0
            while (outIdx < maxAnalyzeFrames) {
                val n = input.read(buf, leftover, buf.size - leftover)
                if (n <= 0) break
                val total = leftover + n
                val frames = total / 4
                val consumed = frames * 4
                leftover = total - consumed
                var off = 0
                for (i in 0 until frames) {
                    if (outIdx >= maxAnalyzeFrames) break
                    val l = ((buf[off].toInt() and 0xFF) or (buf[off + 1].toInt() shl 8)).toShort()
                    val r = ((buf[off + 2].toInt() and 0xFF) or (buf[off + 3].toInt() shl 8)).toShort()
                    off += 4
                    mono[outIdx++] = ((l.toFloat() + r.toFloat()) * 0.5f) / 32768f
                }
                if (leftover > 0) System.arraycopy(buf, consumed, buf, 0, leftover)
            }
        }
        return analyzeMonoSamples(mono, sampleRate)
    }

    fun analyzeMonoSamples(mono: FloatArray, sampleRate: Int = AudioConstants.SAMPLE_RATE): BeatGrid {
        val numFrames = ((mono.size - FFT_SIZE) / HOP_SIZE).coerceAtLeast(0)
        if (numFrames < 16) return BeatGrid(bpm = 120.0, downbeatFrame = 0L)

        val window = FftMath.hannWindow(FFT_SIZE)
        val real = FloatArray(FFT_SIZE)
        val imag = FloatArray(FFT_SIZE)
        val prevLogMag = FloatArray(FFT_SIZE / 2 + 1)
        val prevBassMag = FloatArray(FFT_SIZE / 2 + 1)

        val fullOnset = FloatArray(numFrames)
        val bassOnset = FloatArray(numFrames)
        val bassBinLimit = ((180.0 * FFT_SIZE) / sampleRate).roundToInt().coerceIn(2, 16)

        for (t in 0 until numFrames) {
            val base = t * HOP_SIZE
            for (i in 0 until FFT_SIZE) {
                real[i] = mono[base + i] * window[i]
                imag[i] = 0f
            }
            FftMath.fft(real, imag)

            var flux = 0f
            var bFlux = 0f
            for (k in 1..FFT_SIZE / 2) {
                val mag = sqrt(real[k] * real[k] + imag[k] * imag[k])
                val logMag = ln(1.0 + 10.0 * mag).toFloat()
                val diff = logMag - prevLogMag[k]
                if (diff > 0f) {
                    val weight = if (k <= bassBinLimit) 2.5f else 1.0f
                    flux += diff * weight
                }
                prevLogMag[k] = logMag

                if (k <= bassBinLimit) {
                    val bDiff = mag - prevBassMag[k]
                    if (bDiff > 0f) bFlux += bDiff
                    prevBassMag[k] = mag
                }
            }
            fullOnset[t] = flux
            bassOnset[t] = bFlux
        }

        // Local adaptive threshold (subtract moving average to sharpen beat impulses)
        val normOnset = subtractMovingAverage(fullOnset, halfWin = 8)
        val normBass = subtractMovingAverage(bassOnset, halfWin = 8)

        val fps = sampleRate.toDouble() / HOP_SIZE.toDouble()

        // Step 1: Coarse autocorrelation tempo estimate
        val maxLag = ((60.0 * fps) / MIN_BPM).toInt() * 2 + 4
        val acfLen = min(maxLag, normOnset.size / 2)
        val acf = DoubleArray(acfLen + 1)
        for (lag in 1..acfLen) {
            var sum = 0.0
            val count = normOnset.size - lag
            for (t in 0 until count) {
                sum += normOnset[t].toDouble() * normOnset[t + lag].toDouble()
            }
            acf[lag] = sum / max(1, count)
        }

        var bestCoarseBpm = 120.0
        var bestScore = Double.NEGATIVE_INFINITY
        var bpm = MIN_BPM
        while (bpm <= MAX_BPM) {
            val lag = (60.0 * fps) / bpm
            var score = sampleAcf(acf, lag) +
                0.45 * sampleAcf(acf, lag * 2.0) +
                0.20 * sampleAcf(acf, lag * 0.5)
            // Mild Gaussian preference centered on typical club BPM range (122 BPM)
            val z = (bpm - 122.0) / 42.0
            val prior = 0.78 + 0.22 * exp(-0.5 * z * z)
            score *= prior
            if (score > bestScore) {
                bestScore = score
                bestCoarseBpm = bpm
            }
            bpm += 0.25
        }

        // Step 2: High-precision complex DFT tempogram refinement (+-2.0 BPM -> 0.01 BPM resolution)
        var bestRefinedBpm = bestCoarseBpm
        var bestMag = -1.0
        var bestAngle = 0.0
        var testBpm = (bestCoarseBpm - 2.0).coerceAtLeast(MIN_BPM)
        val endBpm = (bestCoarseBpm + 2.0).coerceAtMost(MAX_BPM)
        while (testBpm <= endBpm) {
            val omega = (2.0 * PI * testBpm) / (60.0 * fps)
            var re = 0.0
            var im = 0.0
            for (t in normOnset.indices) {
                val o = normOnset[t].toDouble()
                if (o <= 0.0) continue
                val a = omega * t
                re += o * cos(a)
                im -= o * sin(a)
            }
            val mag = sqrt(re * re + im * im)
            if (mag > bestMag) {
                bestMag = mag
                bestRefinedBpm = testBpm
                bestAngle = atan2(-im, re)
            }
            testBpm += 0.01
        }
        // Round cleanly to 0.01 BPM
        val finalBpm = (bestRefinedBpm * 100.0).roundToInt() / 100.0

        // Step 3: Exact beat phase from winning DFT phase angle (and fine local onset peak check)
        val framesPerBeatOnset = (60.0 * fps) / finalBpm
        var beatOffsetOnset = (bestAngle / (2.0 * PI)) * framesPerBeatOnset
        while (beatOffsetOnset < 0.0) beatOffsetOnset += framesPerBeatOnset
        while (beatOffsetOnset >= framesPerBeatOnset) beatOffsetOnset -= framesPerBeatOnset

        // Fine-tune beat offset across the onset pulse train to align directly to transient attack
        var bestOff = beatOffsetOnset
        var bestOffScore = -1.0
        var delta = -2.0
        while (delta <= 2.0) {
            val cand = beatOffsetOnset + delta
            var sum = 0.0
            var pos = cand
            while (pos < normOnset.size - 1) {
                if (pos >= 0.0) {
                    val idx = pos.toInt()
                    val f = (pos - idx).toFloat()
                    sum += normOnset[idx] * (1f - f) + normOnset[idx + 1] * f
                }
                pos += framesPerBeatOnset
            }
            if (sum > bestOffScore) {
                bestOffScore = sum
                bestOff = cand
            }
            delta += 0.1
        }
        while (bestOff < 0.0) bestOff += framesPerBeatOnset

        // Step 4: Score 4 candidate bar phases using low-frequency kick/bass onset energy
        val phaseScores = DoubleArray(4)
        var beatIdx = 0
        var pos = bestOff
        while (pos < normBass.size - 1) {
            val idx = pos.roundToInt().coerceIn(0, normBass.size - 1)
            val bassWin = normBass[idx].toDouble() +
                0.5 * normBass[(idx - 1).coerceAtLeast(0)] +
                0.5 * normBass[(idx + 1).coerceAtMost(normBass.size - 1)]
            phaseScores[beatIdx % 4] += bassWin
            ++beatIdx
            pos += framesPerBeatOnset
        }
        var bestBarPhase = 0
        for (p in 1..3) {
            if (phaseScores[p] > phaseScores[bestBarPhase]) bestBarPhase = p
        }

        // Convert winning beat-onset index to canonical audio frame
        val framesPerBeatSamples = (60.0 / finalBpm) * sampleRate
        val rawBeatFrame = bestOff * HOP_SIZE + (FFT_SIZE / 4.0) // attack aligns ~1/4 window into STFT frame
        var downbeatFrame = (rawBeatFrame + bestBarPhase * framesPerBeatSamples).roundToLong()
        val barFrames = (4.0 * framesPerBeatSamples).roundToLong()
        while (downbeatFrame >= barFrames && barFrames > 0L) {
            downbeatFrame -= barFrames
        }
        if (downbeatFrame < 0L) downbeatFrame = 0L

        return BeatGrid(bpm = finalBpm, downbeatFrame = downbeatFrame, isUserEdited = false)
    }

    private fun subtractMovingAverage(input: FloatArray, halfWin: Int): FloatArray {
        val n = input.size
        val out = FloatArray(n)
        for (i in 0 until n) {
            val s = (i - halfWin).coerceAtLeast(0)
            val e = (i + halfWin).coerceAtMost(n - 1)
            var sum = 0f
            for (j in s..e) sum += input[j]
            val mean = sum / (e - s + 1)
            out[i] = max(0f, input[i] - mean)
        }
        return out
    }

    private fun sampleAcf(acf: DoubleArray, lag: Double): Double {
        if (lag < 1.0 || lag >= acf.size - 1) return 0.0
        val i = lag.toInt()
        val frac = lag - i
        return acf[i] * (1.0 - frac) + acf[i + 1] * frac
    }
}
