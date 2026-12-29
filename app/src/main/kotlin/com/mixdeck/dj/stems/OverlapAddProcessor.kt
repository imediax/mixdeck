package com.mixdeck.dj.stems

import com.mixdeck.dj.audio.WavFileWriter
import com.mixdeck.dj.model.AudioConstants
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Memory-efficient streaming Overlap-Add processor for StemSplitio/htdemucs-onnx:
 *  - Input tensor:  "mix"   [1, 2, 343980] float32 planar stereo @ 44.1 kHz
 *  - Output tensor: "stems" [1, 4, 2, 343980] float32 [drums, bass, other, vocals]
 *
 * Uses a single ~2.75 MB rolling overlap accumulator and flushes finalized stride blocks
 * directly to 4 PCM16 WAV files so peak RAM stays tiny even on long tracks.
 * Leading edge of chunk 0 and trailing edge of the final chunk use unity weight (1.0f)
 * so intros/outros are never faded or divided by zero.
 */
object OverlapAddProcessor {
    const val NUM_STEMS = 4
    const val NUM_CHANNELS = 2
    const val N_SAMPLES = 343_980
    const val OVERLAP = N_SAMPLES / 4         // 85,995
    const val STRIDE = N_SAMPLES - OVERLAP    // 257,985

    fun buildFadeCurve(overlap: Int = OVERLAP): FloatArray {
        val fade = FloatArray(overlap)
        val denom = (overlap - 1).coerceAtLeast(1).toFloat()
        for (i in 0 until overlap) {
            fade[i] = i / denom
        }
        return fade
    }

