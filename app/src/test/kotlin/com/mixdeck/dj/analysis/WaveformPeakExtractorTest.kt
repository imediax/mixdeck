package com.mixdeck.dj.analysis

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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

class WaveformPeakExtractorTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun writeSinePcm(file: File, freqHz: Double, durSec: Double = 1.0, sr: Int = 44100) {
        val frames = (durSec * sr).toInt()
        val buf = ByteBuffer.allocate(frames * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames) {
            val s = (0.7 * sin(2.0 * PI * freqHz * i / sr) * 32767.0).roundToInt().toShort()
            buf.putShort(s)
            buf.putShort(s)
        }
        FileOutputStream(file).use { it.write(buf.array()) }
    }

    @Test
    fun isolatesBassAndHighBandsAndRoundTripsBinaryCache() {
        val bassFile = tempFolder.newFile("bass100.pcm")
        writeSinePcm(bassFile, 100.0)
        val bassPeaks = WaveformPeakExtractor.extractFromStereoPcm("h1", bassFile)
        val avgBassLow = bassPeaks.bass.drop(10).map { it.toInt() and 0xFF }.average()
        val avgBassHigh = bassPeaks.high.drop(10).map { it.toInt() and 0xFF }.average()
        assertTrue("100Hz tone should dominate bass ($avgBassLow vs $avgBassHigh)", avgBassLow > avgBassHigh * 4.0)

        val highFile = tempFolder.newFile("high8000.pcm")
        writeSinePcm(highFile, 8000.0)
        val highPeaks = WaveformPeakExtractor.extractFromStereoPcm("h2", highFile)
        val avgHighLow = highPeaks.bass.drop(10).map { it.toInt() and 0xFF }.average()
        val avgHighTop = highPeaks.high.drop(10).map { it.toInt() and 0xFF }.average()
        assertTrue("8000Hz tone should dominate high ($avgHighTop vs $avgHighLow)", avgHighTop > avgHighLow * 4.0)

        val saved = tempFolder.newFile("cached.peaks")
        WaveformPeakExtractor.saveToFile(bassPeaks, saved)
        val loaded = WaveformPeakExtractor.loadFromFile("h1", saved)
        assertNotNull(loaded)
        assertEquals(bassPeaks.peakCount, loaded!!.peakCount)
        assertEquals(bassPeaks.bass[20], loaded.bass[20])
    }
}
