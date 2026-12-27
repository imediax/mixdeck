package com.mixdeck.dj.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface FolderRootDao {
    @Query("SELECT * FROM folder_roots ORDER BY addedAtMs DESC")
    fun observeAll(): Flow<List<FolderRootEntity>>

    @Query("SELECT * FROM folder_roots ORDER BY addedAtMs DESC")
    suspend fun getAll(): List<FolderRootEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: FolderRootEntity)

    @Query("DELETE FROM folder_roots WHERE uriString = :uriString")
    suspend fun delete(uriString: String)
}

@Dao
interface TrackAnalysisDao {
    @Query("SELECT * FROM track_analysis WHERE trackHash = :trackHash")
    suspend fun getByHash(trackHash: String): TrackAnalysisEntity?

    @Query("SELECT * FROM track_analysis WHERE trackHash IN (:hashes)")
    suspend fun getByHashes(hashes: List<String>): List<TrackAnalysisEntity>

    @Query("SELECT * FROM track_analysis")
    fun observeAll(): Flow<List<TrackAnalysisEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: TrackAnalysisEntity)

    @Query("UPDATE track_analysis SET bpm = :bpm, downbeatFrame = :downbeatFrame, isUserEditedGrid = :isUserEdited WHERE trackHash = :trackHash")
    suspend fun updateBeatGrid(trackHash: String, bpm: Double, downbeatFrame: Long, isUserEdited: Boolean)
}

@Dao
interface HotCueDao {
    @Query("SELECT * FROM hot_cues WHERE trackHash = :trackHash ORDER BY slot ASC")
    suspend fun getForTrack(trackHash: String): List<HotCueEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: HotCueEntity)

    @Query("DELETE FROM hot_cues WHERE trackHash = :trackHash AND slot = :slot")
    suspend fun deleteSlot(trackHash: String, slot: Int)
}

@Dao
interface StemCacheDao {
    @Query("SELECT * FROM stem_cache WHERE trackHash = :trackHash")
    suspend fun getByHash(trackHash: String): StemCacheEntity?

    @Query("SELECT * FROM stem_cache WHERE trackHash IN (:hashes)")
    suspend fun getByHashes(hashes: List<String>): List<StemCacheEntity>

    @Query("SELECT * FROM stem_cache ORDER BY lastAccessedMs ASC")
    suspend fun getAllOldestFirst(): List<StemCacheEntity>

    @Query("SELECT COALESCE(SUM(sizeBytes), 0) FROM stem_cache")
    suspend fun getTotalSizeBytes(): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: StemCacheEntity)

    @Query("UPDATE stem_cache SET lastAccessedMs = :lastAccessedMs WHERE trackHash = :trackHash")
    suspend fun touch(trackHash: String, lastAccessedMs: Long)

    @Query("DELETE FROM stem_cache WHERE trackHash = :trackHash")
    suspend fun delete(trackHash: String)
}