    /**
     * Streams [pcmFile] (44.1 kHz stereo int16) through [inferChunk] and writes
     * exact-length 16-bit WAV files to [outputWavFiles] (must have size 4).
     */
    fun process(
        pcmFile: File,
        outputWavFiles: List<File>,
        nSamples: Int = N_SAMPLES,
        overlap: Int = OVERLAP,
        startFrame: Long = 0L,
        frameCount: Long = -1L,
        shouldCancel: () -> Boolean = { false },
        onProgress: (progress: Float, chunkIndex: Int, totalChunks: Int) -> Unit = { _, _, _ -> },
        inferChunk: (mixPlanar: FloatArray) -> FloatArray,
    ): Long {
        require(outputWavFiles.size == NUM_STEMS) { "Expected 4 output WAV files" }
        val stride = nSamples - overlap
        require(stride > overlap) { "Invalid overlap configuration" }

        val fileFrames = pcmFile.length() / AudioConstants.BYTES_PER_FRAME
        if (fileFrames <= 0L) throw IllegalStateException("PCM cache is empty")

        val safeStart = startFrame.coerceIn(0L, fileFrames)
        val remainingFrames = fileFrames - safeStart
        val effectiveFramesLong = if (frameCount < 0L) remainingFrames else min(frameCount, remainingFrames)
        val totalFrames = effectiveFramesLong.toInt()
        if (totalFrames <= 0) throw IllegalStateException("Window slice is empty")

        val nChunks = if (totalFrames <= nSamples) {
            1
        } else {
            1 + ((totalFrames - nSamples) + stride - 1) / stride
        }
        val fade = buildFadeCurve(overlap)

        val mixPlanar = FloatArray(NUM_CHANNELS * nSamples)
        val overlapOut = FloatArray(NUM_STEMS * NUM_CHANNELS * overlap)
        val overlapW = FloatArray(overlap)
        val pcmChunkBuf = ByteArray(nSamples * AudioConstants.BYTES_PER_FRAME)
        val flushShortBuf = ShortArray(nSamples * NUM_CHANNELS)

        val writers = outputWavFiles.map { WavFileWriter(it) }
        var totalWrittenFrames = 0L

        try {
            RandomAccessFile(pcmFile, "r").use { raf ->
                for (c in 0 until nChunks) {
                    if (shouldCancel()) {
                        throw kotlinx.coroutines.CancellationException("Stem separation cancelled")
                    }
                    val start = c * stride
                    val end = min(start + nSamples, totalFrames)
                    val clen = end - start
                    if (clen <= 0) break

                    val isFirst = c == 0
                    val isLast = end >= totalFrames

                    // Clear and load planar stereo chunk [-1.0, 1.0]
                    mixPlanar.fill(0f)
                    val byteCount = clen * AudioConstants.BYTES_PER_FRAME
                    raf.seek((safeStart + start.toLong()) * AudioConstants.BYTES_PER_FRAME)
                    raf.readFully(pcmChunkBuf, 0, byteCount)

                    var off = 0
                    for (i in 0 until clen) {
                        val l = ((pcmChunkBuf[off].toInt() and 0xFF) or (pcmChunkBuf[off + 1].toInt() shl 8)).toShort()
                        val r = ((pcmChunkBuf[off + 2].toInt() and 0xFF) or (pcmChunkBuf[off + 3].toInt() shl 8)).toShort()
                        off += 4
                        mixPlanar[i] = l / 32768f
                        mixPlanar[nSamples + i] = r / 32768f
                    }

                    // Run inference: output layout [stem][ch][sample] flattened
                    val stemsOut = inferChunk(mixPlanar)
                    require(stemsOut.size == NUM_STEMS * NUM_CHANNELS * nSamples) {
                        "Unexpected stems tensor length: ${stemsOut.size}"
                    }

                    val flushLen = if (isLast) clen else min(clen, stride)

                    // Helper computes trapezoidal window weight for sample index i inside chunk
                    fun chunkWeight(i: Int): Float = when {
                        !isFirst && i < overlap -> fade[i]
                        !isLast && i >= stride -> fade[nSamples - 1 - i]
                        else -> 1f
                    }

                    // 1) Normalize & flush finalized [0, flushLen) straight to all 4 WAV writers
                    for (s in 0 until NUM_STEMS) {
                        val stemBase = s * NUM_CHANNELS * nSamples
                        val ovStemBase = s * NUM_CHANNELS * overlap
                        var bi = 0
                        for (i in 0 until flushLen) {
                            val w = chunkWeight(i)
                            val sampleL: Float
                            val sampleR: Float
                            if (i < overlap && !isFirst) {
                                val denom = (overlapW[i] + w).coerceAtLeast(1e-6f)
                                sampleL = (overlapOut[ovStemBase + i] + stemsOut[stemBase + i] * w) / denom
                                sampleR = (overlapOut[ovStemBase + overlap + i] + stemsOut[stemBase + nSamples + i] * w) / denom
                            } else {
                                val denom = w.coerceAtLeast(1e-6f)
                                sampleL = (stemsOut[stemBase + i] * w) / denom
                                sampleR = (stemsOut[stemBase + nSamples + i] * w) / denom
                            }
                            flushShortBuf[bi++] = (sampleL.coerceIn(-1f, 1f) * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
                            flushShortBuf[bi++] = (sampleR.coerceIn(-1f, 1f) * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
                        }
                        writers[s].writePcm16(flushShortBuf, flushLen * NUM_CHANNELS)
                    }
                    totalWrittenFrames += flushLen

                    // 2) Store trailing [stride, clen) into rolling overlap buffer for chunk c + 1
                    if (!isLast) {
                        overlapOut.fill(0f)
                        overlapW.fill(0f)
                        val carryLen = (clen - stride).coerceIn(0, overlap)
                        for (j in 0 until carryLen) {
                            val srcIdx = stride + j
                            val w = chunkWeight(srcIdx)
                            overlapW[j] = w
                            for (s in 0 until NUM_STEMS) {
                                val stemBase = s * NUM_CHANNELS * nSamples
                                val ovStemBase = s * NUM_CHANNELS * overlap
                                overlapOut[ovStemBase + j] = stemsOut[stemBase + srcIdx] * w
                                overlapOut[ovStemBase + overlap + j] = stemsOut[stemBase + nSamples + srcIdx] * w
                            }
                        }
                    }

                    onProgress((c + 1).toFloat() / nChunks.toFloat(), c + 1, nChunks)
                    if (isLast) break
                }
            }
        } finally {
            writers.forEach { try { it.close() } catch (_: Exception) {} }
        }
        return totalWrittenFrames
    }
}
