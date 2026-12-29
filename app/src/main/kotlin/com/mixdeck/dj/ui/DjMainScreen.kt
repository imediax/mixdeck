package com.mixdeck.dj.ui

import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mixdeck.dj.audio.TempoSyncMath
import com.mixdeck.dj.model.CrossfaderCurve
import com.mixdeck.dj.model.DeckId
import com.mixdeck.dj.model.DeckState
import com.mixdeck.dj.model.DjSessionState
import com.mixdeck.dj.model.SyncMode
import com.mixdeck.dj.ui.automix.AutoMixBar
import com.mixdeck.dj.ui.automix.AutoMixTriggerPill
import com.mixdeck.dj.ui.browser.FolderBrowserSheet
import com.mixdeck.dj.ui.deck.BeatGridEditDrawer
import com.mixdeck.dj.ui.deck.JogWheel
import com.mixdeck.dj.ui.fx.LiveFxPanel
import com.mixdeck.dj.ui.mixer.LandscapeCenterMixer
import com.mixdeck.dj.ui.mixer.PortraitMixerPanel
import com.mixdeck.dj.ui.pads.PerformancePadsPanel
import com.mixdeck.dj.ui.stems.DualDeckStemPanel
import com.mixdeck.dj.ui.stems.SingleDeckStemPanel
import com.mixdeck.dj.ui.stems.StemModelSetupSheet
import com.mixdeck.dj.ui.theme.MixDeckColors
import com.mixdeck.dj.ui.waveforms.ParallelWaveformStack

private enum class PortraitTab(val label: String) {
    MIXER("MIXER"),
    STEMS("STEMS"),
    PADS("PADS"),
    FX("FX"),
    GRID("GRID"),
}

private enum class LandscapeDeckTab(val label: String) {
    STEMS("STEMS"),
    PADS("PADS"),
    FX("FX"),
    GRID("GRID"),
}

@Composable
fun DjMainScreen(
    viewModel: DjViewModel = hiltViewModel(),
) {
    val session by viewModel.session.collectAsStateWithLifecycle()
    val browserState by viewModel.browser.collectAsStateWithLifecycle()
    val folderRoots by viewModel.folderRoots.collectAsStateWithLifecycle()
    val folderProgress by viewModel.folderAnalysisProgress.collectAsStateWithLifecycle()
    val stemModelState by viewModel.stemModelState.collectAsStateWithLifecycle()
    val showStemModelSheet by viewModel.showStemModelSheet.collectAsStateWithLifecycle()
    val snackbarHost = remember { SnackbarHostState() }
    val config = LocalConfiguration.current
    val isLandscape = config.orientation == Configuration.ORIENTATION_LANDSCAPE

    var activePortraitTab by remember { mutableStateOf(PortraitTab.MIXER) }
    var selectedEditDeck by remember { mutableStateOf(DeckId.A) }
    var landscapeTabA by remember { mutableStateOf(LandscapeDeckTab.PADS) }
    var landscapeTabB by remember { mutableStateOf(LandscapeDeckTab.FX) }

    LaunchedEffect(session.statusMessage) {
        val msg = session.statusMessage ?: return@LaunchedEffect
        snackbarHost.showSnackbar(msg)
        viewModel.clearStatusMessage()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MixDeckColors.Background)
            .safeDrawingPadding(),
    ) {
        if (isLandscape) {
            LandscapeLayout(
                session = session,
                tabA = landscapeTabA,
                tabB = landscapeTabB,
                onTabA = { landscapeTabA = it },
                onTabB = { landscapeTabB = it },
                viewModel = viewModel,
            )
        } else {
            PortraitLayout(
                session = session,
                activeTab = activePortraitTab,
                selectedDeck = selectedEditDeck,
                onTabSelect = { activePortraitTab = it },
                onSelectDeck = { selectedEditDeck = it },
                viewModel = viewModel,
            )
        }

        SnackbarHost(
            hostState = snackbarHost,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 58.dp),
        )
    }

    FolderBrowserSheet(
        state = browserState,
        roots = folderRoots,
        onAddFolder = viewModel::addFolderRoot,
        onRemoveRoot = viewModel::removeFolderRoot,
        onOpenFolder = viewModel::navigateToFolder,
        onBackToRoots = viewModel::navigateToRootList,
        onSearchChange = viewModel::updateSearch,
        onSortChange = viewModel::updateSortOrder,
        onLoadTrack = viewModel::loadTrackToDeck,
        onDismiss = viewModel::closeBrowser,
        onAnalyzeFolder = viewModel::analyzeCurrentFolder,
        isAnalyzingFolder = folderProgress.isRunning,
    )

    StemModelSetupSheet(
        visible = showStemModelSheet,
        modelState = stemModelState,
        onDownload = viewModel::downloadStemModel,
        onCancelDownload = viewModel::cancelStemDownload,
        onImportUri = viewModel::importStemModel,
        onRemoveModel = viewModel::removeStemModel,
        onDismiss = viewModel::closeStemModelSheet,
    )
}

