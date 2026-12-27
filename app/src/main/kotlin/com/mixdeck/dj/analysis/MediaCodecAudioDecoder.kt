package com.mixdeck.dj.analysis

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.util.Log
import com.mixdeck.dj.model.AudioConstants
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToInt

data class WavFormatInfo(
    val audioFormat: Int, // 1 = PCM, 3 = IEEE float
    val channels: Int,
    val sampleRate: Int,
    val bitsPerSample: Int,
    val dataOffset: Long,
    val dataSize: Long,
)

data class DecodedPcmResult(
    val pcmFile: File,
    val totalFrames: Long,
)

/**
 * Pure Kotlin streaming WAV header parser. Safe to call in JVM unit tests.
 */
object WavHeaderParser {
    fun parse(input: InputStream): WavFormatInfo? {
        val header12 = ByteArray(12)
        if (!readFully(input, header12)) return null
        if (ascii(header12, 0, 4) != "RIFF" || ascii(header12, 8, 4) != "WAVE") return null

        var offset = 12L
        var audioFormat = 0
        var channels = 0
        var sampleRate = 0
        var bitsPerSample = 0
        var foundFmt = false

        val chunkHdr = ByteArray(8)
        while (readFully(input, chunkHdr)) {
            val id = ascii(chunkHdr, 0, 4)
            val size = readLeUInt32(chunkHdr, 4)
            offset += 8L

            if (id == "fmt ") {
                if (size < 16L) return null
                val fmtBytes = ByteArray(size.toInt())
                if (!readFully(input, fmtBytes)) return null
                audioFormat = readLeUInt16(fmtBytes, 0)
                channels = readLeUInt16(fmtBytes, 2)
                sampleRate = readLeUInt32(fmtBytes, 4).toInt()
                bitsPerSample = readLeUInt16(fmtBytes, 14)
                foundFmt = true
                offset += size
                if ((size and 1L) != 0L) {
                    if (skipFully(input, 1L) < 1L) break
                    offset += 1L
                }
            } else if (id == "data") {
                if (!foundFmt) return null
                if (channels !in 1..2 || sampleRate <= 0) return null
                if (audioFormat != 1 && audioFormat != 3) return null
                if (audioFormat == 1 && bitsPerSample !in listOf(8, 16, 24, 32)) return null
                if (audioFormat == 3 && bitsPerSample != 32) return null
                return WavFormatInfo(
                    audioFormat = audioFormat,
                    channels = channels,
                    sampleRate = sampleRate,
                    bitsPerSample = bitsPerSample,
                    dataOffset = offset,
                    dataSize = size,
                )
            } else {
                val skip = size + (size and 1L)
                if (skipFully(input, skip) < skip) return null
                offset += skip
            }
        }
        return null
    }

    private fun readFully(input: InputStream, buf: ByteArray): Boolean {
        var read = 0
        while (read < buf.size) {
            val n = input.read(buf, read, buf.size - read)
            if (n <= 0) return false
            read += n
        }
        return true
    }

    private fun skipFully(input: InputStream, bytes: Long): Long {
        var remaining = bytes
        val scratch = ByteArray(min(bytes, 4096L).toInt().coerceAtLeast(1))
        while (remaining > 0L) {
            val skipped = input.skip(remaining)
            if (skipped > 0L) {
                remaining -= skipped
            } else {
                val n = input.read(scratch, 0, min(remaining, scratch.size.toLong()).toInt())
                if (n <= 0) break
                remaining -= n
            }
        }
        return bytes - remaining
    }

    private fun ascii(b: ByteArray, off: Int, len: Int): String =
        String(b, off, len, Charsets.US_ASCII)

    private fun readLeUInt16(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8)

    private fun readLeUInt32(b: ByteArray, off: Int): Long =
        (b[off].toLong() and 0xFFL) or
            ((b[off + 1].toLong() and 0xFFL) shl 8) or
            ((b[off + 2].toLong() and 0xFFL) shl 16) or
            ((b[off + 3].toLong() and 0xFFL) shl 24)
}

/**
 * Streaming stereo linear resampler converting any sample rate (e.g. 48 kHz, 22.05 kHz)
 * into canonical 44,100 Hz interleaved stereo int16 PCM.
 */
