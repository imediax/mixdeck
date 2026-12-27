package com.mixdeck.dj.analysis

import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import kotlin.math.min

interface SeekableByteSource {
    val size: Long
    fun readFully(position: Long, dst: ByteArray, offset: Int = 0, length: Int = dst.size): Int
}

class ByteArrayByteSource(private val data: ByteArray) : SeekableByteSource {
    override val size: Long get() = data.size.toLong()

    override fun readFully(position: Long, dst: ByteArray, offset: Int, length: Int): Int {
        if (position < 0L || position >= data.size || length <= 0) return 0
        val avail = min(length, data.size - position.toInt())
        System.arraycopy(data, position.toInt(), dst, offset, avail)
        return avail
    }
}

class FileChannelByteSource(private val channel: FileChannel) : SeekableByteSource {
    override val size: Long get() = channel.size()

    override fun readFully(position: Long, dst: ByteArray, offset: Int, length: Int): Int {
        if (position < 0L || length <= 0) return 0
        val buf = ByteBuffer.wrap(dst, offset, length)
        var pos = position
        var total = 0
        while (total < length) {
            val n = channel.read(buf, pos)
            if (n <= 0) break
            pos += n
            total += n
        }
        return total
    }
}

data class Mp4AudioSample(
    val fileOffset: Long,
    val size: Int,
    val ptsUs: Long,
)

data class FragmentedMp4AudioTrack(
    val mime: String,
    val sampleRate: Int,
    val channels: Int,
    val csd0: ByteArray,
    val samples: List<Mp4AudioSample>,
)

/**
 * Pure-Kotlin fragmented MP4 / DASH (`ftypdash`) audio demuxer and ISO 14496-3
 * AudioSpecificConfig (`csd-0`) sanitizer. Works in JVM unit tests and avoids
 * creating temporary container copies on low-storage devices.
 */
object FragmentedMp4Demuxer {

    private val AAC_SAMPLE_RATES = intArrayOf(
        96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050,
        16000, 12000, 11025, 8000, 7350,
    )

    fun coreSampleRateFromAacCsd0(csd0: ByteArray, fallback: Int): Int {
        if (csd0.size < 2) return fallback
        val reader = BitReader(csd0)
        val aot = reader.readBits(5) ?: return fallback
        if (aot == 31) {
            reader.readBits(6) ?: return fallback
        }
        val sfIdx = reader.readBits(4) ?: return fallback
        return if (sfIdx == 15) {
            reader.readBits(24) ?: fallback
        } else {
            AAC_SAMPLE_RATES.getOrNull(sfIdx) ?: fallback
        }
    }

    /**
     * Strips trailing zero-padding from malformed/padded AudioSpecificConfig blobs
     * (such as the 25-byte `esds` payload produced by some DASH repackagers).
     */
    fun sanitizeAacCsd0(raw: ByteArray): ByteArray {
        if (raw.size < 2) return raw
        val reader = BitReader(raw)
        val aot = reader.readBits(5) ?: return raw

        val exactBits = when (aot) {
            5, 29 -> {
                val sfIdx = reader.readBits(4) ?: return raw
                if (sfIdx == 15) reader.readBits(24) ?: return raw
                val ch = reader.readBits(4) ?: return raw
                if (ch !in 1..7) return raw
                val extSfIdx = reader.readBits(4) ?: return raw
                if (extSfIdx == 15) reader.readBits(24) ?: return raw
                val extAot = reader.readBits(5) ?: return raw
                if (extAot == 2) {
                    val gaBits = reader.readBits(3) ?: return raw
                    if (gaBits != 0) return raw
                    reader.bitPos
                } else {
                    return raw
                }
            }
            2 -> {
                val sfIdx = reader.readBits(4) ?: return raw
                if (sfIdx == 15) reader.readBits(24) ?: return raw
                val ch = reader.readBits(4) ?: return raw
                if (ch !in 1..7) return raw
                val gaBits = reader.readBits(3) ?: return raw
                if (gaBits != 0) return raw
                reader.bitPos
            }
            else -> return raw
        }

        val exactBytes = (exactBits + 7) / 8
        if (exactBytes >= raw.size) return raw
        for (i in exactBytes until raw.size) {
            if (raw[i] != 0.toByte()) return raw
        }
        return raw.copyOf(exactBytes)
    }