@Composable
private fun PortraitLayout(
    session: DjSessionState,
    activeTab: PortraitTab,
    selectedDeck: DeckId,
    onTabSelect: (PortraitTab) -> Unit,
    onSelectDeck: (DeckId) -> Unit,
    viewModel: DjViewModel,
) {
    Column(modifier = Modifier.fillMaxSize()) {
        TopAppHeader(session = session, viewModel = viewModel)

        ParallelWaveformStack(
            deckA = session.deckA,
            deckB = session.deckB,
            onSeek = viewModel::seekFrame,
            onToggleMaster = viewModel::setMasterDeck,
            onToggleSync = viewModel::toggleSync,
            compact = false,
            autoMixPlan = session.autoMix.plan.takeIf { session.autoMix.visible },
            onResetPitchSemiTones = viewModel::resetDeckPitchSemiTones,
        )

        // Side-by-side Tactile Jog Wheels + Pitch + Transport + Centered Play Both Pill
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MixDeckColors.Background)
                .padding(horizontal = 6.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            PortraitDeckUnit(
                deck = session.deckA,
                accent = MixDeckColors.DeckA,
                dimAccent = MixDeckColors.DeckADim,
                viewModel = viewModel,
                modifier = Modifier.weight(1f),
            )
            Box(modifier = Modifier.width(1.dp).height(150.dp).background(MixDeckColors.Divider))
            PortraitDeckUnit(
                deck = session.deckB,
                accent = MixDeckColors.DeckB,
                dimAccent = MixDeckColors.DeckBDim,
                viewModel = viewModel,
                modifier = Modifier.weight(1f),
            )
        }

        // Dual-Deck Play/Pause Both + AutoMix Trigger Strip
        PlayBothStrip(
            session = session,
            onTogglePlayBoth = viewModel::togglePlayBoth,
            onAutoMixClick = viewModel::onAutoMixOpenClick,
            modifier = Modifier
                .fillMaxWidth()
                .background(MixDeckColors.Background)
                .padding(bottom = 5.dp),
        )

        if (session.autoMix.visible) {
            AutoMixBar(
                state = session.autoMix,
                onMixNow = viewModel::onAutoMixNowClick,
                onArm = viewModel::onAutoMixArmClick,
                onCycleStyle = viewModel::onAutoMixCycleStyle,
                onToggleStems = viewModel::onAutoMixToggleStems,
                onNudgeOutBars = viewModel::onAutoMixNudgeOutBars,
                onCancel = viewModel::onAutoMixCancelOrDismiss,
                compact = false,
            )
        }

        // Mode Tabs
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(34.dp)
                .background(MixDeckColors.Surface)
                .border(0.5.dp, MixDeckColors.Divider),
        ) {
            PortraitTab.entries.forEach { tab ->
                val selected = tab == activeTab
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .background(if (selected) MixDeckColors.SurfaceElevated else Color.Transparent)
                        .clickable { onTabSelect(tab) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = tab.label,
                        color = if (selected) MixDeckColors.DeckA else MixDeckColors.TextSecondary,
                        fontSize = 10.sp,
                        fontWeight = if (selected) FontWeight.Black else FontWeight.SemiBold,
                    )
                    if (selected) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .height(2.dp)
                                .background(MixDeckColors.DeckA),
                        )
                    }
                }
            }
        }

        // Contextual Control Panel
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .background(MixDeckColors.Surface),
        ) {
            if (activeTab == PortraitTab.PADS || activeTab == PortraitTab.FX || activeTab == PortraitTab.GRID) {
                DeckSelectorRow(selectedDeck = selectedDeck, onSelect = onSelectDeck)
            }
            when (activeTab) {
                PortraitTab.MIXER -> {
                    PortraitMixerPanel(
                        deckA = session.deckA,
                        deckB = session.deckB,
                        mixer = session.mixer,
                        onEqChange = viewModel::setEq,
                        onToggleKill = viewModel::toggleEqKill,
                        onFilterChange = viewModel::setFilter,
                        onVolumeChange = viewModel::setChannelVolume,
                    )
                }
                PortraitTab.PADS -> {
                    val d = session.deck(selectedDeck)
                    val accent = if (selectedDeck == DeckId.A) MixDeckColors.DeckA else MixDeckColors.DeckB
                    PerformancePadsPanel(
                        deck = d,
                        accent = accent,
                        onHotCueTap = { viewModel.onHotCueTap(d.id, it) },
                        onHotCueClear = { viewModel.clearHotCue(d.id, it) },
                        onToggleLoop = { viewModel.toggleAutoLoop(d.id, it) },
                        onClearLoop = { viewModel.clearLoop(d.id) },
                    )
                }
                PortraitTab.FX -> {
                    val d = session.deck(selectedDeck)
                    val accent = if (selectedDeck == DeckId.A) MixDeckColors.DeckA else MixDeckColors.DeckB
                    LiveFxPanel(
                        deck = d,
                        accent = accent,
                        onUpdateFx = { viewModel.updateFx(d.id, it) },
                    )
                }
                PortraitTab.GRID -> {
                    val d = session.deck(selectedDeck)
                    val accent = if (selectedDeck == DeckId.A) MixDeckColors.DeckA else MixDeckColors.DeckB
                    BeatGridEditDrawer(
                        deck = d,
                        accent = accent,
                        onUpdateGrid = { bpm, db, save -> viewModel.updateBeatGrid(d.id, bpm, db, save) },
                        onResetAuto = { viewModel.resetAutoBeatGrid(d.id) },
                    )
                }
                PortraitTab.STEMS -> {
                    DualDeckStemPanel(
                        deckA = session.deckA,
                        deckB = session.deckB,
                        onSplitClick = viewModel::onSplitStemsClick,
                        onCancelSplit = viewModel::cancelStemSeparation,
                        onStemGain = viewModel::setStemGain,
                        onToggleMute = viewModel::toggleStemMute,
                        onToggleSolo = viewModel::toggleStemSolo,
                        onAcapella = viewModel::presetAcapella,
                        onInstrumental = viewModel::presetInstrumental,
                    )
                }
            }
        }

        // Pinned Crossfader
        CrossfaderBar(
            value = session.mixer.crossfader,
            curve = session.mixer.crossfaderCurve,
            onValueChange = viewModel::setCrossfader,
            onCycleCurve = {
                val next = when (session.mixer.crossfaderCurve) {
                    CrossfaderCurve.SMOOTH -> CrossfaderCurve.LINEAR
                    CrossfaderCurve.LINEAR -> CrossfaderCurve.SHARP_CUT
                    CrossfaderCurve.SHARP_CUT -> CrossfaderCurve.SMOOTH
                }
                viewModel.setCrossfaderCurve(next)
            },
        )
    }
}

