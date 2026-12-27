package com.mixdeck.dj.stems

import com.mixdeck.dj.analysis.WavHeaderParser
import com.mixdeck.dj.data.StemCacheDao
import com.mixdeck.dj.data.StemCacheEntity
import com.mixdeck.dj.model.StemId
import java.io.File
import java.io.FileInputStream

/**
 * Manages cached 4-stem WAV directories with strict integrity checks and LRU eviction.
 * Exact file names match HTDemucs output order: drums.wav, bass.wav, other.wav, vocals.wav.
 */
class StemCacheManager(
    private val stemsRootDir: File,
    private val stemCacheDao: StemCacheDao,
) {
    init {
        stemsRootDir.mkdirs()
    }

    fun getStemDir(trackHash: String): File = File(stemsRootDir, trackHash)

    fun getStemFiles(trackHash: String): List<File> {
        val dir = getStemDir(trackHash)
        return listOf(
            File(dir, "${StemId.DRUMS.name.lowercase()}.wav"),
            File(dir, "${StemId.BASS.name.lowercase()}.wav"),
            File(dir, "${StemId.OTHER.name.lowercase()}.wav"),
            File(dir, "${StemId.VOCALS.name.lowercase()}.wav"),
        )
    }

    suspend fun getValidStemPaths(trackHash: String, expectedFrames: Long): List<String>? {
        val dir = getStemDir(trackHash)
        val marker = File(dir, COMPLETE_MARKER)
        if (!dir.exists()) return null

        val files = getStemFiles(trackHash)
        if (!marker.exists() || files.any { !it.exists() || it.length() < 48L }) {
            dir.deleteRecursively()
            stemCacheDao.delete(trackHash)
            return null
        }

        // Verify exact WAV frame match across all 4 stems before handing to C++ mmap
        for (f in files) {
            val wavInfo = try {
                FileInputStream(f).use { WavHeaderParser.parse(it) }
            } catch (_: Exception) {
                null
            }
            if (wavInfo == null || wavInfo.sampleRate != 44100 || wavInfo.channels != 2 || wavInfo.bitsPerSample != 16) {
                dir.deleteRecursively()
                stemCacheDao.delete(trackHash)
                return null
            }
            val frames = wavInfo.dataSize / 4L
            if (expectedFrames > 0L && frames != expectedFrames) {
                dir.deleteRecursively()
                stemCacheDao.delete(trackHash)
                return null
            }
        }

        stemCacheDao.touch(trackHash, System.currentTimeMillis())
        return files.map { it.absolutePath }
    }

    suspend fun markComplete(trackHash: String, totalFrames: Long): List<String> {
        val dir = getStemDir(trackHash)
        File(dir, COMPLETE_MARKER).writeText(totalFrames.toString())
        val files = getStemFiles(trackHash)
        val totalBytes = files.sumOf { it.length() }
        stemCacheDao.upsert(
            StemCacheEntity(
                trackHash = trackHash,
                dirPath = dir.absolutePath,
                totalFrames = totalFrames,
                sizeBytes = totalBytes,
                lastAccessedMs = System.currentTimeMillis(),
            ),
        )
        return files.map { it.absolutePath }
    }

    suspend fun evictIfOverLimit(pinnedTrackHashes: Set<String>, maxBytes: Long = DEFAULT_MAX_BYTES) {
        var total = stemCacheDao.getTotalSizeBytes()
        if (total <= maxBytes) return

        val oldestFirst = stemCacheDao.getAllOldestFirst()
        for (entry in oldestFirst) {
            if (total <= maxBytes) break
            if (entry.trackHash in pinnedTrackHashes) continue
            val dir = File(entry.dirPath)
            if (dir.exists()) dir.deleteRecursively()
            stemCacheDao.delete(entry.trackHash)
            total -= entry.sizeBytes
        }
    }

    companion object {
        const val COMPLETE_MARKER = ".complete"
        const val DEFAULT_MAX_BYTES = 1_500_000_000L // 1.5 GB
    }
}