    private data class TrexDefault(
        val defaultSampleDuration: Long,
        val defaultSampleSize: Int,
    )

    private data class AudioTrackHeader(
        val trackId: Int,
        val timescale: Long,
        val channels: Int,
        val sampleRate: Int,
        val csd0: ByteArray,
    )

    private data class BoxHeader(
        val type: String,
        val startOffset: Long,
        val payloadOffset: Long,
        val endOffset: Long,
    )

    fun parse(source: SeekableByteSource): FragmentedMp4AudioTrack? {
        val totalSize = source.size
        if (totalSize < 16L) return null

        val first = readBoxHeader(source, 0L, totalSize) ?: return null
        if (first.type != "ftyp") return null

        var audioHeader: AudioTrackHeader? = null
        val trexDefaults = HashMap<Int, TrexDefault>()
        val samples = ArrayList<Mp4AudioSample>()

        var pos = 0L
        while (pos < totalSize) {
            val box = readBoxHeader(source, pos, totalSize) ?: break
            when (box.type) {
                "moov" -> {
                    val moovLen = (box.endOffset - box.payloadOffset).toInt()
                    if (moovLen in 8..16_777_216) {
                        val moovBytes = ByteArray(moovLen)
                        if (source.readFully(box.payloadOffset, moovBytes) == moovLen) {
                            parseMoov(moovBytes, 0, moovLen, trexDefaults)?.let { parsed ->
                                if (audioHeader == null) audioHeader = parsed
                            }
                        }
                    }
                }
                "moof" -> {
                    val hdr = audioHeader
                    val moofLen = (box.endOffset - box.payloadOffset).toInt()
                    if (hdr != null && moofLen in 8..16_777_216) {
                        val moofBytes = ByteArray(moofLen)
                        if (source.readFully(box.payloadOffset, moofBytes) == moofLen) {
                            parseMoof(
                                buf = moofBytes,
                                start = 0,
                                end = moofLen,
                                moofOffset = box.startOffset,
                                fileSize = totalSize,
                                audioTrackId = hdr.trackId,
                                timescale = hdr.timescale,
                                trex = trexDefaults[hdr.trackId],
                                outSamples = samples,
                            )
                        }
                    }
                }
            }
            if (box.endOffset <= pos) break
            pos = box.endOffset
        }

        val hdr = audioHeader ?: return null
        if (samples.isEmpty()) return null
        val sanitizedCsd0 = sanitizeAacCsd0(hdr.csd0)
        val coreSr = coreSampleRateFromAacCsd0(sanitizedCsd0, hdr.sampleRate)
        return FragmentedMp4AudioTrack(
            mime = "audio/mp4a-latm",
            sampleRate = coreSr,
            channels = hdr.channels,
            csd0 = sanitizedCsd0,
            samples = samples,
        )
    }

    private fun readBoxHeader(source: SeekableByteSource, offset: Long, limit: Long): BoxHeader? {
        if (offset + 8L > limit) return null
        val hdr = ByteArray(16)
        val n = source.readFully(offset, hdr, 0, min(16L, limit - offset).toInt())
        if (n < 8) return null
        val size32 = readUInt32(hdr, 0)
        val type = String(hdr, 4, 4, Charsets.ISO_8859_1)
        val (boxSize, headerSize) = when (size32) {
            0L -> (limit - offset) to 8L
            1L -> {
                if (n < 16) return null
                val large = readUInt64(hdr, 8)
                if (large < 16L) return null
                large to 16L
            }
            else -> {
                if (size32 < 8L) return null
                size32 to 8L
            }
        }
        val end = offset + boxSize
        if (end > limit || end <= offset) return null
        return BoxHeader(type = type, startOffset = offset, payloadOffset = offset + headerSize, endOffset = end)
    }