@Composable
private fun LandscapeLayout(
    session: DjSessionState,
    tabA: LandscapeDeckTab,
    tabB: LandscapeDeckTab,
    onTabA: (LandscapeDeckTab) -> Unit,
    onTabB: (LandscapeDeckTab) -> Unit,
    viewModel: DjViewModel,
) {
    Column(modifier = Modifier.fillMaxSize()) {
        TopAppHeader(session = session, viewModel = viewModel, compact = true)

        ParallelWaveformStack(
            deckA = session.deckA,
            deckB = session.deckB,
            onSeek = viewModel::seekFrame,
            onToggleMaster = viewModel::setMasterDeck,
            onToggleSync = viewModel::toggleSync,
            compact = true,
            autoMixPlan = session.autoMix.plan.takeIf { session.autoMix.visible },
            onResetPitchSemiTones = viewModel::resetDeckPitchSemiTones,
        )

        if (session.autoMix.visible) {
            AutoMixBar(
                state = session.autoMix,
                onMixNow = viewModel::onAutoMixNowClick,
                onArm = viewModel::onAutoMixArmClick,
                onCycleStyle = viewModel::onAutoMixCycleStyle,
                onToggleStems = viewModel::onAutoMixToggleStems,
                onNudgeOutBars = viewModel::onAutoMixNudgeOutBars,
                onCancel = viewModel::onAutoMixCancelOrDismiss,
                compact = true,
            )
        }

        Row(modifier = Modifier.fillMaxSize().padding(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            LandscapeDeckColumn(
                deck = session.deckA,
                accent = MixDeckColors.DeckA,
                dimAccent = MixDeckColors.DeckADim,
                activeTab = tabA,
                onTab = onTabA,
                viewModel = viewModel,
                modifier = Modifier.weight(1f).fillMaxHeight(),
            )
            // Center Mixer Column (3-Band EQ + Kills + Filter + VU + Crossfader)
            LandscapeCenterMixer(
                deckA = session.deckA,
                deckB = session.deckB,
                onEqChange = viewModel::setEq,
                onToggleKill = viewModel::toggleEqKill,
                onFilterChange = viewModel::setFilter,
                onVolumeChange = viewModel::setChannelVolume,
                topSlot = {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        PlayBothButton(
                            deckA = session.deckA,
                            deckB = session.deckB,
                            onClick = viewModel::togglePlayBoth,
                            compact = true,
                        )
                        AutoMixTriggerPill(
                            autoMix = session.autoMix,
                            enabled = session.deckA.track != null && session.deckB.track != null,
                            onClick = viewModel::onAutoMixOpenClick,
                            compact = true,
                        )
                    }
                },
                crossfaderSlot = {
                    CrossfaderBar(
                        value = session.mixer.crossfader,
                        curve = session.mixer.crossfaderCurve,
                        onValueChange = viewModel::setCrossfader,
                        onCycleCurve = {
                            val next = when (session.mixer.crossfaderCurve) {
                                CrossfaderCurve.SMOOTH -> CrossfaderCurve.LINEAR
                                CrossfaderCurve.LINEAR -> CrossfaderCurve.SHARP_CUT
                                CrossfaderCurve.SHARP_CUT -> CrossfaderCurve.SMOOTH
                            }
                            viewModel.setCrossfaderCurve(next)
                        },
                        compact = true,
                    )
                },
                modifier = Modifier
                    .width(176.dp)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(8.dp))
                    .background(MixDeckColors.Surface)
                    .border(0.5.dp, MixDeckColors.Divider, RoundedCornerShape(8.dp)),
            )
            LandscapeDeckColumn(
                deck = session.deckB,
                accent = MixDeckColors.DeckB,
                dimAccent = MixDeckColors.DeckBDim,
                activeTab = tabB,
                onTab = onTabB,
                viewModel = viewModel,
                modifier = Modifier.weight(1f).fillMaxHeight(),
            )
        }
    }
}

