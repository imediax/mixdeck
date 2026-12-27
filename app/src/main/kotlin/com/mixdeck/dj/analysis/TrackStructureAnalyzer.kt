package com.mixdeck.dj.analysis

import com.mixdeck.dj.model.AudioConstants
import com.mixdeck.dj.model.BarProfile
import com.mixdeck.dj.model.BeatGrid
import com.mixdeck.dj.model.TrackSection
import com.mixdeck.dj.model.TrackStructureProfile
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sqrt

/**
 * Single-pass bar-by-bar analyzer over canonical 44.1 kHz stereo int16 PCM.
 * Computes RMS loudness (dBFS), 3-band energy, center-channel vocal presence,
 * novelty, section labels, suggested mix-in/mix-out bars, and binary caching.
 */
object TrackStructureAnalyzer {
    private const val FFT_SIZE = 1024
    private const val MAGIC = 0x4D445354 // "MDST"
    private const val FORMAT_VERSION = 1
    private const val WINDOWS_PER_BAR = 4
    private const val SILENCE_DB = -48f

    fun gridSignature(grid: BeatGrid, totalFrames: Long): String {
        val bpmHundredths = (grid.bpm * 100.0).roundToLong()
        return "$bpmHundredths:${grid.downbeatFrame}:$totalFrames"
    }

