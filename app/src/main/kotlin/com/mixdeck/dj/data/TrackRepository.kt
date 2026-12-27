package com.mixdeck.dj.data

import android.net.Uri
import com.mixdeck.dj.di.IoDispatcher
import com.mixdeck.dj.model.FolderRoot
import com.mixdeck.dj.model.HotCue
import com.mixdeck.dj.model.TrackMetadata
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class TrackRepository @Inject constructor(
    private val folderRootDao: FolderRootDao,
    private val trackAnalysisDao: TrackAnalysisDao,
    private val hotCueDao: HotCueDao,
    private val stemCacheDao: StemCacheDao,
    private val scanner: SafLibraryScanner,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) {
    val folderRoots: Flow<List<FolderRoot>> = folderRootDao.observeAll().map { rows ->
        rows.map { FolderRoot(it.uriString, it.displayName, it.addedAtMs) }
    }

    suspend fun addFolderRoot(treeUri: Uri): FolderRoot = withContext(ioDispatcher) {
        val displayName = scanner.persistTreePermission(treeUri)
        val entity = FolderRootEntity(
            uriString = treeUri.toString(),
            displayName = displayName,
            addedAtMs = System.currentTimeMillis(),
        )
        folderRootDao.upsert(entity)
        FolderRoot(entity.uriString, entity.displayName, entity.addedAtMs)
    }

    suspend fun removeFolderRoot(uriString: String) = withContext(ioDispatcher) {
        folderRootDao.delete(uriString)
    }

    suspend fun browseFolder(folderUri: String): FolderScanResult = withContext(ioDispatcher) {
        val scanned = scanner.scanFolder(folderUri, recursive = false)
        val enriched = enrichWithCachedMetadata(scanned.tracks)
        scanned.copy(tracks = enriched)
    }

    suspend fun scanFolderRecursive(folderUri: String): List<TrackMetadata> = withContext(ioDispatcher) {
        enrichWithCachedMetadata(scanner.scanAllAudioRecursive(folderUri))
    }

    suspend fun enrichWithCachedMetadata(tracks: List<TrackMetadata>): List<TrackMetadata> = withContext(ioDispatcher) {
        if (tracks.isEmpty()) return@withContext emptyList()
        val hashes = tracks.map { it.trackHash }.distinct()
        val analyses = HashMap<String, TrackAnalysisEntity>(hashes.size)
        val cachedStems = HashSet<String>()
        for (chunk in hashes.chunked(500)) {
            trackAnalysisDao.getByHashes(chunk).forEach { analyses[it.trackHash] = it }
            stemCacheDao.getByHashes(chunk).forEach { cachedStems.add(it.trackHash) }
        }
        tracks.map { t ->
            val a = analyses[t.trackHash]
            t.copy(
                artist = a?.artist?.takeIf { it.isNotBlank() } ?: t.artist,
                durationMs = a?.durationMs?.takeIf { it > 0L } ?: t.durationMs,
                bpm = a?.bpm ?: t.bpm,
                downbeatFrame = a?.downbeatFrame ?: t.downbeatFrame,
                isUserEditedGrid = a?.isUserEditedGrid ?: false,
                camelotKey = a?.camelotKey ?: t.camelotKey,
                musicalKey = a?.musicalKey ?: t.musicalKey,
                peaksFilePath = a?.peaksFilePath,
                hasStemsCached = t.trackHash in cachedStems,
            )
        }
    }

    suspend fun getAnalysis(trackHash: String): TrackAnalysisEntity? = withContext(ioDispatcher) {
        trackAnalysisDao.getByHash(trackHash)
    }

    suspend fun saveAnalysis(entity: TrackAnalysisEntity) = withContext(ioDispatcher) {
        trackAnalysisDao.upsert(entity)
    }

    suspend fun updateBeatGrid(
        trackHash: String,
        bpm: Double,
        downbeatFrame: Long,
        isUserEdited: Boolean,
        fallbackTrack: TrackMetadata? = null,
    ) = withContext(ioDispatcher) {
        val existing = trackAnalysisDao.getByHash(trackHash)
        if (existing != null) {
            trackAnalysisDao.updateBeatGrid(trackHash, bpm, downbeatFrame, isUserEdited)
        } else if (fallbackTrack != null) {
            trackAnalysisDao.upsert(
                TrackAnalysisEntity(
                    trackHash = trackHash,
                    uriString = fallbackTrack.uriString,
                    title = fallbackTrack.title,
                    artist = fallbackTrack.artist,
                    durationMs = fallbackTrack.durationMs,
                    fileSizeBytes = fallbackTrack.fileSizeBytes,
                    lastModifiedMs = fallbackTrack.lastModifiedMs,
                    bpm = bpm,
                    downbeatFrame = downbeatFrame,
                    isUserEditedGrid = isUserEdited,
                    camelotKey = fallbackTrack.camelotKey,
                    musicalKey = fallbackTrack.musicalKey,
                    peaksFilePath = fallbackTrack.peaksFilePath,
                    analyzedAtMs = System.currentTimeMillis(),
                ),
            )
        }
    }

    suspend fun getHotCues(trackHash: String): List<HotCue?> = withContext(ioDispatcher) {
        val rows = hotCueDao.getForTrack(trackHash)
        val result = MutableList<HotCue?>(4) { null }
        for (row in rows) {
            if (row.slot in 0..3) {
                result[row.slot] = HotCue(row.slot, row.framePosition, row.colorArgb)
            }
        }
        result
    }

    suspend fun saveHotCue(trackHash: String, cue: HotCue) = withContext(ioDispatcher) {
        hotCueDao.upsert(HotCueEntity(trackHash, cue.slot, cue.framePosition, cue.colorArgb))
    }

    suspend fun deleteHotCue(trackHash: String, slot: Int) = withContext(ioDispatcher) {
        hotCueDao.deleteSlot(trackHash, slot)
    }
}