@Composable
private fun LandscapeDeckColumn(
    deck: DeckState,
    accent: Color,
    dimAccent: Color,
    activeTab: LandscapeDeckTab,
    onTab: (LandscapeDeckTab) -> Unit,
    viewModel: DjViewModel,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(MixDeckColors.Surface)
            .border(0.5.dp, MixDeckColors.Divider, RoundedCornerShape(8.dp))
            .padding(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
            JogWheel(
                deck = deck,
                accent = accent,
                onScratch = { t, v -> viewModel.setScratchState(deck.id, t, v) },
                onPitchBend = { viewModel.setPitchBend(deck.id, it) },
                modifier = Modifier.size(60.dp),
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    "${TempoSyncMath.formatFrameTime(deck.playheadFrame)} / ${TempoSyncMath.formatFrameTime(deck.totalFrames)}",
                    color = MixDeckColors.TextSecondary,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp,
                )
                TransportRow(deck = deck, accent = accent, dimAccent = dimAccent, viewModel = viewModel)
                Slider(
                    value = deck.tempoSlider,
                    onValueChange = { viewModel.setTempoSlider(deck.id, it) },
                    valueRange = -1f..1f,
                    colors = SliderDefaults.colors(thumbColor = accent, activeTrackColor = accent),
                    modifier = Modifier.height(24.dp),
                )
            }
        }
        Row(modifier = Modifier.fillMaxWidth().height(24.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            LandscapeDeckTab.entries.forEach { t ->
                val sel = t == activeTab
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(4.dp))
                        .background(if (sel) dimAccent else MixDeckColors.SurfaceElevated)
                        .clickable { onTab(t) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(t.label, color = if (sel) accent else MixDeckColors.TextSecondary, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
        Box(modifier = Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())) {
            when (activeTab) {
                LandscapeDeckTab.PADS -> PerformancePadsPanel(
                    deck = deck,
                    accent = accent,
                    onHotCueTap = { viewModel.onHotCueTap(deck.id, it) },
                    onHotCueClear = { viewModel.clearHotCue(deck.id, it) },
                    onToggleLoop = { viewModel.toggleAutoLoop(deck.id, it) },
                    onClearLoop = { viewModel.clearLoop(deck.id) },
                )
                LandscapeDeckTab.FX -> LiveFxPanel(
                    deck = deck,
                    accent = accent,
                    onUpdateFx = { viewModel.updateFx(deck.id, it) },
                )
                LandscapeDeckTab.GRID -> BeatGridEditDrawer(
                    deck = deck,
                    accent = accent,
                    onUpdateGrid = { bpm, db, save -> viewModel.updateBeatGrid(deck.id, bpm, db, save) },
                    onResetAuto = { viewModel.resetAutoBeatGrid(deck.id) },
                )
                LandscapeDeckTab.STEMS -> SingleDeckStemPanel(
                    deck = deck,
                    deckAccent = accent,
                    onSplitClick = { viewModel.onSplitStemsClick(deck.id) },
                    onCancelSplit = { viewModel.cancelStemSeparation(deck.id) },
                    onStemGain = { s, g -> viewModel.setStemGain(deck.id, s, g) },
                    onToggleMute = { s -> viewModel.toggleStemMute(deck.id, s) },
                    onToggleSolo = { s -> viewModel.toggleStemSolo(deck.id, s) },
                    onAcapella = { viewModel.presetAcapella(deck.id) },
                    onInstrumental = { viewModel.presetInstrumental(deck.id) },
                )
            }
        }
    }
}

@Composable
private fun PortraitDeckUnit(
    deck: DeckState,
    accent: Color,
    dimAccent: Color,
    viewModel: DjViewModel,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(contentAlignment = Alignment.Center) {
                JogWheel(
                    deck = deck,
                    accent = accent,
                    onScratch = { t, v -> viewModel.setScratchState(deck.id, t, v) },
                    onPitchBend = { viewModel.setPitchBend(deck.id, it) },
                    modifier = Modifier.size(102.dp),
                )
                if (deck.isLoading) {
                    CircularProgressIndicator(modifier = Modifier.size(28.dp), color = accent, strokeWidth = 2.5.dp)
                }
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    deck.pitchRange.label,
                    color = accent,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(MixDeckColors.SurfaceElevated)
                        .clickable { viewModel.cyclePitchRange(deck.id) }
                        .padding(horizontal = 5.dp, vertical = 2.dp),
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(if (deck.keyLock) MixDeckColors.SyncGreen.copy(alpha = 0.2f) else MixDeckColors.SurfaceElevated)
                        .clickable { viewModel.toggleKeyLock(deck.id) }
                        .padding(horizontal = 5.dp, vertical = 2.dp),
                ) {
                    Icon(
                        if (deck.keyLock) Icons.Default.Lock else Icons.Default.LockOpen,
                        contentDescription = "Key Lock",
                        tint = if (deck.keyLock) MixDeckColors.SyncGreen else MixDeckColors.TextMuted,
                        modifier = Modifier.size(10.dp),
                    )
                    Spacer(Modifier.width(2.dp))
                    Text("KL", color = if (deck.keyLock) MixDeckColors.SyncGreen else MixDeckColors.TextMuted, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                }
                Text(
                    TempoSyncMath.sanitizeRatioDisplay(deck.tempoSlider, deck.pitchRange),
                    color = MixDeckColors.TextPrimary,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 9.sp,
                )
            }
        }

        // Pitch Slider
        Slider(
            value = deck.tempoSlider,
            onValueChange = { viewModel.setTempoSlider(deck.id, it) },
            valueRange = -1f..1f,
            colors = SliderDefaults.colors(thumbColor = accent, activeTrackColor = accent),
            modifier = Modifier.fillMaxWidth().height(22.dp).padding(horizontal = 4.dp),
        )

        // Transport Buttons
        TransportRow(deck = deck, accent = accent, dimAccent = dimAccent, viewModel = viewModel)
    }
}

