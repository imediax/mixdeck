package com.mixdeck.dj.data

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "folder_roots")
data class FolderRootEntity(
    @PrimaryKey val uriString: String,
    val displayName: String,
    val addedAtMs: Long,
)

@Entity(tableName = "track_analysis")
data class TrackAnalysisEntity(
    @PrimaryKey val trackHash: String,
    val uriString: String,
    val title: String,
    val artist: String,
    val durationMs: Long,
    val fileSizeBytes: Long,
    val lastModifiedMs: Long,
    val bpm: Double?,
    val downbeatFrame: Long,
    val isUserEditedGrid: Boolean,
    val camelotKey: String?,
    val musicalKey: String?,
    val peaksFilePath: String?,
    val analyzedAtMs: Long,
)

@Entity(
    tableName = "hot_cues",
    primaryKeys = ["trackHash", "slot"],
)
data class HotCueEntity(
    val trackHash: String,
    val slot: Int,
    val framePosition: Long,
    val colorArgb: Long,
)

@Entity(tableName = "stem_cache")
data class StemCacheEntity(
    @PrimaryKey val trackHash: String,
    val dirPath: String,
    val totalFrames: Long,
    val sizeBytes: Long,
    val lastAccessedMs: Long,
)
