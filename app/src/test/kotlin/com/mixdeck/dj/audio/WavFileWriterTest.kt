package com.mixdeck.dj.audio

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

class WavFileWriterTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun writesValidHeaderExactLengthAndSampleRoundTrip() {
        val out = tempFolder.newFile("test_rec.wav")
        val frames = 44100
        val samples = ShortArray(frames * 2)
        for (i in 0 until frames) {
            samples[i * 2] = (i % 10000).toShort()
            samples[i * 2 + 1] = (-(i % 10000)).toShort()
        }

        WavFileWriter(out).use { writer ->
            writer.writePcm16(samples, samples.size)
            assertEquals(frames.toLong(), writer.totalFramesWritten)
        }

        assertEquals(44L + frames * 4L, out.length())
        RandomAccessFile(out, "r").use { raf ->
            val hdr = ByteArray(44)
            raf.readFully(hdr)
            assertEquals("RIFF", String(hdr, 0, 4, Charsets.US_ASCII))
            assertEquals("WAVE", String(hdr, 8, 4, Charsets.US_ASCII))
            assertEquals("data", String(hdr, 36, 4, Charsets.US_ASCII))
            val bb = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals(36 + frames * 4, bb.getInt(4))
            assertEquals(44100, bb.getInt(24))
            assertEquals(frames * 4, bb.getInt(40))

            // Verify sample 1234 round-trip
            raf.seek(44L + 1234L * 4L)
            val sBytes = ByteArray(4)
            raf.readFully(sBytes)
            val sb = ByteBuffer.wrap(sBytes).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals(1234.toShort(), sb.getShort(0))
            assertEquals((-1234).toShort(), sb.getShort(2))
        }
    }
}