    fun analyzeFile(
        trackHash: String,
        pcmFile: File,
        grid: BeatGrid,
        sampleRate: Int = AudioConstants.SAMPLE_RATE,
    ): TrackStructureProfile {
        val totalFrames = (pcmFile.length() / AudioConstants.BYTES_PER_FRAME).coerceAtLeast(0L)
        val safeBpm = if (grid.bpm.isFinite() && grid.bpm > 20.0) grid.bpm else 120.0
        val safeGrid = grid.copy(bpm = safeBpm)
        val sig = gridSignature(safeGrid, totalFrames)

        if (totalFrames < FFT_SIZE.toLong()) {
            val single = BarProfile(
                barIndex = 0,
                startFrame = 0L,
                endFrame = totalFrames,
                rmsDb = -60f,
                bassEnergy = 0f,
                midEnergy = 0f,
                highEnergy = 0f,
                vocalScore = 0f,
                novelty = 0f,
                section = TrackSection.MAIN,
            )
            return TrackStructureProfile(trackHash, sig, -60f, 0, 0, listOf(single))
        }

        val framesPerBar = ((60.0 / safeBpm) * sampleRate * 4.0).coerceAtLeast(FFT_SIZE.toDouble())
        val firstStart = safeGrid.downbeatFrame.coerceIn(0L, max(0L, totalFrames - 1L))
        val barCount = max(1, ((totalFrames - firstStart) / framesPerBar).toInt())

        val hann = FftMath.hannWindow(FFT_SIZE)
        val real = FloatArray(FFT_SIZE)
        val imag = FloatArray(FFT_SIZE)
        val winMono = FloatArray(FFT_SIZE)

        val bassMaxBin = ((180.0 * FFT_SIZE) / sampleRate).roundToInt().coerceIn(2, FFT_SIZE / 2)
        val midMaxBin = ((2800.0 * FFT_SIZE) / sampleRate).roundToInt().coerceIn(bassMaxBin + 1, FFT_SIZE / 2)
        val highMaxBin = ((12000.0 * FFT_SIZE) / sampleRate).roundToInt().coerceIn(midMaxBin + 1, FFT_SIZE / 2)
        val vocMinBin = ((300.0 * FFT_SIZE) / sampleRate).roundToInt().coerceIn(1, FFT_SIZE / 2)
        val vocMaxBin = ((3000.0 * FFT_SIZE) / sampleRate).roundToInt().coerceIn(vocMinBin + 1, FFT_SIZE / 2)

        val rawRmsDb = FloatArray(barCount)
        val rawBass = FloatArray(barCount)
        val rawMid = FloatArray(barCount)
        val rawHigh = FloatArray(barCount)
        val rawVocal = FloatArray(barCount)
        val barStarts = LongArray(barCount)
        val barEnds = LongArray(barCount)

        for (b in 0 until barCount) {
            val s = (firstStart + (b * framesPerBar).roundToLong()).coerceIn(0L, totalFrames)
            val e = if (b == barCount - 1) totalFrames else (firstStart + ((b + 1) * framesPerBar).roundToLong()).coerceIn(s, totalFrames)
            barStarts[b] = s
            barEnds[b] = e
        }

        val ioBuf = ByteArray(65536)
        BufferedInputStream(FileInputStream(pcmFile), 65536).use { input ->
            var leftover = 0
            var curFrame = 0L
            var curBar = 0

            // Per-bar accumulators
            var sumSq = 0.0
            var frameCountInBar = 0L
            var sumMidSide = 0.0 // |L+R|
            var sumSide = 0.0    // |L-R|
            var fftWinIdx = 0
            var fftCollectPos = 0
            var nextWinOffset = 0L
            var barLen = max(1L, barEnds[0] - barStarts[0])
            var accBass = 0.0
            var accMid = 0.0
            var accHigh = 0.0
            var accVoc = 0.0
            var accPeakiness = 0.0
            var fftCount = 0

            fun resetBarAccum(barIdx: Int) {
                sumSq = 0.0
                frameCountInBar = 0L
                sumMidSide = 0.0
                sumSide = 0.0
                fftWinIdx = 0
                fftCollectPos = 0
                accBass = 0.0
                accMid = 0.0
                accHigh = 0.0
                accVoc = 0.0
                accPeakiness = 0.0
                fftCount = 0
                barLen = max(1L, barEnds[barIdx] - barStarts[barIdx])
                nextWinOffset = if (barLen > FFT_SIZE) 0L else -1L
            }

            fun flushFftWindow() {
                for (i in 0 until FFT_SIZE) {
                    real[i] = winMono[i] * hann[i]
                    imag[i] = 0f
                }
                FftMath.fft(real, imag)
                var eB = 0.0
                var eM = 0.0
                var eH = 0.0
                var eV = 0.0
                var vMax = 0.0
                var vBins = 0
                for (k in 1..highMaxBin) {
                    val mag = sqrt((real[k] * real[k] + imag[k] * imag[k]).toDouble())
                    if (k <= bassMaxBin) eB += mag
                    else if (k <= midMaxBin) eM += mag
                    else eH += mag
                    if (k in vocMinBin..vocMaxBin) {
                        eV += mag
                        if (mag > vMax) vMax = mag
                        vBins++
                    }
                }
                val vMean = eV / max(1, vBins)
                accBass += eB
                accMid += eM
                accHigh += eH
                accVoc += eV
                accPeakiness += if (vMean > 1e-6) (vMax / vMean) else 0.0
                fftCount++
            }

            fun finalizeBar(barIdx: Int) {
                val rms = if (frameCountInBar > 0L) sqrt(sumSq / (frameCountInBar * 2.0)) else 0.0
                val db = (20.0 * log10(max(1e-5, rms))).toFloat().coerceIn(-96f, 0f)
                rawRmsDb[barIdx] = db

                val totalSpec = accBass + accMid + accHigh + 1e-9
                rawBass[barIdx] = (accBass / totalSpec).toFloat()
                rawMid[barIdx] = (accMid / totalSpec).toFloat()
                rawHigh[barIdx] = (accHigh / totalSpec).toFloat()

                val centerDom = (sumMidSide / (sumMidSide + sumSide + 1e-9)).toFloat()
                val vocRatio = (accVoc / totalSpec).toFloat()
                val avgPeak = if (fftCount > 0) (accPeakiness / fftCount).toFloat() else 0f
                val peakNorm = ((avgPeak - 2.0f) / 14.0f).coerceIn(0f, 1f)
                val silentScale = if (db < SILENCE_DB) 0f else 1f
                // High vocal score requires vocal-band energy, center dominance, and tonal peakiness
                val score = silentScale * (vocRatio * 0.45f + centerDom * 0.35f + peakNorm * 0.20f)
                rawVocal[barIdx] = score.coerceIn(0f, 1f)
            }

            resetBarAccum(0)

            while (curBar < barCount) {
                val n = input.read(ioBuf, leftover, ioBuf.size - leftover)
                if (n <= 0) break
                val total = leftover + n
                val frames = total / 4
                val consumed = frames * 4
                leftover = total - consumed

                var off = 0
                for (i in 0 until frames) {
                    val l = (((ioBuf[off].toInt() and 0xFF) or (ioBuf[off + 1].toInt() shl 8)).toShort()) / 32768f
                    val r = (((ioBuf[off + 2].toInt() and 0xFF) or (ioBuf[off + 3].toInt() shl 8)).toShort()) / 32768f
                    off += 4

                    if (curFrame >= barStarts[curBar]) {
                        val bPos = curFrame - barStarts[curBar]
                        sumSq += (l * l + r * r).toDouble()
                        frameCountInBar++
                        sumMidSide += abs(l + r).toDouble()
                        sumSide += abs(l - r).toDouble()

                        if (nextWinOffset >= 0L && fftWinIdx < WINDOWS_PER_BAR) {
                            if (bPos >= nextWinOffset) {
                                winMono[fftCollectPos++] = (l + r) * 0.5f
                                if (fftCollectPos >= FFT_SIZE) {
                                    flushFftWindow()
                                    fftCollectPos = 0
                                    fftWinIdx++
                                    nextWinOffset = if (fftWinIdx < WINDOWS_PER_BAR && barLen > FFT_SIZE) {
                                        ((barLen - FFT_SIZE) * fftWinIdx) / max(1, WINDOWS_PER_BAR - 1)
                                    } else -1L
                                }
                            }
                        }

                        if (curFrame + 1L >= barEnds[curBar]) {
                            finalizeBar(curBar)
                            curBar++
                            if (curBar < barCount) resetBarAccum(curBar)
                            else break
                        }
                    }
                    curFrame++
                }
                if (leftover > 0) System.arraycopy(ioBuf, consumed, ioBuf, 0, leftover)
            }
            if (curBar < barCount) {
                finalizeBar(curBar)
                for (b in (curBar + 1) until barCount) {
                    rawRmsDb[b] = -96f
                }
            }
        }

        // Compute median RMS of top 50% loudest bars
        val sortedDb = rawRmsDb.filter { it > SILENCE_DB }.sorted()
        val bodyRmsDb = if (sortedDb.isEmpty()) {
            -24f
        } else {
            val upper = sortedDb.subList(sortedDb.size / 2, sortedDb.size)
            upper[upper.size / 2]
        }

        // Novelty: L1 band+loudness difference vs preceding up-to-4-bar window
        val novelties = FloatArray(barCount)
        for (b in 1 until barCount) {
            val wStart = max(0, b - 4)
            var avgB = 0f; var avgM = 0f; var avgH = 0f; var avgDb = 0f
            val cnt = (b - wStart).toFloat()
            for (j in wStart until b) {
                avgB += rawBass[j]; avgM += rawMid[j]; avgH += rawHigh[j]; avgDb += rawRmsDb[j]
            }
            avgB /= cnt; avgM /= cnt; avgH /= cnt; avgDb /= cnt
            val bandDelta = abs(rawBass[b] - avgB) + abs(rawMid[b] - avgM) + abs(rawHigh[b] - avgH)
            val dbDelta = abs(rawRmsDb[b] - avgDb) / 24f
            novelties[b] = (bandDelta * 0.7f + dbDelta * 0.3f).coerceIn(0f, 1f)
        }

        // Label sections relative to bodyRmsDb and position
        val bars = ArrayList<BarProfile>(barCount)
        for (b in 0 until barCount) {
            val rel = b.toFloat() / max(1, barCount - 1).toFloat()
            val db = rawRmsDb[b]
            val section = when {
                rel < 0.22f && db < bodyRmsDb - 2.5f -> TrackSection.INTRO
                rel > 0.78f && db < bodyRmsDb - 2.0f -> TrackSection.OUTRO
                db < bodyRmsDb - 5.0f -> TrackSection.BREAKDOWN
                b > 0 && novelties[b] > 0.25f && db >= bodyRmsDb - 4.0f -> TrackSection.BUILD
                else -> TrackSection.MAIN
            }
            bars.add(
                BarProfile(
                    barIndex = b,
                    startFrame = barStarts[b],
                    endFrame = barEnds[b],
                    rmsDb = db,
                    bassEnergy = rawBass[b],
                    midEnergy = rawMid[b],
                    highEnergy = rawHigh[b],
                    vocalScore = rawVocal[b],
                    novelty = novelties[b],
                    section = section,
                ),
            )
        }

        val suggestedIn = pickSuggestedMixInBar(bars)
        val suggestedOut = pickSuggestedMixOutBar(bars)

        return TrackStructureProfile(
            trackHash = trackHash,
            gridSignature = sig,
            bodyRmsDb = bodyRmsDb,
            suggestedMixInBar = suggestedIn,
            suggestedMixOutBar = suggestedOut,
            bars = bars,
        )
    }

