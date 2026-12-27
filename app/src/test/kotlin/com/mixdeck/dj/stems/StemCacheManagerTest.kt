package com.mixdeck.dj.stems

import com.mixdeck.dj.audio.WavFileWriter
import com.mixdeck.dj.data.StemCacheDao
import com.mixdeck.dj.data.StemCacheEntity
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

private class FakeStemCacheDao : StemCacheDao {
    val map = LinkedHashMap<String, StemCacheEntity>()

    override suspend fun getByHash(trackHash: String): StemCacheEntity? = map[trackHash]
    override suspend fun getByHashes(hashes: List<String>): List<StemCacheEntity> = hashes.mapNotNull { map[it] }
    override suspend fun getAllOldestFirst(): List<StemCacheEntity> = map.values.sortedBy { it.lastAccessedMs }
    override suspend fun getTotalSizeBytes(): Long = map.values.sumOf { it.sizeBytes }
    override suspend fun upsert(entity: StemCacheEntity) { map[entity.trackHash] = entity }
    override suspend fun touch(trackHash: String, lastAccessedMs: Long) {
        map[trackHash]?.let { map[trackHash] = it.copy(lastAccessedMs = lastAccessedMs) }
    }
    override suspend fun delete(trackHash: String) { map.remove(trackHash) }
}

class StemCacheManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun writeDummyWav(file: File, frames: Int) {
        WavFileWriter(file).use { w ->
            w.writePcm16(ShortArray(frames * 2), frames * 2)
        }
    }

    @Test
    fun rejectsMissingMarkerAndMismatchedFrameCount() = runTest {
        val dao = FakeStemCacheDao()
        val mgr = StemCacheManager(tempFolder.newFolder("stems"), dao)

        // Missing .complete marker -> rejected and cleaned
        val files = mgr.getStemFiles("bad1")
        files.forEach { writeDummyWav(it, 1000) }
        assertNull(mgr.getValidStemPaths("bad1", 1000))
        assertFalse(mgr.getStemDir("bad1").exists())

        // Mismatched frame count -> rejected and cleaned
        val files2 = mgr.getStemFiles("bad2")
        files2.forEachIndexed { idx, f -> writeDummyWav(f, if (idx == 2) 999 else 1000) }
        mgr.markComplete("bad2", 1000)
        assertNull(mgr.getValidStemPaths("bad2", 1000))
        assertFalse(mgr.getStemDir("bad2").exists())

        // Valid set passes
        val okFiles = mgr.getStemFiles("good")
        okFiles.forEach { writeDummyWav(it, 1000) }
        mgr.markComplete("good", 1000)
        val valid = mgr.getValidStemPaths("good", 1000)
        assertNotNull(valid)
        assertEquals(4, valid!!.size)
    }

    @Test
    fun lruEvictionProtectsPinnedActiveDecks() = runTest {
        val dao = FakeStemCacheDao()
        val mgr = StemCacheManager(tempFolder.newFolder("stems_lru"), dao)

        val dPinned = mgr.getStemDir("pinned").apply { mkdirs() }
        val dOld = mgr.getStemDir("old").apply { mkdirs() }
        val dNew = mgr.getStemDir("new").apply { mkdirs() }

        dao.upsert(StemCacheEntity("pinned", dPinned.absolutePath, 100, 600L, 1L))
        dao.upsert(StemCacheEntity("old", dOld.absolutePath, 100, 600L, 2L))
        dao.upsert(StemCacheEntity("new", dNew.absolutePath, 100, 600L, 3L))

        mgr.evictIfOverLimit(pinnedTrackHashes = setOf("pinned"), maxBytes = 1200L)

        assertTrue("Pinned deck must never be evicted", dPinned.exists())
        assertFalse("Oldest unpinned deck should be evicted", dOld.exists())
        assertTrue("Newest unpinned deck should remain", dNew.exists())
    }
}