    private fun parseMoov(
        buf: ByteArray,
        start: Int,
        end: Int,
        trexDefaults: MutableMap<Int, TrexDefault>,
    ): AudioTrackHeader? {
        var found: AudioTrackHeader? = null
        var p = start
        while (p + 8 <= end) {
            val (sz, hdr) = readMemBox(buf, p, end) ?: break
            val type = String(buf, p + 4, 4, Charsets.ISO_8859_1)
            val payload = p + hdr
            val boxEnd = p + sz
            when (type) {
                "mvex" -> parseMvex(buf, payload, boxEnd, trexDefaults)
                "trak" -> {
                    val track = parseTrak(buf, payload, boxEnd)
                    if (track != null && found == null) {
                        found = track
                    }
                }
            }
            p = boxEnd
        }
        return found
    }

    private fun parseMvex(
        buf: ByteArray,
        start: Int,
        end: Int,
        trexDefaults: MutableMap<Int, TrexDefault>,
    ) {
        var p = start
        while (p + 8 <= end) {
            val (sz, hdr) = readMemBox(buf, p, end) ?: break
            val type = String(buf, p + 4, 4, Charsets.ISO_8859_1)
            val payload = p + hdr
            val boxEnd = p + sz
            if (type == "trex" && payload + 24 <= boxEnd) {
                val trackId = readInt32(buf, payload + 4)
                val defDur = readUInt32(buf, payload + 12)
                val defSize = readUInt32(buf, payload + 16).toInt()
                trexDefaults[trackId] = TrexDefault(defDur, defSize)
            }
            p = boxEnd
        }
    }

    private fun parseTrak(buf: ByteArray, start: Int, end: Int): AudioTrackHeader? {
        var trackId = -1
        var isSound = false
        var timescale = 0L
        var channels = 0
        var sampleRate = 0
        var csd0: ByteArray? = null

        var p = start
        while (p + 8 <= end) {
            val (sz, hdr) = readMemBox(buf, p, end) ?: break
            val type = String(buf, p + 4, 4, Charsets.ISO_8859_1)
            val payload = p + hdr
            val boxEnd = p + sz
            when (type) {
                "tkhd" -> {
                    if (payload + 4 <= boxEnd) {
                        val ver = buf[payload].toInt() and 0xFF
                        val idOff = if (ver == 1) payload + 20 else payload + 12
                        if (idOff + 4 <= boxEnd) {
                            trackId = readInt32(buf, idOff)
                        }
                    }
                }
                "mdia" -> {
                    var q = payload
                    while (q + 8 <= boxEnd) {
                        val (msz, mhdr) = readMemBox(buf, q, boxEnd) ?: break
                        val mtype = String(buf, q + 4, 4, Charsets.ISO_8859_1)
                        val mpay = q + mhdr
                        val mend = q + msz
                        when (mtype) {
                            "mdhd" -> {
                                if (mpay + 4 <= mend) {
                                    val ver = buf[mpay].toInt() and 0xFF
                                    val tsOff = if (ver == 1) mpay + 20 else mpay + 12
                                    if (tsOff + 4 <= mend) {
                                        timescale = readUInt32(buf, tsOff)
                                    }
                                }
                            }
                            "hdlr" -> {
                                if (mpay + 12 <= mend) {
                                    val handler = String(buf, mpay + 8, 4, Charsets.ISO_8859_1)
                                    isSound = (handler == "soun")
                                }
                            }
                            "minf" -> {
                                var r = mpay
                                while (r + 8 <= mend) {
                                    val (nsz, nhdr) = readMemBox(buf, r, mend) ?: break
                                    val ntype = String(buf, r + 4, 4, Charsets.ISO_8859_1)
                                    val npay = r + nhdr
                                    val nend = r + nsz
                                    if (ntype == "stbl") {
                                        var s = npay
                                        while (s + 8 <= nend) {
                                            val (ssz, shdr) = readMemBox(buf, s, nend) ?: break
                                            val stype = String(buf, s + 4, 4, Charsets.ISO_8859_1)
                                            val spay = s + shdr
                                            val send = s + ssz
                                            if (stype == "stsd") {
                                                val parsed = parseStsdMp4a(buf, spay, send)
                                                if (parsed != null) {
                                                    channels = parsed.first
                                                    sampleRate = parsed.second
                                                    csd0 = parsed.third
                                                }
                                            }
                                            s = send
                                        }
                                    }
                                    r = nend
                                }
                            }
                        }
                        q = mend
                    }
                }
            }
            p = boxEnd
        }

        if (!isSound || trackId < 0 || timescale <= 0L || csd0 == null || channels <= 0) return null
        return AudioTrackHeader(
            trackId = trackId,
            timescale = timescale,
            channels = channels,
            sampleRate = sampleRate,
            csd0 = csd0,
        )
    }

