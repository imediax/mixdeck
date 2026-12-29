package com.mixdeck.dj.analysis

import com.mixdeck.dj.model.BeatGrid
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

class TrackStructureAnalyzerTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun distinguishesLoudBodyCenterVocalsAndQuietOutro() {
        val sr = 44100
        val framesPerBar = sr * 2
        val totalBars = 32
        val pcm = tempFolder.newFile("structured.pcm")
        writeSyntheticStructuredTrack(pcm, totalBars, framesPerBar, sr)

        val grid = BeatGrid(bpm = 120.0, downbeatFrame = 0L)
        val profile = TrackStructureAnalyzer.analyzeFile("hash1", pcm, grid, sr)

        assertEquals(totalBars, profile.bars.size)
        val vocalBodyAvg = profile.bars.subList(8, 24).map { it.vocalScore }.average()
        val outroVocalAvg = profile.bars.subList(24, 32).map { it.vocalScore }.average()
        assertTrue("Expected vocal body ($vocalBodyAvg) > outro ($outroVocalAvg)", vocalBodyAvg > outroVocalAvg + 0.12)
        assertTrue("Suggested mix-in bar (${profile.suggestedMixInBar}) should be in first 35%", profile.suggestedMixInBar in 0..11)
        assertTrue("Suggested mix-out bar (${profile.suggestedMixOutBar}) should be in outro/tail", profile.suggestedMixOutBar >= 20)
        assertTrue("Body RMS should reflect loud body (-20..-3 dBFS), got ${profile.bodyRmsDb}", profile.bodyRmsDb in -20f..-3f)

        val cacheFile = tempFolder.newFile("hash1.struct")
        TrackStructureAnalyzer.saveToFile(profile, cacheFile)
        val reloaded = TrackStructureAnalyzer.loadFromFile("hash1", profile.gridSignature, cacheFile)
        assertNotNull(reloaded)
        assertEquals(profile.bars.size, reloaded!!.bars.size)
        assertEquals(profile.suggestedMixOutBar, reloaded.suggestedMixOutBar)
        assertNull(TrackStructureAnalyzer.loadFromFile("hash1", "different_grid", cacheFile))
    }

    @Test
    fun handlesShortTrackWithSilentTailSafely() {
        val sr = 44100
        val framesPerBar = sr * 2
        val pcm = tempFolder.newFile("short_silent_tail.pcm")
        writeSyntheticStructuredTrack(pcm, totalBars = 12, framesPerBar = framesPerBar, sr = sr, silentLastBars = 2)

        val grid = BeatGrid(bpm = 120.0, downbeatFrame = 0L)
        val profile = TrackStructureAnalyzer.analyzeFile("short", pcm, grid, sr)

        assertTrue(profile.bars.isNotEmpty())
        assertTrue(profile.suggestedMixInBar in 0 until profile.bars.size)
        assertTrue(profile.suggestedMixOutBar in 0 until profile.bars.size)
        assertTrue(profile.bars.all { it.startFrame >= 0L && it.endFrame <= pcm.length() / 4L })
    }

    private fun writeSyntheticStructuredTrack(
        outFile: File,
        totalBars: Int,
        framesPerBar: Int,
        sr: Int,
        silentLastBars: Int = 0,
    ) {
        val buf = ByteBuffer.allocate(framesPerBar * 4).order(ByteOrder.LITTLE_ENDIAN)
        FileOutputStream(outFile).use { fos ->
            for (bar in 0 until totalBars) {
                buf.clear()
                val isSilent = bar >= totalBars - silentLastBars
                val isIntro = bar < 8
                val isVocalBody = bar in 8 until 24
                for (i in 0 until framesPerBar) {
                    val sampleIdx = bar * framesPerBar + i
                    val t = sampleIdx.toDouble() / sr
                    val (l, r) = when {
                        isSilent -> 0.0 to 0.0
                        isIntro -> {
                            val bass = 0.22 * sin(2.0 * PI * 80.0 * t)
                            bass to bass
                        }
                        isVocalBody -> {
                            val bass = 0.30 * sin(2.0 * PI * 80.0 * t)
                            val vocal = 0.35 * sin(2.0 * PI * 700.0 * t) + 0.22 * sin(2.0 * PI * 1400.0 * t)
                            val sum = bass + vocal
                            sum to sum
                        }
                        else -> {
                            // Wide out-of-phase pads + gentle bass (low center dominance, low vocal score)
                            val bass = 0.20 * sin(2.0 * PI * 80.0 * t)
                            val pad = 0.16 * sin(2.0 * PI * 260.0 * t) + 0.10 * sin(2.0 * PI * 3800.0 * t)
                            (bass + pad) to (bass - pad)
                        }
                    }
                    buf.putShort((l.coerceIn(-1.0, 1.0) * 32767.0).roundToInt().toShort())
                    buf.putShort((r.coerceIn(-1.0, 1.0) * 32767.0).roundToInt().toShort())
                }
                fos.write(buf.array())
            }
        }
    }
}
