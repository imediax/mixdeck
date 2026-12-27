package com.mixdeck.dj.ui

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mixdeck.dj.audio.DjEngineController
import com.mixdeck.dj.data.TrackRepository
import com.mixdeck.dj.model.BrowserFolderItem
import com.mixdeck.dj.model.CrossfaderCurve
import com.mixdeck.dj.model.DeckId
import com.mixdeck.dj.model.DjSessionState
import com.mixdeck.dj.model.FolderRoot
import com.mixdeck.dj.model.PitchRange
import com.mixdeck.dj.model.SyncMode
import com.mixdeck.dj.model.TrackMetadata
import com.mixdeck.dj.model.TrackSortOrder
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
) : ViewModel() {

    val session: StateFlow<DjSessionState> = engine.session

    val folderRoots: StateFlow<List<FolderRoot>> = repository.folderRoots
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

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
        engine.loadTrack(deckId, track)
        closeBrowser()
    }

    fun togglePlayPause(deckId: DeckId) = engine.togglePlayPause(deckId)
    fun seekFrame(deckId: DeckId, frame: Long) = engine.seekFrame(deckId, frame)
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
    fun clearStatusMessage() = engine.postStatus(null)

    override fun onCleared() {
        super.onCleared()
        // Keep engine alive during configuration changes; MainActivity handles real exit.
    }
}