    private fun pickSuggestedMixInBar(bars: List<BarProfile>): Int {
        if (bars.size <= 4) return 0
        val maxCandidate = max(0, ((bars.size - 1) * 0.35f).toInt())
        var bestBar = 0
        var bestScore = Float.NEGATIVE_INFINITY
        var bar = 0
        while (bar <= maxCandidate) {
            val b = bars[bar]
            val audible = if (b.rmsDb > SILENCE_DB) 1.0f else -5.0f
            val bassBonus = b.bassEnergy * 1.2f
            val vocalPenalty = b.vocalScore * 2.0f
            val earlierBonus = (1f - bar.toFloat() / max(1, maxCandidate).toFloat()) * 0.3f
            val score = audible + bassBonus + earlierBonus - vocalPenalty
            if (score > bestScore) {
                bestScore = score
                bestBar = bar
            }
            bar += 4
        }
        return bestBar
    }

    private fun pickSuggestedMixOutBar(bars: List<BarProfile>): Int {
        if (bars.size <= 4) return 0
        val minCandidate = ((bars.size * 0.60f).toInt() / 4) * 4
        val lastBar = bars.lastIndex
        var bestBar = minCandidate.coerceIn(0, lastBar)
        var bestScore = Float.NEGATIVE_INFINITY
        var bar = minCandidate.coerceIn(0, lastBar)
        while (bar <= lastBar) {
            val b = bars[bar]
            val audible = if (b.rmsDb > SILENCE_DB) 1.2f else -6.0f
            val sectionBonus = when (b.section) {
                TrackSection.OUTRO -> 1.1f
                TrackSection.BREAKDOWN -> 0.8f
                else -> 0.0f
            }
            val vocalPenalty = b.vocalScore * 2.2f
            val tailBonus = if (bars.size - bar >= 8) 0.5f else -0.4f
            val score = audible + sectionBonus + tailBonus - vocalPenalty
            if (score > bestScore) {
                bestScore = score
                bestBar = bar
            }
            bar += 4
        }
        return bestBar
    }