    private fun parseStsdMp4a(buf: ByteArray, start: Int, end: Int): Triple<Int, Int, ByteArray>? {
        if (start + 8 > end) return null
        val entryCount = readUInt32(buf, start + 4).toInt()
        var p = start + 8
        repeat(entryCount.coerceAtLeast(0)) {
            if (p + 8 > end) return null
            val (sz, hdr) = readMemBox(buf, p, end) ?: return null
            val type = String(buf, p + 4, 4, Charsets.ISO_8859_1)
            val entryPayload = p + hdr
            val entryEnd = p + sz
            if (type == "mp4a" && entryPayload + 28 <= entryEnd) {
                val qtVersion = readUInt16(buf, entryPayload + 8)
                val channels = readUInt16(buf, entryPayload + 16)
                val sampleRate = readUInt32(buf, entryPayload + 24).ushr(16).toInt()
                val extraSkip = when (qtVersion) {
                    1 -> 16
                    2 -> 36
                    else -> 0
                }
                var c = entryPayload + 28 + extraSkip
                while (c + 8 <= entryEnd) {
                    val (csz, chdr) = readMemBox(buf, c, entryEnd) ?: break
                    val ctype = String(buf, c + 4, 4, Charsets.ISO_8859_1)
                    val cpay = c + chdr
                    val cend = c + csz
                    if (ctype == "esds") {
                        val csd = parseEsdsCsd0(buf, cpay, cend)
                        if (csd != null) {
                            return Triple(channels, sampleRate, csd)
                        }
                    }
                    c = cend
                }
            }
            p = entryEnd
        }
        return null
    }

    private fun parseEsdsCsd0(buf: ByteArray, start: Int, end: Int): ByteArray? {
        // Skip 4-byte version/flags of FullBox
        var p = start + 4
        if (p >= end) return null

        val (esTag, esStart, esEnd) = readMpeg4Descriptor(buf, p, end) ?: return null
        if (esTag != 0x03 || esStart + 3 > esEnd) return null
        val flags = buf[esStart + 2].toInt() and 0xFF
        p = esStart + 3
        if ((flags and 0x80) != 0) p += 2
        if ((flags and 0x40) != 0) {
            if (p >= esEnd) return null
            val urlLen = buf[p].toInt() and 0xFF
            p += 1 + urlLen
        }
        if ((flags and 0x20) != 0) p += 2

        while (p < esEnd) {
            val (tag, dStart, dEnd) = readMpeg4Descriptor(buf, p, esEnd) ?: break
            if (tag == 0x04 && dStart + 13 <= dEnd) {
                var q = dStart + 13
                while (q < dEnd) {
                    val (subTag, sStart, sEnd) = readMpeg4Descriptor(buf, q, dEnd) ?: break
                    if (subTag == 0x05 && sEnd > sStart) {
                        return buf.copyOfRange(sStart, sEnd)
                    }
                    q = sEnd
                }
            }
            p = dEnd
        }
        return null
    }