class StreamingPcmResampler(
    private val srcRate: Int,
    private val dstRate: Int = AudioConstants.SAMPLE_RATE,
) {
    private val step: Double = srcRate.toDouble() / dstRate.toDouble()
    private var srcPos: Double = 0.0
    private var prevL: Float = 0f
    private var prevR: Float = 0f
    private var hasPrev: Boolean = false
    private var outBuf = ByteArray(8192)
    private var totalOutFrames = 0L

    val framesWritten: Long get() = totalOutFrames

    fun processStereoFloats(
        interleavedStereo: FloatArray,
        inFrames: Int,
        sink: (ByteArray, Int) -> Unit,
    ) {
        if (inFrames <= 0) return
        if (srcRate == dstRate) {
            ensureOutCapacity(inFrames * 4)
            var bi = 0
            for (i in 0 until inFrames) {
                val l = floatToInt16(interleavedStereo[i * 2])
                val r = floatToInt16(interleavedStereo[i * 2 + 1])
                outBuf[bi++] = (l and 0xFF).toByte()
                outBuf[bi++] = ((l ushr 8) and 0xFF).toByte()
                outBuf[bi++] = (r and 0xFF).toByte()
                outBuf[bi++] = ((r ushr 8) and 0xFF).toByte()
            }
            totalOutFrames += inFrames
            sink(outBuf, bi)
            return
        }

        val maxOut = ((inFrames.toDouble() / step) + 4).toInt().coerceAtLeast(16)
        ensureOutCapacity(maxOut * 4)

        var pos = srcPos
        var bi = 0
        var produced = 0
        while (pos < inFrames.toDouble()) {
            val idx0 = floor(pos).toInt()
            val frac = (pos - idx0).toFloat()

            val l0: Float
            val r0: Float
            val l1: Float
            val r1: Float

            if (idx0 < 0) {
                l0 = if (hasPrev) prevL else interleavedStereo[0]
                r0 = if (hasPrev) prevR else interleavedStereo[1]
                l1 = interleavedStereo[0]
                r1 = interleavedStereo[1]
            } else {
                l0 = interleavedStereo[idx0 * 2]
                r0 = interleavedStereo[idx0 * 2 + 1]
                val idx1 = min(idx0 + 1, inFrames - 1)
                l1 = interleavedStereo[idx1 * 2]
                r1 = interleavedStereo[idx1 * 2 + 1]
            }

            val outL = floatToInt16(l0 + (l1 - l0) * frac)
            val outR = floatToInt16(r0 + (r1 - r0) * frac)

            if (bi + 4 > outBuf.size) {
                ensureOutCapacity(outBuf.size * 2)
            }
            outBuf[bi++] = (outL and 0xFF).toByte()
            outBuf[bi++] = ((outL ushr 8) and 0xFF).toByte()
            outBuf[bi++] = (outR and 0xFF).toByte()
            outBuf[bi++] = ((outR ushr 8) and 0xFF).toByte()
            ++produced
            pos += step
        }

        prevL = interleavedStereo[(inFrames - 1) * 2]
        prevR = interleavedStereo[(inFrames - 1) * 2 + 1]
        hasPrev = true
        srcPos = pos - inFrames.toDouble()
        totalOutFrames += produced
        if (bi > 0) sink(outBuf, bi)
    }

    private fun ensureOutCapacity(needed: Int) {
        if (outBuf.size < needed) {
            outBuf = ByteArray(needed.coerceAtLeast(outBuf.size * 2))
        }
    }

    companion object {
        fun floatToInt16(sample: Float): Int {
            val clamped = sample.coerceIn(-1.0f, 1.0f)
            return (clamped * 32767f).roundToInt().coerceIn(-32768, 32767)
        }
    }
}

/**
 * Decodes local MP3/WAV SAF URIs into canonical 44,100 Hz stereo int16 PCM cache files.
 */
