package com.mixdeck.dj.di

import android.content.Context
import androidx.room.Room
import com.mixdeck.dj.data.FolderRootDao
import com.mixdeck.dj.data.HotCueDao
import com.mixdeck.dj.data.MixDeckDatabase
import com.mixdeck.dj.data.StemCacheDao
import com.mixdeck.dj.data.TrackAnalysisDao
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import javax.inject.Qualifier
import javax.inject.Singleton

@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class IoDispatcher

@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class AnalysisDispatcher

@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class StemDispatcher

@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class AppScope

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): MixDeckDatabase =
        Room.databaseBuilder(context, MixDeckDatabase::class.java, "mixdeck.db")
            .fallbackToDestructiveMigration(dropAllTables = true)
            .build()

    @Provides
    fun provideFolderRootDao(db: MixDeckDatabase): FolderRootDao = db.folderRootDao()

    @Provides
    fun provideTrackAnalysisDao(db: MixDeckDatabase): TrackAnalysisDao = db.trackAnalysisDao()

    @Provides
    fun provideHotCueDao(db: MixDeckDatabase): HotCueDao = db.hotCueDao()

    @Provides
    fun provideStemCacheDao(db: MixDeckDatabase): StemCacheDao = db.stemCacheDao()

    @Provides
    @Singleton
    @IoDispatcher
    fun provideIoDispatcher(): CoroutineDispatcher = Dispatchers.IO

    @OptIn(ExperimentalCoroutinesApi::class)
    @Provides
    @Singleton
    @AnalysisDispatcher
    fun provideAnalysisDispatcher(): CoroutineDispatcher = Dispatchers.Default.limitedParallelism(2)

    @OptIn(ExperimentalCoroutinesApi::class)
    @Provides
    @Singleton
    @StemDispatcher
    fun provideStemDispatcher(): CoroutineDispatcher = Dispatchers.Default.limitedParallelism(1)

    @Provides
    @Singleton
    @AppScope
    fun provideAppScope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
}