    private fun readMpeg4Descriptor(buf: ByteArray, offset: Int, limit: Int): Triple<Int, Int, Int>? {
        if (offset + 2 > limit) return null
        val tag = buf[offset].toInt() and 0xFF
        var p = offset + 1
        var len = 0
        var count = 0
        while (p < limit && count < 4) {
            val b = buf[p++].toInt() and 0xFF
            len = (len shl 7) or (b and 0x7F)
            count++
            if ((b and 0x80) == 0) break
        }
        val dEnd = min(p + len, limit)
        if (dEnd < p) return null
        return Triple(tag, p, dEnd)
    }

    private fun parseMoof(
        buf: ByteArray,
        start: Int,
        end: Int,
        moofOffset: Long,
        fileSize: Long,
        audioTrackId: Int,
        timescale: Long,
        trex: TrexDefault?,
        outSamples: MutableList<Mp4AudioSample>,
    ) {
        var p = start
        while (p + 8 <= end) {
            val (sz, hdr) = readMemBox(buf, p, end) ?: break
            val type = String(buf, p + 4, 4, Charsets.ISO_8859_1)
            val payload = p + hdr
            val boxEnd = p + sz
            if (type == "traf") {
                parseTraf(buf, payload, boxEnd, moofOffset, fileSize, audioTrackId, timescale, trex, outSamples)
            }
            p = boxEnd
        }
    }

    private fun parseTraf(
        buf: ByteArray,
        start: Int,
        end: Int,
        moofOffset: Long,
        fileSize: Long,
        audioTrackId: Int,
        timescale: Long,
        trex: TrexDefault?,
        outSamples: MutableList<Mp4AudioSample>,
    ) {
        var matchedTrack = false
        var baseDataOffset = moofOffset
        var defaultDuration = trex?.defaultSampleDuration ?: 0L
        var defaultSize = trex?.defaultSampleSize ?: 0
        var decodeTime = 0L

        // First pass: tfhd & tfdt
        var p = start
        while (p + 8 <= end) {
            val (sz, hdr) = readMemBox(buf, p, end) ?: break
            val type = String(buf, p + 4, 4, Charsets.ISO_8859_1)
            val payload = p + hdr
            val boxEnd = p + sz
            when (type) {
                "tfhd" -> {
                    if (payload + 8 > boxEnd) return
                    val flags = readUInt32(buf, payload).toInt() and 0x00FFFFFF
                    val trackId = readInt32(buf, payload + 4)
                    if (trackId != audioTrackId) return
                    matchedTrack = true
                    var cur = payload + 8
                    if ((flags and 0x000001) != 0) {
                        if (cur + 8 > boxEnd) return
                        baseDataOffset = readUInt64(buf, cur)
                        cur += 8
                    }
                    if ((flags and 0x000002) != 0) cur += 4
                    if ((flags and 0x000008) != 0) {
                        if (cur + 4 > boxEnd) return
                        defaultDuration = readUInt32(buf, cur)
                        cur += 4
                    }
                    if ((flags and 0x000010) != 0) {
                        if (cur + 4 > boxEnd) return
                        defaultSize = readUInt32(buf, cur).toInt()
                        cur += 4
                    }
                }
                "tfdt" -> {
                    if (payload + 8 <= boxEnd) {
                        val ver = buf[payload].toInt() and 0xFF
                        decodeTime = if (ver == 1 && payload + 12 <= boxEnd) {
                            readUInt64(buf, payload + 4)
                        } else {
                            readUInt32(buf, payload + 4)
                        }
                    }
                }
            }
            p = boxEnd
        }

        if (!matchedTrack) return

        // Second pass: trun boxes
        var dataCursor = baseDataOffset
        p = start
        while (p + 8 <= end) {
            val (sz, hdr) = readMemBox(buf, p, end) ?: break
            val type = String(buf, p + 4, 4, Charsets.ISO_8859_1)
            val payload = p + hdr
            val boxEnd = p + sz
            if (type == "trun" && payload + 8 <= boxEnd) {
                val flags = readUInt32(buf, payload).toInt() and 0x00FFFFFF
                val sampleCount = readUInt32(buf, payload + 4).toInt()
                var cur = payload + 8
                if ((flags and 0x000001) != 0) {
                    if (cur + 4 > boxEnd) break
                    val dataOffset = readInt32(buf, cur)
                    dataCursor = baseDataOffset + dataOffset.toLong()
                    cur += 4
                }
                if ((flags and 0x000004) != 0) cur += 4

                var sampleOffset = dataCursor
                val hasDur = (flags and 0x000100) != 0
                val hasSize = (flags and 0x000200) != 0
                val hasFlags = (flags and 0x000400) != 0
                val hasCto = (flags and 0x000800) != 0

                for (i in 0 until sampleCount) {
                    val dur = if (hasDur) {
                        if (cur + 4 > boxEnd) break
                        readUInt32(buf, cur).also { cur += 4 }
                    } else defaultDuration
                    val sSize = if (hasSize) {
                        if (cur + 4 > boxEnd) break
                        readUInt32(buf, cur).toInt().also { cur += 4 }
                    } else defaultSize
                    if (hasFlags) cur += 4
                    if (hasCto) cur += 4

                    if (sSize > 0 && sampleOffset >= 0L && sampleOffset + sSize <= fileSize) {
                        val ptsUs = (decodeTime * 1_000_000L) / timescale
                        outSamples += Mp4AudioSample(sampleOffset, sSize, ptsUs)
                    }
                    sampleOffset += sSize.toLong()
                    decodeTime += dur
                }
                dataCursor = sampleOffset
            }
            p = boxEnd
        }
    }

