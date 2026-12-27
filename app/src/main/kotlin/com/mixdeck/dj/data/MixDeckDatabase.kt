package com.mixdeck.dj.data

import androidx.room.Database
import androidx.room.RoomDatabase

@Database(
    entities = [
        FolderRootEntity::class,
        TrackAnalysisEntity::class,
        HotCueEntity::class,
        StemCacheEntity::class,
    ],
    version = 1,
    exportSchema = false,
)
abstract class MixDeckDatabase : RoomDatabase() {
    abstract fun folderRootDao(): FolderRootDao
    abstract fun trackAnalysisDao(): TrackAnalysisDao
    abstract fun hotCueDao(): HotCueDao
    abstract fun stemCacheDao(): StemCacheDao
}
