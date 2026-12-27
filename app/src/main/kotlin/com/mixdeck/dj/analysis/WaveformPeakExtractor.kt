package com.mixdeck.dj.analysis

import com.mixdeck.dj.model.AudioConstants
import com.mixdeck.dj.model.WaveformPeaks
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Computes 3-band frequency waveform peaks (100 peaks/sec) using 2nd-order Butterworth
 * crossovers (<250 Hz bass, 250-2500 Hz mid, >2500 Hz high) and caches compact binary files.
 */
object WaveformPeakExtractor {
    const val PEAKS_PER_SECOND = 100
    private const val MAGIC = 0x4D44504B // "MDPK"

    private class Biquad {
        var b0 = 0.0; var b1 = 0.0; var b2 = 0.0
        var a1 = 0.0; var a2 = 0.0
        var x1 = 0.0; var x2 = 0.0
        var y1 = 0.0; var y2 = 0.0

        fun process(x: Double): Double {
            val y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
            x2 = x1; x1 = x
            y2 = y1; y1 = y
            return y
        }

        companion object {
            fun lowpass(cutoffHz: Double, sampleRate: Double): Biquad {
                val w0 = 2.0 * PI * cutoffHz / sampleRate
                val cosw = cos(w0)
                val sinw = sin(w0)
                val alpha = sinw / sqrt(2.0) // Butterworth Q = 1/sqrt(2)
                val a0 = 1.0 + alpha
                return Biquad().apply {
                    b0 = ((1.0 - cosw) * 0.5) / a0
                    b1 = (1.0 - cosw) / a0
                    b2 = ((1.0 - cosw) * 0.5) / a0
                    a1 = (-2.0 * cosw) / a0
                    a2 = (1.0 - alpha) / a0
                }
            }

            fun highpass(cutoffHz: Double, sampleRate: Double): Biquad {
                val w0 = 2.0 * PI * cutoffHz / sampleRate
                val cosw = cos(w0)
                val sinw = sin(w0)
                val alpha = sinw / sqrt(2.0)
                val a0 = 1.0 + alpha
                return Biquad().apply {
                    b0 = ((1.0 + cosw) * 0.5) / a0
                    b1 = -(1.0 + cosw) / a0
                    b2 = ((1.0 + cosw) * 0.5) / a0
                    a1 = (-2.0 * cosw) / a0
                    a2 = (1.0 - alpha) / a0
                }
            }
        }
    }

