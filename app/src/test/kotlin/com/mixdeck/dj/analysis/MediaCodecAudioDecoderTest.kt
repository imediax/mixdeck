package com.mixdeck.dj.analysis

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class MediaCodecAudioDecoderTest {

    private fun buildWav(sampleRate: Int, channels: Int, bitsPerSample: Int, frames: Int, extraJunkChunk: Boolean = false): ByteArray {
        val bytesPerSample = bitsPerSample / 8
        val dataSize = frames * channels * bytesPerSample
        val junkSize = if (extraJunkChunk) 12 else 0
        val junkTotal = if (extraJunkChunk) 8 + junkSize else 0
        val totalSize = 12 + 24 + junkTotal + 8 + dataSize
        val buf = ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("RIFF".toByteArray(Charsets.US_ASCII))
        buf.putInt(totalSize - 8)
        buf.put("WAVE".toByteArray(Charsets.US_ASCII))
        buf.put("fmt ".toByteArray(Charsets.US_ASCII))
        buf.putInt(16)
        buf.putShort(1) // PCM
        buf.putShort(channels.toShort())
        buf.putInt(sampleRate)
        buf.putInt(sampleRate * channels * bytesPerSample)
        buf.putShort((channels * bytesPerSample).toShort())
        buf.putShort(bitsPerSample.toShort())
        if (extraJunkChunk) {
            buf.put("JUNK".toByteArray(Charsets.US_ASCII))
            buf.putInt(junkSize)
            buf.put(ByteArray(junkSize))
        }
        buf.put("data".toByteArray(Charsets.US_ASCII))
        buf.putInt(dataSize)
        repeat(dataSize) { buf.put(0) }
        return buf.array()
    }

    @Test
    fun parseValid16BitStereoWavWithJunkChunk() {
        val wav = buildWav(sampleRate = 48000, channels = 2, bitsPerSample = 16, frames = 1000, extraJunkChunk = true)
        val info = WavHeaderParser.parse(ByteArrayInputStream(wav))
        assertNotNull(info)
        assertEquals(1, info!!.audioFormat)
        assertEquals(2, info.channels)
        assertEquals(48000, info.sampleRate)
        assertEquals(16, info.bitsPerSample)
        assertEquals(4000L, info.dataSize)
    }

    @Test
    fun parseValid24BitMonoWav() {
        val wav = buildWav(sampleRate = 44100, channels = 1, bitsPerSample = 24, frames = 512)
        val info = WavHeaderParser.parse(ByteArrayInputStream(wav))
        assertNotNull(info)
        assertEquals(1, info!!.channels)
        assertEquals(24, info.bitsPerSample)
        assertEquals(512L * 3L, info.dataSize)
    }

    @Test
    fun rejectNonWavInput() {
        val mp3Like = "ID3\u0003\u0000\u0000\u0000\u0000\u0000\u0000junkbytes".toByteArray(Charsets.US_ASCII)
        assertNull(WavHeaderParser.parse(ByteArrayInputStream(mp3Like)))
    }

    @Test
    fun resamplerConverts48kHzTo44kHzWithExactRatioAndFrequency() {
        val srcRate = 48000
        val dstRate = 44100
        val inFrames = 48000 // 1.0s
        val freq = 440.0
        val stereo = FloatArray(inFrames * 2)
        for (i in 0 until inFrames) {
            val s = (0.5 * sin(2.0 * PI * freq * i / srcRate)).toFloat()
            stereo[i * 2] = s
            stereo[i * 2 + 1] = s
        }

        val resampler = StreamingPcmResampler(srcRate, dstRate)
        val out = ByteArrayOutputStream()
        // Process in chunks to test boundary continuity
        var pos = 0
        while (pos < inFrames) {
            val n = minOf(2048, inFrames - pos)
            val slice = stereo.copyOfRange(pos * 2, (pos + n) * 2)
            resampler.processStereoFloats(slice, n) { b, len -> out.write(b, 0, len) }
            pos += n
        }

        assertTrue("Expected ~44100 frames, got ${resampler.framesWritten}", abs(resampler.framesWritten - 44100L) <= 2L)

        // Verify 440 Hz tone zero-crossings match expected ~880 crossings/sec
        val pcmBytes = out.toByteArray()
        val sb = ByteBuffer.wrap(pcmBytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        var zeroCrossings = 0
        var prev = sb.get(0).toInt()
        for (f in 1 until (pcmBytes.size / 4)) {
            val cur = sb.get(f * 2).toInt()
            if ((prev < 0 && cur >= 0) || (prev > 0 && cur <= 0)) {
                zeroCrossings++
            }
            prev = cur
        }
        assertTrue("Expected ~880 zero crossings for 440Hz, got $zeroCrossings", abs(zeroCrossings - 880) <= 4)
    }

    @Test
    fun monoWavUpmixesIdenticallyToStereo() {
        val info = WavFormatInfo(audioFormat = 1, channels = 1, sampleRate = 44100, bitsPerSample = 16, dataOffset = 44L, dataSize = 4L)
        val src = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putShort(16384).putShort(-16384).array()
        val dst = FloatArray(4)
        MediaCodecAudioDecoder.convertWavBytesToStereoFloats(src, 2, info, dst)
        assertEquals(0.5f, dst[0], 0.001f)
        assertEquals(0.5f, dst[1], 0.001f)
        assertEquals(-0.5f, dst[2], 0.001f)
        assertEquals(-0.5f, dst[3], 0.001f)
    }
}
