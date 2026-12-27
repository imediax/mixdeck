package com.mixdeck.dj.stems

import com.mixdeck.dj.audio.WavFileWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

class OverlapAddProcessorTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun exactLengthAndSeamlessReconstructionAcrossMultipleChunks() {
        // Use scaled-down chunk parameters so test runs in <1s while exercising exact 3.5-chunk seam logic
        val nSamples = 1000
        val overlap = 250
        val totalFrames = 2625 // 3.5 chunks across seams

        val pcm = tempFolder.newFile("input.pcm")
        val origL = ShortArray(totalFrames)
        val origR = ShortArray(totalFrames)
        val buf = ByteBuffer.allocate(totalFrames * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until totalFrames) {
            val l = (0.7 * sin(2.0 * PI * 440.0 * i / 44100.0) * 32767.0).roundToInt().toShort()
            val r = (0.6 * sin(2.0 * PI * 660.0 * i / 44100.0) * 32767.0).roundToInt().toShort()
            origL[i] = l; origR[i] = r
            buf.putShort(l); buf.putShort(r)
        }
        FileOutputStream(pcm).use { it.write(buf.array()) }

        val stemFiles = listOf("drums.wav", "bass.wav", "other.wav", "vocals.wav").map { tempFolder.newFile(it) }
        val scales = floatArrayOf(0.5f, 0.25f, 0.75f, 1.0f)

        val written = OverlapAddProcessor.process(
            pcmFile = pcm,
            outputWavFiles = stemFiles,
            nSamples = nSamples,
            overlap = overlap,
            inferChunk = { mixPlanar ->
                val out = FloatArray(4 * 2 * nSamples)
                for (s in 0 until 4) {
                    val sc = scales[s]
                    val base = s * 2 * nSamples
                    for (i in 0 until nSamples) {
                        out[base + i] = mixPlanar[i] * sc
                        out[base + nSamples + i] = mixPlanar[nSamples + i] * sc
                    }
                }
                out
            },
        )

        assertEquals(totalFrames.toLong(), written)