@Composable
private fun TransportRow(
    deck: DeckState,
    accent: Color,
    dimAccent: Color,
    viewModel: DjViewModel,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(if (deck.isPlaying) accent else MixDeckColors.SurfaceElevated)
                .border(1.dp, accent.copy(alpha = 0.6f), CircleShape)
                .clickable { viewModel.togglePlayPause(deck.id) },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                if (deck.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                contentDescription = "Play/Pause",
                tint = if (deck.isPlaying) Color.Black else accent,
                modifier = Modifier.size(20.dp),
            )
        }
        // Standard DJ Hold-to-Preview CUE button
        Box(
            modifier = Modifier
                .height(32.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(dimAccent)
                .border(1.dp, MixDeckColors.AmberWarn.copy(alpha = 0.7f), RoundedCornerShape(6.dp))
                .pointerInput(deck.id) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        viewModel.onCueDown(deck.id)
                        waitForUpOrCancellation()
                        viewModel.onCueUp(deck.id)
                    }
                }
                .padding(horizontal = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text("CUE", color = MixDeckColors.AmberWarn, fontSize = 10.sp, fontWeight = FontWeight.Black)
        }
        Box(
            modifier = Modifier
                .height(32.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(MixDeckColors.SurfaceElevated)
                .clickable { viewModel.openBrowser() }
                .padding(horizontal = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text("LOAD", color = accent, fontSize = 9.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun DeckSelectorRow(
    selectedDeck: DeckId,
    onSelect: (DeckId) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        DeckId.entries.forEach { id ->
            val sel = id == selectedDeck
            val accent = if (id == DeckId.A) MixDeckColors.DeckA else MixDeckColors.DeckB
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(24.dp)
                    .clip(RoundedCornerShape(5.dp))
                    .background(if (sel) accent.copy(alpha = 0.2f) else MixDeckColors.SurfaceElevated)
                    .border(0.5.dp, if (sel) accent else MixDeckColors.Divider, RoundedCornerShape(5.dp))
                    .clickable { onSelect(id) },
                contentAlignment = Alignment.Center,
            ) {
                Text("DECK ${id.name}", color = if (sel) accent else MixDeckColors.TextMuted, fontSize = 9.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun TopAppHeader(
    session: DjSessionState,
    viewModel: DjViewModel,
    compact: Boolean = false,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(if (compact) 36.dp else 44.dp)
            .background(MixDeckColors.Surface)
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = viewModel::openBrowser, modifier = Modifier.size(if (compact) 30.dp else 36.dp)) {
            Icon(Icons.Default.FolderOpen, contentDescription = "Folders", tint = MixDeckColors.DeckA, modifier = Modifier.size(20.dp))
        }
        Text(
            text = "MIXDECK",
            color = MixDeckColors.TextPrimary,
            fontWeight = FontWeight.Black,
            letterSpacing = 2.sp,
            fontSize = if (compact) 12.sp else 14.sp,
            modifier = Modifier.weight(1f),
        )
        // Live Master Mix Recorder Controls
        val rec = session.recording
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.padding(end = 6.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .clip(RoundedCornerShape(5.dp))
                    .background(if (rec.isRecording) MixDeckColors.KillRed else MixDeckColors.SurfaceElevated)
                    .clickable { viewModel.toggleRecording() }
                    .padding(horizontal = 7.dp, vertical = 4.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(if (rec.isRecording) Color.White else MixDeckColors.KillRed),
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    text = if (rec.isRecording) TempoSyncMath.formatDuration(rec.elapsedMs) else "REC",
                    color = Color.White,
                    fontSize = 9.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                )
            }
            Text(
                text = rec.format.label,
                color = if (rec.isRecording) MixDeckColors.TextMuted else MixDeckColors.DeckA,
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .background(MixDeckColors.Background)
                    .border(0.5.dp, MixDeckColors.Divider, RoundedCornerShape(4.dp))
                    .clickable(enabled = !rec.isRecording) { viewModel.toggleRecordingFormat() }
                    .padding(horizontal = 5.dp, vertical = 4.dp),
            )
        }
        // Sync mode toggle: BPM vs GRID
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(5.dp))
                .background(MixDeckColors.Background)
                .border(0.5.dp, MixDeckColors.Divider, RoundedCornerShape(5.dp)),
        ) {
            SyncMode.entries.forEach { mode ->
                val sel = session.mixer.syncMode == mode
                Text(
                    text = mode.name,
                    color = if (sel) Color.Black else MixDeckColors.TextSecondary,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .background(if (sel) MixDeckColors.SyncGreen else Color.Transparent)
                        .clickable { viewModel.setSyncMode(mode) }
                        .padding(horizontal = 7.dp, vertical = 4.dp),
                )
            }
        }
        IconButton(onClick = viewModel::openStemModelSheet, modifier = Modifier.size(if (compact) 28.dp else 32.dp)) {
            Icon(Icons.Default.Settings, contentDescription = "Stem Model Settings", tint = MixDeckColors.TextSecondary, modifier = Modifier.size(18.dp))
        }
    }
    HorizontalDivider(color = MixDeckColors.Divider)
}

@Composable
private fun PlayBothStrip(
    session: DjSessionState,
    onTogglePlayBoth: () -> Unit,
    onAutoMixClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PlayBothButton(
            deckA = session.deckA,
            deckB = session.deckB,
            onClick = onTogglePlayBoth,
            compact = false,
        )
        AutoMixTriggerPill(
            autoMix = session.autoMix,
            enabled = session.deckA.track != null && session.deckB.track != null,
            onClick = onAutoMixClick,
            compact = false,
        )
    }
}

@Composable
private fun PlayBothButton(
    deckA: DeckState,
    deckB: DeckState,
    onClick: () -> Unit,
    compact: Boolean,
) {
    val aLoaded = deckA.track != null
    val bLoaded = deckB.track != null
    val bothPlaying = (!aLoaded || deckA.isPlaying) && (!bLoaded || deckB.isPlaying) &&
        (deckA.isPlaying || deckB.isPlaying)
    val enabled = aLoaded || bLoaded
    val borderColor = when {
        bothPlaying -> MixDeckColors.SyncGreen
        enabled -> MixDeckColors.DeckA
        else -> MixDeckColors.Divider
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
        modifier = Modifier
            .clip(RoundedCornerShape(16.dp))
            .background(if (bothPlaying) MixDeckColors.SyncGreen else MixDeckColors.SurfaceElevated)
            .border(1.dp, borderColor, RoundedCornerShape(16.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = if (compact) 10.dp else 18.dp, vertical = if (compact) 3.dp else 5.dp),
    ) {
        Icon(
            imageVector = if (bothPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
            contentDescription = if (bothPlaying) "Pause both decks" else "Play both decks",
            tint = when {
                bothPlaying -> Color.Black
                enabled -> MixDeckColors.TextPrimary
                else -> MixDeckColors.TextMuted
            },
            modifier = Modifier.size(if (compact) 14.dp else 16.dp),
        )
        Spacer(Modifier.width(4.dp))
        Text(
            text = if (bothPlaying) "PAUSE A+B" else "PLAY A+B",
            color = when {
                bothPlaying -> Color.Black
                enabled -> MixDeckColors.TextPrimary
                else -> MixDeckColors.TextMuted
            },
            fontSize = if (compact) 9.sp else 10.sp,
            fontWeight = FontWeight.Black,
            letterSpacing = 0.6.sp,
        )
    }
}

@Composable
private fun CrossfaderBar(
    value: Float,
    curve: CrossfaderCurve,
    onValueChange: (Float) -> Unit,
    onCycleCurve: () -> Unit,
    compact: Boolean = false,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MixDeckColors.Surface)
            .padding(horizontal = if (compact) 6.dp else 14.dp, vertical = if (compact) 2.dp else 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("A", color = MixDeckColors.DeckA, fontWeight = FontWeight.Black, fontSize = 12.sp)
        Slider(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.weight(1f).padding(horizontal = 6.dp).height(if (compact) 24.dp else 32.dp),
            colors = SliderDefaults.colors(
                thumbColor = MixDeckColors.TextPrimary,
                activeTrackColor = MixDeckColors.DeckA,
                inactiveTrackColor = MixDeckColors.DeckB,
            ),
        )
        Text("B", color = MixDeckColors.DeckB, fontWeight = FontWeight.Black, fontSize = 12.sp)
        if (!compact) {
            Spacer(Modifier.width(8.dp))
            Text(
                text = curve.label.uppercase(),
                color = MixDeckColors.TextSecondary,
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .background(MixDeckColors.SurfaceElevated)
                    .clickable(onClick = onCycleCurve)
                    .padding(horizontal = 6.dp, vertical = 4.dp),
            )
        }
    }
}
