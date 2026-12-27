package com.mixdeck.dj.analysis

import org.junit.Assert.assertArrayEquals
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

    @Test
    fun sanitizeAacCsd0TrimsZeroPaddingCorrectly() {
        // 25-byte zero-padded HE-AAC SBR config matching real Galaxy A33 files (AOT=5, 22050Hz, ch=2, ext=44100Hz, extAOT=2)
        val paddedHeAac = ByteArray(25)
        paddedHeAac[0] = 0x2B.toByte()
        paddedHeAac[1] = 0x92.toByte()
        paddedHeAac[2] = 0x08.toByte()
        assertArrayEquals(
            byteArrayOf(0x2B.toByte(), 0x92.toByte(), 0x08.toByte(), 0x00),
            FragmentedMp4Demuxer.sanitizeAacCsd0(paddedHeAac),
        )
        assertEquals(22050, FragmentedMp4Demuxer.coreSampleRateFromAacCsd0(paddedHeAac, 44100))

        // Standard 2-byte AAC-LC (AOT=2, 44100Hz, ch=2 -> 0x12 0x10) remains unchanged
        val standardLc = byteArrayOf(0x12, 0x10)
        assertArrayEquals(standardLc, FragmentedMp4Demuxer.sanitizeAacCsd0(standardLc))

        // Zero-padded AAC-LC trims cleanly back to 2 bytes
        val paddedLc = byteArrayOf(0x12, 0x10, 0x00, 0x00, 0x00, 0x00)
        assertArrayEquals(standardLc, FragmentedMp4Demuxer.sanitizeAacCsd0(paddedLc))
    }

    @Test
    fun parseSyntheticDashFragmentedMp4() {
        fun box(type: String, payload: ByteArray): ByteArray {
            val out = ByteBuffer.allocate(8 + payload.size).order(ByteOrder.BIG_ENDIAN)
            out.putInt(8 + payload.size)
            out.put(type.toByteArray(Charsets.ISO_8859_1))
            out.put(payload)
            return out.array()
        }

        fun concat(vararg parts: ByteArray): ByteArray {
            val total = parts.sumOf { it.size }
            val out = ByteArray(total)
            var off = 0
            for (p in parts) {
                System.arraycopy(p, 0, out, off, p.size)
                off += p.size
            }
            return out
        }

        val ftyp = box("ftyp", concat("dash".toByteArray(), byteArrayOf(0, 0, 0, 0), "iso6mp41".toByteArray()))

        // 25-byte zero-padded HE-AAC AudioSpecificConfig inside esds
        val rawAsc = ByteArray(25).also {
            it[0] = 0x2B.toByte()
            it[1] = 0x92.toByte()
            it[2] = 0x08.toByte()
        }
        val decSpec = concat(byteArrayOf(0x05, rawAsc.size.toByte()), rawAsc)
        val decCfgBody = concat(byteArrayOf(0x40, 0x15), ByteArray(11), decSpec)
        val decCfg = concat(byteArrayOf(0x04, decCfgBody.size.toByte()), decCfgBody)
        val esBody = concat(byteArrayOf(0x00, 0x01, 0x00), decCfg, byteArrayOf(0x06, 0x01, 0x02))
        val esds = box("esds", concat(ByteArray(4), byteArrayOf(0x03, esBody.size.toByte()), esBody))

        val mp4aHeader = ByteBuffer.allocate(28).order(ByteOrder.BIG_ENDIAN)
        mp4aHeader.position(6); mp4aHeader.putShort(1) // dataRefIndex
        mp4aHeader.position(16); mp4aHeader.putShort(2) // channels
        mp4aHeader.putShort(16) // sampleSize
        mp4aHeader.position(24); mp4aHeader.putInt(44100 shl 16) // 44100.0 fixed-point
        val mp4a = box("mp4a", concat(mp4aHeader.array(), esds))
        val stsd = box("stsd", concat(ByteArray(4), byteArrayOf(0, 0, 0, 1), mp4a))
        val stbl = box("stbl", stsd)
        val minf = box("minf", stbl)
        val hdlr = box("hdlr", concat(ByteArray(8), "soun".toByteArray(), ByteArray(12)))
        val mdhd = box("mdhd", ByteBuffer.allocate(24).order(ByteOrder.BIG_ENDIAN).also {
            it.putInt(0); it.putInt(0); it.putInt(0); it.putInt(44100); it.putInt(0); it.putInt(0)
        }.array())
        val mdia = box("mdia", concat(mdhd, hdlr, minf))
        val tkhd = box("tkhd", ByteBuffer.allocate(84).order(ByteOrder.BIG_ENDIAN).also {
            it.putInt(12, 1) // trackId = 1
        }.array())
        val trak = box("trak", concat(tkhd, mdia))
        val trex = box("trex", ByteBuffer.allocate(24).order(ByteOrder.BIG_ENDIAN).also {
            it.putInt(4, 1) // trackId = 1
            it.putInt(12, 2048) // defaultSampleDuration
        }.array())
        val mvex = box("mvex", trex)
        val moov = box("moov", concat(mvex, trak))

        val s1 = ByteArray(12) { (it + 1).toByte() }
        val s2 = ByteArray(16) { (it + 21).toByte() }
        val s3 = ByteArray(8) { (it + 51).toByte() }
        val mdatPayload = concat(s1, s2, s3)

        val tfhd = box("tfhd", ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).also {
            it.putInt(0, 0) // flags
            it.putInt(4, 1) // trackId = 1
        }.array())
        val tfdt = box("tfdt", ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).also {
            it.putInt(0, 0) // v0
            it.putInt(4, 44100) // baseMediaDecodeTime = 1.0s
        }.array())
        // Build trun with flags 0x000201 (dataOffset + sampleSize)
        val trunHeader = ByteBuffer.allocate(24).order(ByteOrder.BIG_ENDIAN).apply {
            putInt(0x000201)
            putInt(3) // 3 samples
            putInt(0) // placeholder dataOffset from moof start
            putInt(s1.size)
            putInt(s2.size)
            putInt(s3.size)
        }.array()
        val trun = box("trun", trunHeader)
        val traf = box("traf", concat(tfhd, tfdt, trun))
        val mfhd = box("mfhd", ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).array())
        val moofTemplate = box("moof", concat(mfhd, traf))
        val moofOffset = ftyp.size + moov.size
        val mdatPayloadOffset = moofOffset + moofTemplate.size + 8
        // Patch trun dataOffset relative to moofStart
        val dataOffsetFieldPos = moofTemplate.size - 16
        ByteBuffer.wrap(moofTemplate).order(ByteOrder.BIG_ENDIAN).putInt(dataOffsetFieldPos, moofTemplate.size + 8)
        val mdat = box("mdat", mdatPayload)

        val fullFile = concat(ftyp, moov, moofTemplate, mdat)
        val parsed = FragmentedMp4Demuxer.parse(ByteArrayByteSource(fullFile))
        assertNotNull(parsed)
        assertEquals("audio/mp4a-latm", parsed!!.mime)
        assertEquals(22050, parsed.sampleRate)
        assertEquals(2, parsed.channels)
        assertArrayEquals(byteArrayOf(0x2B.toByte(), 0x92.toByte(), 0x08.toByte(), 0x00), parsed.csd0)
        assertEquals(3, parsed.samples.size)

        assertEquals(mdatPayloadOffset.toLong(), parsed.samples[0].fileOffset)
        assertEquals(12, parsed.samples[0].size)
        assertEquals(1_000_000L, parsed.samples[0].ptsUs)

        assertEquals((mdatPayloadOffset + 12).toLong(), parsed.samples[1].fileOffset)
        assertEquals(16, parsed.samples[1].size)
        assertEquals(((44100L + 2048L) * 1_000_000L) / 44100L, parsed.samples[1].ptsUs)

        assertEquals((mdatPayloadOffset + 28).toLong(), parsed.samples[2].fileOffset)
        assertEquals(8, parsed.samples[2].size)
    }
}