@Singleton
class MediaCodecAudioDecoder @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val pcmDir: File = File(context.cacheDir, "pcm").apply { mkdirs() }
    private val pinnedHashes = LinkedHashSet<String>()

    fun getCacheFile(trackHash: String): File = File(pcmDir, "$trackHash.pcm")

    fun pinHashes(hashes: Set<String>) {
        synchronized(pinnedHashes) {
            pinnedHashes.clear()
            pinnedHashes.addAll(hashes)
        }
    }

    fun decodeToCanonicalPcm(uri: Uri, trackHash: String, displayName: String): DecodedPcmResult {
        val target = getCacheFile(trackHash)
        if (target.exists() && target.length() >= AudioConstants.BYTES_PER_FRAME) {
            target.setLastModified(System.currentTimeMillis())
            return DecodedPcmResult(target, target.length() / AudioConstants.BYTES_PER_FRAME)
        }

        val tmp = File(pcmDir, "$trackHash.pcm.tmp")
        if (tmp.exists()) tmp.delete()

        val totalFrames = try {
            val wavFrames = decodeWavFastPath(uri, tmp)
            val decodedFrames = if (wavFrames != null) {
                Log.i(TAG, "Decoded '$displayName' via WAV fast path: $wavFrames frames")
                wavFrames
            } else {
                var primaryErr: Throwable? = null
                val primaryFrames = try {
                    decodeWithMediaCodec(uri, tmp, displayName)
                } catch (t: Throwable) {
                    primaryErr = t
                    Log.w(TAG, "Primary MediaCodec decode failed for '$displayName' (${t.javaClass.simpleName}: ${t.message})", t)
                    0L
                }
                if (primaryFrames > 0L) {
                    primaryFrames
                } else {
                    if (tmp.exists()) tmp.delete()
                    val fmp4Frames = try {
                        decodeFragmentedMp4Fallback(uri, tmp, displayName)
                    } catch (ft: Throwable) {
                        Log.w(TAG, "Fragmented MP4 fallback failed for '$displayName' (${ft.javaClass.simpleName}: ${ft.message})", ft)
                        throw primaryErr ?: ft
                    }
                    when {
                        fmp4Frames != null && fmp4Frames > 0L -> fmp4Frames
                        primaryErr != null -> throw primaryErr
                        else -> throw IllegalStateException("Decoded audio is empty")
                    }
                }
            }
            if (decodedFrames <= 0L) {
                throw IllegalStateException("Decoded audio is empty")
            }
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            pruneOldPcmCaches()
            decodedFrames
        } catch (t: Throwable) {
            Log.e(TAG, "decodeToCanonicalPcm failed for '$displayName'", t)
            if (tmp.exists()) tmp.delete()
            throw t
        }

        return DecodedPcmResult(target, totalFrames)
    }

    private fun decodeWavFastPath(uri: Uri, outTmp: File): Long? {
        val info = context.contentResolver.openInputStream(uri)?.use { WavHeaderParser.parse(it) } ?: return null
        val bytesPerSample = info.bitsPerSample / 8
        val srcFrameBytes = info.channels * bytesPerSample
        if (srcFrameBytes <= 0) return null

        val resampler = StreamingPcmResampler(info.sampleRate, AudioConstants.SAMPLE_RATE)
        val readBuf = ByteArray(16384 - (16384 % srcFrameBytes))
        val floatBuf = FloatArray((readBuf.size / srcFrameBytes) * 2)

        context.contentResolver.openInputStream(uri)?.use { input ->
            // Skip straight to PCM data chunk
            var skipped = 0L
            while (skipped < info.dataOffset) {
                val n = input.skip(info.dataOffset - skipped)
                if (n > 0) skipped += n else {
                    if (input.read() < 0) return null
                    skipped++
                }
            }

            BufferedOutputStream(FileOutputStream(outTmp), 65536).use { out ->
                var remaining = info.dataSize
                var leftover = 0
                while (remaining > 0L) {
                    val want = min(readBuf.size - leftover, min(remaining, Int.MAX_VALUE.toLong()).toInt())
                    val n = input.read(readBuf, leftover, want)
                    if (n <= 0) break
                    remaining -= n
                    val total = leftover + n
                    val frames = total / srcFrameBytes
                    val consumed = frames * srcFrameBytes
                    leftover = total - consumed

                    convertWavBytesToStereoFloats(readBuf, frames, info, floatBuf)
                    resampler.processStereoFloats(floatBuf, frames) { bytes, len ->
                        out.write(bytes, 0, len)
                    }
                    if (leftover > 0) {
                        System.arraycopy(readBuf, consumed, readBuf, 0, leftover)
                    }
                }
                out.flush()
            }
        } ?: return null

        return resampler.framesWritten.takeIf { it > 0L }
    }

    private fun decodeWithMediaCodec(uri: Uri, outTmp: File, displayName: String): Long {
        val pfd = context.contentResolver.openFileDescriptor(uri, "r")
            ?: throw IllegalStateException("Cannot open audio file (permission lost?)")

        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            pfd.use {
                extractor.setDataSource(it.fileDescriptor)
                var audioTrackIndex = -1
                var format: MediaFormat? = null
                for (i in 0 until extractor.trackCount) {
                    val tf = extractor.getTrackFormat(i)
                    val mime = tf.getString(MediaFormat.KEY_MIME) ?: continue
                    if (mime.startsWith("audio/")) {
                        audioTrackIndex = i
                        format = tf
                        break
                    }
                }
                if (audioTrackIndex < 0 || format == null) {
                    throw IllegalStateException("No audio track found in file")
                }

                extractor.selectTrack(audioTrackIndex)
                val mime = format.getString(MediaFormat.KEY_MIME)!!
                var sampleRate = if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                    format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                } else AudioConstants.SAMPLE_RATE
                var channels = if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                    format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                } else 2
                var pcmEncoding = AudioConstants.PCM_ENCODING_16BIT
                if (format.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                    pcmEncoding = format.getInteger(MediaFormat.KEY_PCM_ENCODING)
                }

                val csd0Raw = format.getByteBuffer("csd-0")?.let { buf ->
                    val dup = buf.duplicate()
                    ByteArray(dup.remaining()).also { dup.get(it) }
                }
                val configureFormat = if (mime == "audio/mp4a-latm" && csd0Raw != null) {
                    val cleanCsd0 = FragmentedMp4Demuxer.sanitizeAacCsd0(csd0Raw)
                    val coreSr = FragmentedMp4Demuxer.coreSampleRateFromAacCsd0(cleanCsd0, sampleRate)
                    sampleRate = coreSr
                    Log.i(
                        TAG,
                        "Sanitizing AAC format for '$displayName': sr=$coreSr ch=$channels csd0=${csd0Raw.size}->${cleanCsd0.size}B",
                    )
                    MediaFormat.createAudioFormat(mime, coreSr, channels).apply {
                        setByteBuffer("csd-0", ByteBuffer.wrap(cleanCsd0))
                        setInteger(MediaFormat.KEY_IS_ADTS, 0)
                    }
                } else {
                    format
                }

                var resampler = StreamingPcmResampler(sampleRate, AudioConstants.SAMPLE_RATE)
                var totalFramesWritten = 0L
                codec = MediaCodec.createDecoderByType(mime)
                val decoder = codec!!
                Log.i(
                    TAG,
                    "Primary MediaCodec '$displayName': mime=$mime sr=$sampleRate ch=$channels codec=${decoder.name} csd0=${csd0Raw?.size ?: 0}B",
                )
                decoder.configure(configureFormat, null, null, 0)
                decoder.start()

                val bufferInfo = MediaCodec.BufferInfo()
                var sawInputEos = false
                var sawOutputEos = false
                var eosRetryCount = 0
                var floatScratch = FloatArray(8192)

                BufferedOutputStream(FileOutputStream(outTmp), 65536).use { out ->
                    while (!sawOutputEos) {
                        if (!sawInputEos) {
                            val inIdx = decoder.dequeueInputBuffer(10_000)
                            if (inIdx >= 0) {
                                val inBuf = decoder.getInputBuffer(inIdx)!!
                                inBuf.clear()
                                val sampleSize = extractor.readSampleData(inBuf, 0)
                                if (sampleSize < 0) {
                                    decoder.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                    sawInputEos = true
                                } else {
                                    decoder.queueInputBuffer(inIdx, 0, sampleSize, extractor.sampleTime.coerceAtLeast(0L), 0)
                                    extractor.advance()
                                }
                            }
                        }

                        val outIdx = decoder.dequeueOutputBuffer(bufferInfo, 10_000)
                        when {
                            outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                                if (sawInputEos && ++eosRetryCount >= 200) {
                                    Log.w(TAG, "EOS wait timeout for '$displayName' after $totalFramesWritten frames")
                                    sawOutputEos = true
                                }
                            }
                            outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                                eosRetryCount = 0
                                val newFmt = decoder.outputFormat
                                val newSr = if (newFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                                    newFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                                } else sampleRate
                                val newCh = if (newFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                                    newFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                                } else channels
                                if (newFmt.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                                    pcmEncoding = newFmt.getInteger(MediaFormat.KEY_PCM_ENCODING)
                                }
                                if (newSr != sampleRate) {
                                    sampleRate = newSr
                                    resampler = StreamingPcmResampler(sampleRate, AudioConstants.SAMPLE_RATE)
                                }
                                channels = newCh
                            }
                            outIdx >= 0 -> {
                                eosRetryCount = 0
                                val outBuf = decoder.getOutputBuffer(outIdx)
                                if (outBuf != null && bufferInfo.size > 0) {
                                    outBuf.position(bufferInfo.offset)
                                    outBuf.limit(bufferInfo.offset + bufferInfo.size)
                                    outBuf.order(ByteOrder.LITTLE_ENDIAN)

                                    val isFloat = pcmEncoding == AudioConstants.PCM_ENCODING_FLOAT
                                    val bps = if (isFloat) 4 else 2
                                    val frameBytes = channels.coerceAtLeast(1) * bps
                                    val frames = bufferInfo.size / frameBytes
                                    if (frames > 0) {
                                        if (floatScratch.size < frames * 2) {
                                            floatScratch = FloatArray(frames * 2)
                                        }
                                        extractCodecBufferToStereoFloats(outBuf, frames, channels, isFloat, floatScratch)
                                        resampler.processStereoFloats(floatScratch, frames) { bytes, len ->
                                            out.write(bytes, 0, len)
                                            totalFramesWritten += len / AudioConstants.BYTES_PER_FRAME
                                        }
                                    }
                                }
                                decoder.releaseOutputBuffer(outIdx, false)
                                if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                    sawOutputEos = true
                                }
                            }
                        }
                    }
                    out.flush()
                }
                Log.i(TAG, "Primary MediaCodec finished '$displayName': $totalFramesWritten frames (outSr=$sampleRate ch=$channels)")
                return totalFramesWritten
            }
        } finally {
            try { codec?.stop() } catch (_: Exception) {}
            try { codec?.release() } catch (_: Exception) {}
            try { extractor.release() } catch (_: Exception) {}
        }
    }

    private fun decodeFragmentedMp4Fallback(uri: Uri, outTmp: File, displayName: String): Long? {
        val pfd = context.contentResolver.openFileDescriptor(uri, "r") ?: return null
        var codec: MediaCodec? = null
        try {
            pfd.use {
                FileInputStream(it.fileDescriptor).use { fis ->
                    val source = FileChannelByteSource(fis.channel)
                    val track = FragmentedMp4Demuxer.parse(source) ?: return null

                    var sampleRate = track.sampleRate
                    var channels = track.channels
                    var pcmEncoding = AudioConstants.PCM_ENCODING_16BIT
                    var resampler = StreamingPcmResampler(sampleRate, AudioConstants.SAMPLE_RATE)
                    var totalFramesWritten = 0L

                    val fmt = MediaFormat.createAudioFormat(track.mime, sampleRate, channels).apply {
                        setByteBuffer("csd-0", ByteBuffer.wrap(track.csd0))
                        setInteger(MediaFormat.KEY_IS_ADTS, 0)
                    }
                    codec = MediaCodec.createDecoderByType(track.mime)
                    val decoder = codec!!
                    Log.i(
                        TAG,
                        "FragmentedMp4 fallback '$displayName': samples=${track.samples.size} sr=$sampleRate ch=$channels csd0=${track.csd0.size}B codec=${decoder.name}",
                    )
                    decoder.configure(fmt, null, null, 0)
                    decoder.start()

                    val bufferInfo = MediaCodec.BufferInfo()
                    var sampleIndex = 0
                    var sawInputEos = false
                    var sawOutputEos = false
                    var eosRetryCount = 0
                    var readScratch = ByteArray(8192)
                    var floatScratch = FloatArray(8192)

                    BufferedOutputStream(FileOutputStream(outTmp), 65536).use { out ->
                        while (!sawOutputEos) {
                            if (!sawInputEos) {
                                val inIdx = decoder.dequeueInputBuffer(10_000)
                                if (inIdx >= 0) {
                                    val inBuf = decoder.getInputBuffer(inIdx)!!
                                    inBuf.clear()
                                    if (sampleIndex >= track.samples.size) {
                                        decoder.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                        sawInputEos = true
                                    } else {
                                        val s = track.samples[sampleIndex++]
                                        if (s.size > readScratch.size) {
                                            readScratch = ByteArray(s.size)
                                        }
                                        val n = source.readFully(s.fileOffset, readScratch, 0, s.size)
                                        if (n <= 0) {
                                            decoder.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                            sawInputEos = true
                                        } else {
                                            val toPut = min(n, inBuf.remaining())
                                            inBuf.put(readScratch, 0, toPut)
                                            decoder.queueInputBuffer(inIdx, 0, toPut, s.ptsUs.coerceAtLeast(0L), 0)
                                        }
                                    }
                                }
                            }

                            val outIdx = decoder.dequeueOutputBuffer(bufferInfo, 10_000)
                            when {
                                outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                                    if (sawInputEos && ++eosRetryCount >= 200) {
                                        Log.w(TAG, "fMP4 EOS timeout for '$displayName' after $totalFramesWritten frames")
                                        sawOutputEos = true
                                    }
                                }
                                outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                                    eosRetryCount = 0
                                    val newFmt = decoder.outputFormat
                                    val newSr = if (newFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                                        newFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                                    } else sampleRate
                                    val newCh = if (newFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                                        newFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                                    } else channels
                                    if (newFmt.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                                        pcmEncoding = newFmt.getInteger(MediaFormat.KEY_PCM_ENCODING)
                                    }
                                    if (newSr != sampleRate) {
                                        sampleRate = newSr
                                        resampler = StreamingPcmResampler(sampleRate, AudioConstants.SAMPLE_RATE)
                                    }
                                    channels = newCh
                                }
                                outIdx >= 0 -> {
                                    eosRetryCount = 0
                                    val outBuf = decoder.getOutputBuffer(outIdx)
                                    if (outBuf != null && bufferInfo.size > 0) {
                                        outBuf.position(bufferInfo.offset)
                                        outBuf.limit(bufferInfo.offset + bufferInfo.size)
                                        outBuf.order(ByteOrder.LITTLE_ENDIAN)

                                        val isFloat = pcmEncoding == AudioConstants.PCM_ENCODING_FLOAT
                                        val bps = if (isFloat) 4 else 2
                                        val frameBytes = channels.coerceAtLeast(1) * bps
                                        val frames = bufferInfo.size / frameBytes
                                        if (frames > 0) {
                                            if (floatScratch.size < frames * 2) {
                                                floatScratch = FloatArray(frames * 2)
                                            }
                                            extractCodecBufferToStereoFloats(outBuf, frames, channels, isFloat, floatScratch)
                                            resampler.processStereoFloats(floatScratch, frames) { bytes, len ->
                                                out.write(bytes, 0, len)
                                                totalFramesWritten += len / AudioConstants.BYTES_PER_FRAME
                                            }
                                        }
                                    }
                                    decoder.releaseOutputBuffer(outIdx, false)
                                    if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                        sawOutputEos = true
                                    }
                                }
                            }
                        }
                        out.flush()
                    }
                    Log.i(TAG, "FragmentedMp4 fallback finished '$displayName': $totalFramesWritten frames (outSr=$sampleRate ch=$channels)")
                    return totalFramesWritten
                }
            }
        } finally {
            try { codec?.stop() } catch (_: Exception) {}
            try { codec?.release() } catch (_: Exception) {}
        }
    }

    private fun extractCodecBufferToStereoFloats(
        buf: ByteBuffer,
        frames: Int,
        channels: Int,
        isFloat: Boolean,
        dst: FloatArray,
    ) {
        if (isFloat) {
            val fb = buf.asFloatBuffer()
            if (channels == 1) {
                for (i in 0 until frames) {
                    val s = fb.get(i)
                    dst[i * 2] = s
                    dst[i * 2 + 1] = s
                }
            } else {
                for (i in 0 until frames) {
                    dst[i * 2] = fb.get(i * channels)
                    dst[i * 2 + 1] = fb.get(i * channels + 1)
                }
            }
        } else {
            val sb = buf.asShortBuffer()
            val inv = 1f / 32768f
            if (channels == 1) {
                for (i in 0 until frames) {
                    val s = sb.get(i) * inv
                    dst[i * 2] = s
                    dst[i * 2 + 1] = s
                }
            } else {
                for (i in 0 until frames) {
                    dst[i * 2] = sb.get(i * channels) * inv
                    dst[i * 2 + 1] = sb.get(i * channels + 1) * inv
                }
            }
        }
    }

    private fun pruneOldPcmCaches() {
        val pinned = synchronized(pinnedHashes) { pinnedHashes.toSet() }
        val candidates = pcmDir.listFiles { f -> f.isFile && f.name.endsWith(".pcm") }
            ?.filter { f ->
                val hash = f.name.removeSuffix(".pcm")
                hash !in pinned
            }
            ?.sortedByDescending { it.lastModified() }
            ?: return
        // Keep up to 4 most-recent unpinned decoded PCM caches
        candidates.drop(4).forEach { it.delete() }
    }

    companion object {
        private const val TAG = "MixDeckDecoder"

        fun convertWavBytesToStereoFloats(
            src: ByteArray,
            frames: Int,
            info: WavFormatInfo,
            dst: FloatArray,
        ) {
            val ch = info.channels
            val bps = info.bitsPerSample
            var off = 0
            for (i in 0 until frames) {
                var l = 0f
                var r = 0f
                for (c in 0 until ch) {
                    val sample = when {
                        info.audioFormat == 3 && bps == 32 -> {
                            val bits = (src[off].toInt() and 0xFF) or
                                ((src[off + 1].toInt() and 0xFF) shl 8) or
                                ((src[off + 2].toInt() and 0xFF) shl 16) or
                                ((src[off + 3].toInt() and 0xFF) shl 24)
                            off += 4
                            Float.fromBits(bits)
                        }
                        bps == 8 -> {
                            val v = ((src[off].toInt() and 0xFF) - 128) / 128f
                            off += 1
                            v
                        }
                        bps == 16 -> {
                            val s = ((src[off].toInt() and 0xFF) or (src[off + 1].toInt() shl 8)).toShort()
                            off += 2
                            s / 32768f
                        }
                        bps == 24 -> {
                            var v = (src[off].toInt() and 0xFF) or
                                ((src[off + 1].toInt() and 0xFF) shl 8) or
                                ((src[off + 2].toInt() and 0xFF) shl 16)
                            if ((v and 0x800000) != 0) v = v or -0x1000000
                            off += 3
                            v / 8388608f
                        }
                        else -> { // 32-bit int PCM
                            val v = (src[off].toInt() and 0xFF) or
                                ((src[off + 1].toInt() and 0xFF) shl 8) or
                                ((src[off + 2].toInt() and 0xFF) shl 16) or
                                ((src[off + 3].toInt() and 0xFF) shl 24)
                            off += 4
                            v / 2147483648f
                        }
                    }
                    if (c == 0) l = sample
                    if (c == 1) r = sample
                }
                if (ch == 1) r = l
                dst[i * 2] = l
                dst[i * 2 + 1] = r
            }
        }
    }
}

// Helper constants mirroring Android AudioFormat values without JVM test stub dependency
private val AudioConstants.PCM_ENCODING_16BIT: Int get() = 2
private val AudioConstants.PCM_ENCODING_FLOAT: Int get() = 4