    fun extractFromStereoPcm(
        trackHash: String,
        pcmFile: File,
        sampleRate: Int = AudioConstants.SAMPLE_RATE,
        peaksPerSecond: Int = PEAKS_PER_SECOND,
    ): WaveformPeaks {
        val totalFrames = (pcmFile.length() / AudioConstants.BYTES_PER_FRAME).coerceAtLeast(0L)
        val framesPerPeak = (sampleRate / peaksPerSecond).coerceAtLeast(1)
        val peakCount = ((totalFrames + framesPerPeak - 1) / framesPerPeak).toInt().coerceAtLeast(1)

        val bassF = FloatArray(peakCount)
        val midF = FloatArray(peakCount)
        val highF = FloatArray(peakCount)

        val lowLp = Biquad.lowpass(250.0, sampleRate.toDouble())
        val lowHp = Biquad.highpass(250.0, sampleRate.toDouble())
        val highLp = Biquad.lowpass(2500.0, sampleRate.toDouble())
        val highHp = Biquad.highpass(2500.0, sampleRate.toDouble())

        var maxOverall = 1e-6f
        val readBuf = ByteArray(65536)
        var frameIdx = 0L
        var peakIdx = 0
        var maxB = 0f
        var maxM = 0f
        var maxH = 0f
        var framesInPeak = 0

        BufferedInputStream(FileInputStream(pcmFile), 65536).use { input ->
            var leftover = 0
            while (true) {
                val n = input.read(readBuf, leftover, readBuf.size - leftover)
                if (n <= 0) break
                val totalBytes = leftover + n
                val frames = totalBytes / 4
                val consumed = frames * 4
                leftover = totalBytes - consumed

                var off = 0
                for (i in 0 until frames) {
                    val l = ((readBuf[off].toInt() and 0xFF) or (readBuf[off + 1].toInt() shl 8)).toShort()
                    val r = ((readBuf[off + 2].toInt() and 0xFF) or (readBuf[off + 3].toInt() shl 8)).toShort()
                    off += 4
                    val mono = ((l.toDouble() + r.toDouble()) * 0.5) / 32768.0

                    val bVal = abs(lowLp.process(mono)).toFloat()
                    val rest = lowHp.process(mono)
                    val mVal = abs(highLp.process(rest)).toFloat()
                    val hVal = abs(highHp.process(rest)).toFloat()

                    if (bVal > maxB) maxB = bVal
                    if (mVal > maxM) maxM = mVal
                    if (hVal > maxH) maxH = hVal

                    ++framesInPeak
                    ++frameIdx
                    if (framesInPeak >= framesPerPeak && peakIdx < peakCount) {
                        bassF[peakIdx] = maxB
                        midF[peakIdx] = maxM
                        highF[peakIdx] = maxH
                        maxOverall = max(maxOverall, max(maxB, max(maxM, maxH)))
                        maxB = 0f; maxM = 0f; maxH = 0f
                        framesInPeak = 0
                        ++peakIdx
                    }
                }
                if (leftover > 0) System.arraycopy(readBuf, consumed, readBuf, 0, leftover)
            }
        }
        if (framesInPeak > 0 && peakIdx < peakCount) {
            bassF[peakIdx] = maxB
            midF[peakIdx] = maxM
            highF[peakIdx] = maxH
            maxOverall = max(maxOverall, max(maxB, max(maxM, maxH)))
            ++peakIdx
        }

        val scale = 255f / maxOverall
        val bass = ByteArray(peakCount)
        val mid = ByteArray(peakCount)
        val high = ByteArray(peakCount)
        for (i in 0 until peakCount) {
            bass[i] = (bassF[i] * scale).roundToInt().coerceIn(0, 255).toByte()
            mid[i] = (midF[i] * scale).roundToInt().coerceIn(0, 255).toByte()
            high[i] = (highF[i] * scale).roundToInt().coerceIn(0, 255).toByte()
        }

        return WaveformPeaks(
            trackHash = trackHash,
            peaksPerSecond = peaksPerSecond,
            frameCount = frameIdx,
            bass = bass,
            mid = mid,
            high = high,
        )
    }

    fun saveToFile(peaks: WaveformPeaks, target: File) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, "${target.name}.tmp")
        DataOutputStream(BufferedOutputStream(FileOutputStream(tmp))).use { out ->
            out.writeInt(MAGIC)
            out.writeInt(peaks.peaksPerSecond)
            out.writeLong(peaks.frameCount)
            out.writeInt(peaks.peakCount)
            out.write(peaks.bass)
            out.write(peaks.mid)
            out.write(peaks.high)
            out.flush()
        }
        if (target.exists()) target.delete()
        if (!tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        }
    }

    fun loadFromFile(trackHash: String, file: File): WaveformPeaks? {
        if (!file.exists() || file.length() < 20L) return null
        return try {
            DataInputStream(BufferedInputStream(FileInputStream(file))).use { input ->
                if (input.readInt() != MAGIC) return null
                val pps = input.readInt()
                val frames = input.readLong()
                val count = input.readInt()
                if (pps <= 0 || count <= 0 || count > 2_000_000) return null
                val bass = ByteArray(count)
                val mid = ByteArray(count)
                val high = ByteArray(count)
                input.readFully(bass)
                input.readFully(mid)
                input.readFully(high)
                WaveformPeaks(trackHash, pps, frames, bass, mid, high)
            }
        } catch (_: Exception) {
            null
        }
    }
}
