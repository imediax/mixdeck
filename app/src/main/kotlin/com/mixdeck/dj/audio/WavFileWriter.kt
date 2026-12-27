package com.mixdeck.dj.audio

import com.mixdeck.dj.model.AudioConstants
import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Streaming canonical 44.1 kHz stereo 16-bit PCM RIFF/WAVE writer.
 * Patches final RIFF and data chunk sizes cleanly on close().
 */
class WavFileWriter(
    private val file: File,
    private val sampleRate: Int = AudioConstants.SAMPLE_RATE,
    private val channels: Int = AudioConstants.CHANNELS,
) : Closeable {

    private val raf: RandomAccessFile
    private var dataBytesWritten: Long = 0L
    private var closed = false
    private var byteBuf = ByteArray(16384)

    val totalFramesWritten: Long get() = dataBytesWritten / (channels * 2L)

    init {
        file.parentFile?.mkdirs()
        raf = RandomAccessFile(file, "rw")
        raf.setLength(0L)
        writeHeader(0L)
    }

    fun writePcm16(samples: ShortArray, count: Int) {
        if (closed || count <= 0) return
        val needed = count * 2
        if (byteBuf.size < needed) {
            byteBuf = ByteArray(needed)
        }
        var bi = 0
        for (i in 0 until count) {
            val s = samples[i].toInt()
            byteBuf[bi++] = (s and 0xFF).toByte()
            byteBuf[bi++] = ((s ushr 8) and 0xFF).toByte()
        }
        raf.write(byteBuf, 0, needed)
        dataBytesWritten += needed
    }

    override fun close() {
        if (closed) return
        closed = true
        raf.seek(0L)
        writeHeader(dataBytesWritten)
        raf.close()
    }

    private fun writeHeader(dataSize: Long) {
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        val byteRate = sampleRate * channels * 2
        val blockAlign = channels * 2
        header.put("RIFF".toByteArray(Charsets.US_ASCII))
        header.putInt((36L + dataSize).coerceAtMost(0xFFFFFFFFL).toInt())
        header.put("WAVE".toByteArray(Charsets.US_ASCII))
        header.put("fmt ".toByteArray(Charsets.US_ASCII))
        header.putInt(16)
        header.putShort(1) // PCM
        header.putShort(channels.toShort())
        header.putInt(sampleRate)
        header.putInt(byteRate)
        header.putShort(blockAlign.toShort())
        header.putShort(16)
        header.put("data".toByteArray(Charsets.US_ASCII))
        header.putInt(dataSize.coerceAtMost(0xFFFFFFFFL).toInt())
        raf.write(header.array())
    }
}