        // Verify all 4 WAVs have exact totalFrames and match original*scale within +-2 LSB across every seam & tail!
        for (s in 0 until 4) {
            val f = stemFiles[s]
            assertEquals(44L + totalFrames * 4L, f.length())
            RandomAccessFile(f, "r").use { raf ->
                raf.seek(44L)
                val raw = ByteArray(totalFrames * 4)
                raf.readFully(raw)
                val sb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                for (i in 0 until totalFrames) {
                    val expL = (origL[i] / 32768f * scales[s] * 32767f).roundToInt()
                    val expR = (origR[i] / 32768f * scales[s] * 32767f).roundToInt()
                    val actL = sb.get(i * 2).toInt()
                    val actR = sb.get(i * 2 + 1).toInt()
                    assertTrue("Stem $s L mismatch at frame $i: act=$actL exp=$expL", abs(actL - expL) <= 2)
                    assertTrue("Stem $s R mismatch at frame $i: act=$actR exp=$expR", abs(actR - expR) <= 2)
                }
            }
        }
    }

    @Test
    fun exactFrameCountWhenFinalTailIsShorterThanOverlap() {
        // Reproduces exact bug on 24s (1,058,400 frame) tracks: 3*750=2250, 2250+1000>2400 -> must NOT emit extra duplicate chunk!
        val nSamples = 1000
        val overlap = 250
        val totalFrames = 2400

        val pcm = tempFolder.newFile("tail_short.pcm")
        FileOutputStream(pcm).use { it.write(ByteArray(totalFrames * 4)) }
        val stemFiles = listOf("d2.wav", "b2.wav", "o2.wav", "v2.wav").map { tempFolder.newFile(it) }
        var chunkCalls = 0

        val written = OverlapAddProcessor.process(
            pcmFile = pcm,
            outputWavFiles = stemFiles,
            nSamples = nSamples,
            overlap = overlap,
            inferChunk = {
                chunkCalls++
                FloatArray(4 * 2 * nSamples)
            },
        )

        assertEquals("Expected exactly 3 chunks (0..1000, 750..1750, 1500..2400)", 3, chunkCalls)
        assertEquals(totalFrames.toLong(), written)
        stemFiles.forEach { assertEquals(44L + totalFrames * 4L, it.length()) }
    }

    @Test
    fun windowedSliceAtNonZeroStartMatchesSourceExactly() {
        val nSamples = 1000
        val overlap = 250
        val totalFrames = 5000
        val startFrame = 1234L
        val frameCount = 2100L

        val pcm = tempFolder.newFile("window_src.pcm")
        val origL = ShortArray(totalFrames)
        val origR = ShortArray(totalFrames)
        val buf = ByteBuffer.allocate(totalFrames * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until totalFrames) {
            val l = (0.65 * sin(2.0 * PI * 330.0 * i / 44100.0) * 32767.0).roundToInt().toShort()
            val r = (0.55 * sin(2.0 * PI * 550.0 * i / 44100.0) * 32767.0).roundToInt().toShort()
            origL[i] = l; origR[i] = r
            buf.putShort(l); buf.putShort(r)
        }
        FileOutputStream(pcm).use { it.write(buf.array()) }

        val stemFiles = listOf("wd.wav", "wb.wav", "wo.wav", "wv.wav").map { tempFolder.newFile(it) }
        val scales = floatArrayOf(0.4f, 0.2f, 0.8f, 1.0f)

        val written = OverlapAddProcessor.process(
            pcmFile = pcm,
            outputWavFiles = stemFiles,
            nSamples = nSamples,
            overlap = overlap,
            startFrame = startFrame,
            frameCount = frameCount,
            inferChunk = { mixPlanar ->
                val out = FloatArray(4 * 2 * nSamples)
                for (s in 0 until 4) {
                    val sc = scales[s]
                    val base = s * 2 * nSamples
                    for (i in 0 until nSamples) {
                        out[base + i] = mixPlanar[i] * sc
                        out[base + nSamples + i] = mixPlanar[nSamples + i] * sc
                    }
                }
                out
            },
        )

        assertEquals(frameCount, written)
        for (s in 0 until 4) {
            val f = stemFiles[s]
            assertEquals(44L + frameCount * 4L, f.length())
            RandomAccessFile(f, "r").use { raf ->
                raf.seek(44L)
                val raw = ByteArray(frameCount.toInt() * 4)
                raf.readFully(raw)
                val sb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                for (i in 0 until frameCount.toInt()) {
                    val srcIdx = startFrame.toInt() + i
                    val expL = (origL[srcIdx] / 32768f * scales[s] * 32767f).roundToInt()
                    val expR = (origR[srcIdx] / 32768f * scales[s] * 32767f).roundToInt()
                    assertTrue("Stem $s L mismatch at $i", abs(sb.get(i * 2).toInt() - expL) <= 2)
                    assertTrue("Stem $s R mismatch at $i", abs(sb.get(i * 2 + 1).toInt() - expR) <= 2)
                }
            }
        }
    }

    @Test
    fun windowedSliceShorterThanSingleChunkAndClampedToEnd() {
        val nSamples = 1000
        val overlap = 250
        val totalFrames = 2000
        val startFrame = 1500L
        val requested = 800L // clamps to 500 frames remaining

        val pcm = tempFolder.newFile("window_clamp.pcm")
        val origL = ShortArray(totalFrames)
        val buf = ByteBuffer.allocate(totalFrames * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until totalFrames) {
            val l = (0.5 * sin(2.0 * PI * 440.0 * i / 44100.0) * 32767.0).roundToInt().toShort()
            origL[i] = l
            buf.putShort(l); buf.putShort(l)
        }
        FileOutputStream(pcm).use { it.write(buf.array()) }

        val stemFiles = listOf("cd.wav", "cb.wav", "co.wav", "cv.wav").map { tempFolder.newFile(it) }
        var chunkCalls = 0
        val written = OverlapAddProcessor.process(
            pcmFile = pcm,
            outputWavFiles = stemFiles,
            nSamples = nSamples,
            overlap = overlap,
            startFrame = startFrame,
            frameCount = requested,
            inferChunk = { mixPlanar ->
                chunkCalls++
                val out = FloatArray(4 * 2 * nSamples)
                for (s in 0 until 4) {
                    val base = s * 2 * nSamples
                    for (i in 0 until nSamples) {
                        out[base + i] = mixPlanar[i]
                        out[base + nSamples + i] = mixPlanar[nSamples + i]
                    }
                }
                out
            },
        )

        assertEquals(1, chunkCalls)
        assertEquals(500L, written)
        stemFiles.forEach { f ->
            assertEquals(44L + 500L * 4L, f.length())
            RandomAccessFile(f, "r").use { raf ->
                raf.seek(44L)
                val raw = ByteArray(500 * 4)
                raf.readFully(raw)
                val sb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                for (i in 0 until 500) {
                    val exp = (origL[1500 + i] / 32768f * 32767f).roundToInt()
                    assertTrue("Clamped sample mismatch at $i", abs(sb.get(i * 2).toInt() - exp) <= 2)
                }
            }
        }
    }
}