    private fun readMemBox(buf: ByteArray, offset: Int, limit: Int): Pair<Int, Int>? {
        if (offset + 8 > limit) return null
        val size32 = readUInt32(buf, offset)
        val (size, hdr) = when (size32) {
            0L -> (limit - offset) to 8
            1L -> {
                if (offset + 16 > limit) return null
                val large = readUInt64(buf, offset + 8)
                if (large < 16L || large > Int.MAX_VALUE.toLong()) return null
                large.toInt() to 16
            }
            else -> {
                if (size32 < 8L || size32 > Int.MAX_VALUE.toLong()) return null
                size32.toInt() to 8
            }
        }
        if (offset + size > limit || size < hdr) return null
        return size to hdr
    }

    private fun readUInt16(b: ByteArray, off: Int): Int =
        ((b[off].toInt() and 0xFF) shl 8) or (b[off + 1].toInt() and 0xFF)

    private fun readInt32(b: ByteArray, off: Int): Int =
        ((b[off].toInt() and 0xFF) shl 24) or
            ((b[off + 1].toInt() and 0xFF) shl 16) or
            ((b[off + 2].toInt() and 0xFF) shl 8) or
            (b[off + 3].toInt() and 0xFF)

    private fun readUInt32(b: ByteArray, off: Int): Long = readInt32(b, off).toLong() and 0xFFFFFFFFL

    private fun readUInt64(b: ByteArray, off: Int): Long =
        (readUInt32(b, off) shl 32) or readUInt32(b, off + 4)

    private class BitReader(private val data: ByteArray) {
        var bitPos: Int = 0
            private set

        fun readBits(count: Int): Int? {
            if (bitPos + count > data.size * 8) return null
            var result = 0
            repeat(count) {
                val byteIdx = bitPos ushr 3
                val shift = 7 - (bitPos and 7)
                val bit = (data[byteIdx].toInt() ushr shift) and 1
                result = (result shl 1) or bit
                bitPos++
            }
            return result
        }
    }
}
