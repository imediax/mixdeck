package com.mixdeck.dj.ui

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mixdeck.dj.analysis.TrackAnalysisCoordinator
import com.mixdeck.dj.audio.DjEngineController
import com.mixdeck.dj.audio.MixRecorderController
import com.mixdeck.dj.automix.AutoMixController
import com.mixdeck.dj.data.TrackRepository
import com.mixdeck.dj.model.BrowserFolderItem
import com.mixdeck.dj.model.CrossfaderCurve
import com.mixdeck.dj.model.DeckId
import com.mixdeck.dj.model.DjSessionState
import com.mixdeck.dj.model.FolderAnalysisProgress
import com.mixdeck.dj.model.FolderRoot
import com.mixdeck.dj.model.FxSlotState
import com.mixdeck.dj.model.PitchRange
import com.mixdeck.dj.model.RecordingFormat
import com.mixdeck.dj.model.StemId
import com.mixdeck.dj.model.StemModelState
import com.mixdeck.dj.model.SyncMode
import com.mixdeck.dj.model.TrackMetadata
import com.mixdeck.dj.model.TrackSortOrder
import com.mixdeck.dj.stems.OnnxStemSeparator
import com.mixdeck.dj.stems.StemModelManager
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class FolderBrowserUiState(
    val isOpen: Boolean = false,
    val breadcrumbs: List<BrowserFolderItem> = emptyList(),
    val subfolders: List<BrowserFolderItem> = emptyList(),
    val tracks: List<TrackMetadata> = emptyList(),
    val searchQuery: String = "",
    val sortOrder: TrackSortOrder = TrackSortOrder.TITLE,
    val isLoading: Boolean = false,
    val error: String? = null,
)