    fun saveToFile(profile: TrackStructureProfile, file: File) {
        file.parentFile?.mkdirs()
        DataOutputStream(BufferedOutputStream(FileOutputStream(file))).use { out ->
            out.writeInt(MAGIC)
            out.writeInt(FORMAT_VERSION)
            out.writeUTF(profile.trackHash)
            out.writeUTF(profile.gridSignature)
            out.writeFloat(profile.bodyRmsDb)
            out.writeInt(profile.suggestedMixInBar)
            out.writeInt(profile.suggestedMixOutBar)
            out.writeInt(profile.bars.size)
            for (b in profile.bars) {
                out.writeInt(b.barIndex)
                out.writeLong(b.startFrame)
                out.writeLong(b.endFrame)
                out.writeFloat(b.rmsDb)
                out.writeFloat(b.bassEnergy)
                out.writeFloat(b.midEnergy)
                out.writeFloat(b.highEnergy)
                out.writeFloat(b.vocalScore)
                out.writeFloat(b.novelty)
                out.writeByte(b.section.ordinal)
            }
            out.flush()
        }
    }

    fun loadFromFile(
        expectedTrackHash: String,
        expectedGridSignature: String,
        file: File,
    ): TrackStructureProfile? {
        if (!file.exists() || file.length() < 24L) return null
        return try {
            DataInputStream(BufferedInputStream(FileInputStream(file))).use { inp ->
                if (inp.readInt() != MAGIC) return null
                if (inp.readInt() != FORMAT_VERSION) return null
                val hash = inp.readUTF()
                val sig = inp.readUTF()
                if (hash != expectedTrackHash || sig != expectedGridSignature) return null
                val bodyDb = inp.readFloat()
                val mixIn = inp.readInt()
                val mixOut = inp.readInt()
                val count = inp.readInt()
                if (count <= 0 || count > 10_000) return null
                val sections = TrackSection.entries
                val bars = ArrayList<BarProfile>(count)
                for (i in 0 until count) {
                    val idx = inp.readInt()
                    val sf = inp.readLong()
                    val ef = inp.readLong()
                    val rms = inp.readFloat()
                    val bass = inp.readFloat()
                    val mid = inp.readFloat()
                    val high = inp.readFloat()
                    val voc = inp.readFloat()
                    val nov = inp.readFloat()
                    val secOrd = inp.readUnsignedByte().coerceIn(0, sections.lastIndex)
                    bars.add(BarProfile(idx, sf, ef, rms, bass, mid, high, voc, nov, sections[secOrd]))
                }
                TrackStructureProfile(hash, sig, bodyDb, mixIn, mixOut, bars)
            }
        } catch (_: Throwable) {
            null
        }
    }
}
