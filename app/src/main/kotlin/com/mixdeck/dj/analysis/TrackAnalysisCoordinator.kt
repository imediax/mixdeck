package com.mixdeck.dj.analysis

import android.content.Context
import android.net.Uri
import com.mixdeck.dj.audio.DjEngineController
import com.mixdeck.dj.data.TrackAnalysisEntity
import com.mixdeck.dj.data.TrackRepository
import com.mixdeck.dj.di.AnalysisDispatcher
import com.mixdeck.dj.di.AppScope
import com.mixdeck.dj.di.IoDispatcher
import com.mixdeck.dj.model.BeatGrid
import com.mixdeck.dj.model.DeckId
import com.mixdeck.dj.model.FolderAnalysisProgress
import com.mixdeck.dj.model.TrackMetadata
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class TrackAnalysisCoordinator @Inject constructor(
    @ApplicationContext private val context: Context,
    private val repository: TrackRepository,
    private val decoder: MediaCodecAudioDecoder,
    private val engine: DjEngineController,
    @AnalysisDispatcher private val analysisDispatcher: CoroutineDispatcher,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    @AppScope private val appScope: CoroutineScope,
) {
    private val peaksDir: File = File(context.filesDir, "peaks").apply { mkdirs() }

    private val _folderProgress = MutableStateFlow(FolderAnalysisProgress())
    val folderProgress: StateFlow<FolderAnalysisProgress> = _folderProgress.asStateFlow()

    private var batchJob: Job? = null

    fun analyzeDeckTrackAsync(deckId: DeckId, track: TrackMetadata, pcmFile: File) {
        engine.setAnalyzing(deckId, true)
        appScope.launch(analysisDispatcher) {
            try {
                val existing = repository.getAnalysis(track.trackHash)
                val peaksFile = existing?.peaksFilePath?.let { File(it) } ?: File(peaksDir, "${track.trackHash}.peaks")

                val peaks = WaveformPeakExtractor.loadFromFile(track.trackHash, peaksFile)
                    ?: WaveformPeakExtractor.extractFromStereoPcm(track.trackHash, pcmFile).also {
                        WaveformPeakExtractor.saveToFile(it, peaksFile)
                    }

                val grid: BeatGrid
                val camelotKey: String
                val musicalKey: String

                if (existing?.bpm != null && existing.bpm > 0.0 && existing.camelotKey != null) {
                    grid = BeatGrid(existing.bpm, existing.downbeatFrame, existing.isUserEditedGrid)
                    camelotKey = existing.camelotKey
                    musicalKey = existing.musicalKey ?: existing.camelotKey
                } else {
                    val detectedGrid = BeatGridAnalyzer.analyzeFile(pcmFile)
                    grid = if (existing?.isUserEditedGrid == true && existing.bpm != null && existing.bpm > 0.0) {
                        BeatGrid(existing.bpm, existing.downbeatFrame, true)
                    } else {
                        detectedGrid
                    }
                    val key = KeyAnalyzer.analyzeFile(pcmFile)
                    camelotKey = key.camelotKey
                    musicalKey = key.musicalKey

                    repository.saveAnalysis(
                        TrackAnalysisEntity(
                            trackHash = track.trackHash,
                            uriString = track.uriString,
                            title = track.title,
                            artist = track.artist,
                            durationMs = track.durationMs,
                            fileSizeBytes = track.fileSizeBytes,
                            lastModifiedMs = track.lastModifiedMs,
                            bpm = grid.bpm,
                            downbeatFrame = grid.downbeatFrame,
                            isUserEditedGrid = grid.isUserEdited,
                            camelotKey = camelotKey,
                            musicalKey = musicalKey,
                            peaksFilePath = peaksFile.absolutePath,
                            analyzedAtMs = System.currentTimeMillis(),
                        ),
                    )
                }

                engine.applyAnalysisResult(deckId, track.trackHash, grid, camelotKey, musicalKey, peaks)
            } catch (t: Throwable) {
                engine.setAnalyzing(deckId, false)
                engine.postStatus("Analysis error: ${t.message ?: "failed"}")
            }
        }
    }

    fun analyzeFolderBatch(folderUri: String, onTrackUpdated: () -> Unit) {
        if (batchJob?.isActive == true) return
        batchJob = appScope.launch(analysisDispatcher) {
            try {
                val allTracks = repository.scanFolderRecursive(folderUri)
                val unanalyzed = allTracks.filter { it.bpm == null || it.camelotKey == null || it.peaksFilePath == null }
                if (unanalyzed.isEmpty()) {
                    engine.postStatus("All tracks in folder already analyzed")
                    return@launch
                }
                _folderProgress.value = FolderAnalysisProgress(true, 0, unanalyzed.size, "")

                unanalyzed.forEachIndexed { idx, track ->
                    if (!isActive) return@launch
                    _folderProgress.value = FolderAnalysisProgress(true, idx, unanalyzed.size, track.title)
                    try {
                        val decoded = withContext(ioDispatcher) {
                            decoder.decodeToCanonicalPcm(Uri.parse(track.uriString), track.trackHash, track.title)
                        }
                        val peaksFile = File(peaksDir, "${track.trackHash}.peaks")
                        if (!peaksFile.exists()) {
                            val peaks = WaveformPeakExtractor.extractFromStereoPcm(track.trackHash, decoded.pcmFile)
                            WaveformPeakExtractor.saveToFile(peaks, peaksFile)
                        }
                        val grid = BeatGridAnalyzer.analyzeFile(decoded.pcmFile)
                        val key = KeyAnalyzer.analyzeFile(decoded.pcmFile)
                        repository.saveAnalysis(
                            TrackAnalysisEntity(
                                trackHash = track.trackHash,
                                uriString = track.uriString,
                                title = track.title,
                                artist = track.artist,
                                durationMs = track.durationMs,
                                fileSizeBytes = track.fileSizeBytes,
                                lastModifiedMs = track.lastModifiedMs,
                                bpm = grid.bpm,
                                downbeatFrame = grid.downbeatFrame,
                                isUserEditedGrid = false,
                                camelotKey = key.camelotKey,
                                musicalKey = key.musicalKey,
                                peaksFilePath = peaksFile.absolutePath,
                                analyzedAtMs = System.currentTimeMillis(),
                            ),
                        )
                    } catch (_: Throwable) {
                        // Skip individual unreadable files cleanly
                    }
                }
                onTrackUpdated()
                engine.postStatus("Analyzed ${unanalyzed.size} tracks")
            } finally {
                _folderProgress.value = FolderAnalysisProgress()
            }
        }
    }

    fun reanalyzeAutoBeatGrid(deckId: DeckId) {
        val deck = engine.session.value.deck(deckId)
        val track = deck.track ?: return
        val pcmPath = track.pcmCachePath ?: return
        val pcmFile = File(pcmPath)
        if (!pcmFile.exists()) return
        appScope.launch(analysisDispatcher) {
            val grid = BeatGridAnalyzer.analyzeFile(pcmFile)
            engine.getNativeEngine().setBeatGrid(deckId.index, grid.bpm, grid.downbeatFrame)
            repository.updateBeatGrid(track.trackHash, grid.bpm, grid.downbeatFrame, isUserEdited = false)
            engine.updateDeck(deckId) {
                it.copy(
                    beatGrid = grid,
                    effectiveBpm = grid.bpm * it.effectiveRatio.toDouble(),
                    track = it.track?.copy(bpm = grid.bpm, downbeatFrame = grid.downbeatFrame, isUserEditedGrid = false),
                )
            }
            engine.postStatus("Deck ${deckId.name}: reset grid to ${"%.2f".format(grid.bpm)} BPM")
        }
    }
}