@HiltViewModel
class DjViewModel @Inject constructor(
    private val engine: DjEngineController,
    private val repository: TrackRepository,
    private val analysisCoordinator: TrackAnalysisCoordinator,
    private val recorder: MixRecorderController,
    private val stemSeparator: OnnxStemSeparator,
    private val stemModelManager: StemModelManager,
    private val autoMixController: AutoMixController,
) : ViewModel() {

    val session: StateFlow<DjSessionState> = engine.session

    val folderRoots: StateFlow<List<FolderRoot>> = repository.folderRoots
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val folderAnalysisProgress: StateFlow<FolderAnalysisProgress> = analysisCoordinator.folderProgress

    val stemModelState: StateFlow<StemModelState> = stemModelManager.modelState

    private val _showStemModelSheet = MutableStateFlow(false)
    val showStemModelSheet: StateFlow<Boolean> = _showStemModelSheet.asStateFlow()

    private val _browser = MutableStateFlow(FolderBrowserUiState())
    val browser: StateFlow<FolderBrowserUiState> = _browser.asStateFlow()

    init {
        engine.startEngine()
    }

    fun openBrowser() {
        _browser.update { it.copy(isOpen = true, error = null) }
    }

    fun closeBrowser() {
        _browser.update { it.copy(isOpen = false) }
    }

    fun addFolderRoot(treeUri: Uri) {
        viewModelScope.launch {
            try {
                val root = repository.addFolderRoot(treeUri)
                navigateToFolder(BrowserFolderItem(root.uriString, root.displayName), resetBreadcrumbs = true)
            } catch (t: Throwable) {
                _browser.update { it.copy(error = t.message ?: "Could not add folder") }
            }
        }
    }

    fun removeFolderRoot(uriString: String) {
        viewModelScope.launch {
            repository.removeFolderRoot(uriString)
            if (_browser.value.breadcrumbs.firstOrNull()?.uriString == uriString) {
                _browser.update { it.copy(breadcrumbs = emptyList(), subfolders = emptyList(), tracks = emptyList()) }
            }
        }
    }

    fun navigateToFolder(folder: BrowserFolderItem, resetBreadcrumbs: Boolean = false) {
        viewModelScope.launch {
            _browser.update { it.copy(isLoading = true, error = null) }
            try {
                val result = repository.browseFolder(folder.uriString)
                _browser.update { cur ->
                    val nextCrumbs = if (resetBreadcrumbs) {
                        listOf(folder)
                    } else {
                        val existingIdx = cur.breadcrumbs.indexOfFirst { it.uriString == folder.uriString }
                        if (existingIdx >= 0) cur.breadcrumbs.take(existingIdx + 1)
                        else cur.breadcrumbs + folder
                    }
                    cur.copy(
                        breadcrumbs = nextCrumbs,
                        subfolders = result.subfolders,
                        tracks = result.tracks,
                        isLoading = false,
                        error = null,
                    )
                }
            } catch (t: Throwable) {
                _browser.update { it.copy(isLoading = false, error = t.message ?: "Folder unreadable") }
            }
        }
    }

    fun analyzeCurrentFolder() {
        val current = _browser.value.breadcrumbs.lastOrNull() ?: return
        analysisCoordinator.analyzeFolderBatch(current.uriString) {
            navigateToFolder(current, resetBreadcrumbs = false)
        }
    }

    fun navigateToRootList() {
        _browser.update { it.copy(breadcrumbs = emptyList(), subfolders = emptyList(), tracks = emptyList(), error = null) }
    }

    fun updateSearch(query: String) {
        _browser.update { it.copy(searchQuery = query) }
    }

    fun updateSortOrder(order: TrackSortOrder) {
        _browser.update { it.copy(sortOrder = order) }
    }

    fun loadTrackToDeck(deckId: DeckId, track: TrackMetadata) {
        engine.loadTrack(deckId, track) { enrichedTrack, pcmFile, totalFrames ->
            analysisCoordinator.analyzeDeckTrackAsync(deckId, enrichedTrack, pcmFile)
            viewModelScope.launch {
                stemSeparator.tryLoadCachedStemsForDeck(deckId, enrichedTrack.trackHash, totalFrames)
            }
        }
        closeBrowser()
    }

    fun togglePlayPause(deckId: DeckId) = engine.togglePlayPause(deckId)
    fun togglePlayBoth() = engine.togglePlayBoth()
    fun onCueDown(deckId: DeckId) = engine.onCueDown(deckId)
    fun onCueUp(deckId: DeckId) = engine.onCueUp(deckId)
    fun seekFrame(deckId: DeckId, frame: Long) = engine.seekFrame(deckId, frame)
    fun setScratchState(deckId: DeckId, touching: Boolean, velocity: Float) =
        engine.setScratchState(deckId, touching, velocity)
    fun setPitchBend(deckId: DeckId, nudge: Float) = engine.setPitchBend(deckId, nudge)

    fun setTempoSlider(deckId: DeckId, value: Float) = engine.setTempoSlider(deckId, value)
    fun cyclePitchRange(deckId: DeckId) {
        val current = session.value.deck(deckId).pitchRange
        val next = when (current) {
            PitchRange.R8 -> PitchRange.R16
            PitchRange.R16 -> PitchRange.R50
            PitchRange.R50 -> PitchRange.R8
        }
        engine.setPitchRange(deckId, next)
    }
    fun toggleKeyLock(deckId: DeckId) = engine.toggleKeyLock(deckId)
    fun setChannelVolume(deckId: DeckId, volume: Float) = engine.setChannelVolume(deckId, volume)
    fun setCrossfader(position: Float) = engine.setCrossfader(position)
    fun setCrossfaderCurve(curve: CrossfaderCurve) = engine.setCrossfaderCurve(curve)
    fun setMasterDeck(deckId: DeckId) = engine.setMasterDeck(deckId)
    fun setSyncMode(mode: SyncMode) = engine.setSyncMode(mode)
    fun toggleSync(deckId: DeckId) = engine.toggleSync(deckId)
    fun updateBeatGrid(deckId: DeckId, bpm: Double, downbeatFrame: Long, saveToDb: Boolean) =
        engine.updateBeatGridLive(deckId, bpm, downbeatFrame, saveToDb)
    fun resetAutoBeatGrid(deckId: DeckId) = analysisCoordinator.reanalyzeAutoBeatGrid(deckId)

    fun setEq(deckId: DeckId, low: Float, mid: Float, high: Float) = engine.setEq(deckId, low, mid, high)
    fun toggleEqKill(deckId: DeckId, band: Int) = engine.toggleEqKill(deckId, band)
    fun setFilter(deckId: DeckId, value: Float) = engine.setFilter(deckId, value)
    fun updateFx(deckId: DeckId, fx: FxSlotState) = engine.updateFx(deckId, fx)
    fun onHotCueTap(deckId: DeckId, slot: Int) = engine.onHotCueTap(deckId, slot)
    fun clearHotCue(deckId: DeckId, slot: Int) = engine.clearHotCue(deckId, slot)
    fun toggleAutoLoop(deckId: DeckId, bars: Float) = engine.toggleAutoLoop(deckId, bars)
    fun clearLoop(deckId: DeckId) = engine.clearLoop(deckId)
    fun toggleRecording() = recorder.toggleRecording()
    fun toggleRecordingFormat() {
        val cur = session.value.recording.format
        recorder.setFormat(if (cur == RecordingFormat.WAV) RecordingFormat.AAC else RecordingFormat.WAV)
    }

    fun onSplitStemsClick(deckId: DeckId) {
        val started = stemSeparator.startSeparation(deckId)
        if (!started) {
            _showStemModelSheet.value = true
        }
    }
    fun cancelStemSeparation(deckId: DeckId) = stemSeparator.cancelSeparation(deckId)
    fun setStemGain(deckId: DeckId, stemId: StemId, gain: Float) = engine.setStemGain(deckId, stemId, gain)
    fun toggleStemMute(deckId: DeckId, stemId: StemId) = engine.toggleStemMute(deckId, stemId)
    fun toggleStemSolo(deckId: DeckId, stemId: StemId) = engine.toggleStemSolo(deckId, stemId)
    fun presetAcapella(deckId: DeckId) = engine.setDeckStemPresetAcapella(deckId)
    fun presetInstrumental(deckId: DeckId) = engine.setDeckStemPresetInstrumental(deckId)

    fun openStemModelSheet() { _showStemModelSheet.value = true }
    fun closeStemModelSheet() { _showStemModelSheet.value = false }
    fun downloadStemModel() = stemModelManager.downloadModel()
    fun cancelStemDownload() = stemModelManager.cancelDownload()
    fun importStemModel(uri: Uri) = stemModelManager.importLocalModel(uri)
    fun removeStemModel() {
        viewModelScope.launch { stemModelManager.removeModels() }
    }

    fun clearStatusMessage() = engine.postStatus(null)

    fun onAutoMixOpenClick() = autoMixController.openAndPlan()
    fun onAutoMixNowClick() {
        if (!autoMixController.runMixNow()) {
            _showStemModelSheet.value = true
        }
    }
    fun onAutoMixArmClick() = autoMixController.armAutoMix()
    fun onAutoMixCycleStyle() = autoMixController.cycleStylePreference()
    fun onAutoMixToggleStems() {
        if (!autoMixController.toggleStemsEnabled()) {
            _showStemModelSheet.value = true
        }
    }
    fun onAutoMixNudgeOutBars(deltaBars: Int) = autoMixController.nudgeMixOutBars(deltaBars)
    fun onAutoMixCancelOrDismiss() = autoMixController.dismissBar()
    fun resetDeckPitchSemiTones(deckId: DeckId) = engine.resetPitchSemiTones(deckId)
}
