package com.mixdeck.dj.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mixdeck.dj.audio.TempoSyncMath
import com.mixdeck.dj.model.DeckId
import com.mixdeck.dj.model.DeckState
import com.mixdeck.dj.ui.browser.FolderBrowserSheet
import com.mixdeck.dj.ui.theme.MixDeckColors

@Composable
fun DjMainScreen(
    viewModel: DjViewModel = hiltViewModel(),
) {
    val session by viewModel.session.collectAsStateWithLifecycle()
    val browserState by viewModel.browser.collectAsStateWithLifecycle()
    val folderRoots by viewModel.folderRoots.collectAsStateWithLifecycle()
    val snackbarHost = remember { SnackbarHostState() }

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
        Column(modifier = Modifier.fillMaxSize()) {
            // Top Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .background(MixDeckColors.Surface)
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = viewModel::openBrowser) {
                    Icon(Icons.Default.FolderOpen, contentDescription = "Folders", tint = MixDeckColors.DeckA)
                }
                Text(
                    text = "MIXDECK",
                    color = MixDeckColors.TextPrimary,
                    fontWeight = FontWeight.Black,
                    letterSpacing = 2.sp,
                    fontSize = 15.sp,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "KEY LOCK ON",
                    color = MixDeckColors.SyncGreen,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(MixDeckColors.SurfaceElevated)
                        .padding(horizontal = 6.dp, vertical = 3.dp),
                )
            }

            HorizontalDivider(color = MixDeckColors.Divider)

            // Deck A
            M1DeckCard(
                deck = session.deckA,
                accent = MixDeckColors.DeckA,
                dimAccent = MixDeckColors.DeckADim,
                onLoadClick = viewModel::openBrowser,
                onPlayPause = { viewModel.togglePlayPause(DeckId.A) },
                onTempoChange = { viewModel.setTempoSlider(DeckId.A, it) },
                onCycleRange = { viewModel.cyclePitchRange(DeckId.A) },
                onToggleKeyLock = { viewModel.toggleKeyLock(DeckId.A) },
                onVolumeChange = { viewModel.setChannelVolume(DeckId.A, it) },
                modifier = Modifier.weight(1f).padding(10.dp),
            )

            // Deck B
            M1DeckCard(
                deck = session.deckB,
                accent = MixDeckColors.DeckB,
                dimAccent = MixDeckColors.DeckBDim,
                onLoadClick = viewModel::openBrowser,
                onPlayPause = { viewModel.togglePlayPause(DeckId.B) },
                onTempoChange = { viewModel.setTempoSlider(DeckId.B, it) },
                onCycleRange = { viewModel.cyclePitchRange(DeckId.B) },
                onToggleKeyLock = { viewModel.toggleKeyLock(DeckId.B) },
                onVolumeChange = { viewModel.setChannelVolume(DeckId.B, it) },
                modifier = Modifier.weight(1f).padding(horizontal = 10.dp, vertical = 4.dp),
            )

            // Pinned Crossfader
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MixDeckColors.Surface)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("A", color = MixDeckColors.DeckA, fontWeight = FontWeight.Black, fontSize = 14.sp)
                Slider(
                    value = session.mixer.crossfader,
                    onValueChange = viewModel::setCrossfader,
                    modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
                    colors = SliderDefaults.colors(
                        thumbColor = MixDeckColors.TextPrimary,
                        activeTrackColor = MixDeckColors.DeckA,
                        inactiveTrackColor = MixDeckColors.DeckB,
                    ),
                )
                Text("B", color = MixDeckColors.DeckB, fontWeight = FontWeight.Black, fontSize = 14.sp)
            }
        }

        SnackbarHost(
            hostState = snackbarHost,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 64.dp),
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
    )
}

@Composable
private fun M1DeckCard(
    deck: DeckState,
    accent: Color,
    dimAccent: Color,
    onLoadClick: () -> Unit,
    onPlayPause: () -> Unit,
    onTempoChange: (Float) -> Unit,
    onCycleRange: () -> Unit,
    onToggleKeyLock: () -> Unit,
    onVolumeChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MixDeckColors.Surface)
            .border(1.dp, MixDeckColors.Divider, RoundedCornerShape(12.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(dimAccent),
                contentAlignment = Alignment.Center,
            ) {
                Text(deck.id.name, color = accent, fontWeight = FontWeight.Black, fontSize = 14.sp)
            }
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = deck.track?.title ?: "Tap LOAD to pick MP3 / WAV",
                    color = if (deck.track != null) MixDeckColors.TextPrimary else MixDeckColors.TextMuted,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${TempoSyncMath.formatFrameTime(deck.playheadFrame)} / ${TempoSyncMath.formatFrameTime(deck.totalFrames)}",
                    color = MixDeckColors.TextSecondary,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                )
            }
            if (deck.isLoading) {
                CircularProgressIndicator(modifier = Modifier.size(22.dp), color = accent, strokeWidth = 2.dp)
            } else {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(MixDeckColors.SurfaceElevated)
                        .clickable(onClick = onLoadClick)
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    Text("LOAD", color = accent, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        deck.loadError?.let {
            Text(it, color = MixDeckColors.KillRed, fontSize = 11.sp)
        }

        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .size(54.dp)
                    .clip(RoundedCornerShape(27.dp))
                    .background(if (deck.isPlaying) accent else MixDeckColors.SurfaceElevated)
                    .clickable(onClick = onPlayPause),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (deck.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                    contentDescription = if (deck.isPlaying) "Pause" else "Play",
                    tint = if (deck.isPlaying) Color.Black else accent,
                    modifier = Modifier.size(32.dp),
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "TEMPO ${TempoSyncMath.sanitizeRatioDisplay(deck.tempoSlider, deck.pitchRange)}",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        color = MixDeckColors.TextPrimary,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = deck.pitchRange.label,
                            color = accent,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .background(MixDeckColors.SurfaceElevated)
                                .clickable(onClick = onCycleRange)
                                .padding(horizontal = 6.dp, vertical = 3.dp),
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .background(if (deck.keyLock) MixDeckColors.SyncGreen.copy(alpha = 0.2f) else MixDeckColors.SurfaceElevated)
                                .clickable(onClick = onToggleKeyLock)
                                .padding(horizontal = 6.dp, vertical = 3.dp),
                        ) {
                            Icon(
                                if (deck.keyLock) Icons.Default.Lock else Icons.Default.LockOpen,
                                contentDescription = "Key Lock",
                                tint = if (deck.keyLock) MixDeckColors.SyncGreen else MixDeckColors.TextMuted,
                                modifier = Modifier.size(12.dp),
                            )
                            Spacer(Modifier.width(3.dp))
                            Text("KL", color = if (deck.keyLock) MixDeckColors.SyncGreen else MixDeckColors.TextMuted, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
                Slider(
                    value = deck.tempoSlider,
                    onValueChange = onTempoChange,
                    valueRange = -1f..1f,
                    colors = SliderDefaults.colors(thumbColor = accent, activeTrackColor = accent),
                )
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("VOL", color = MixDeckColors.TextSecondary, fontSize = 10.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(30.dp))
            Slider(
                value = deck.channelVolume,
                onValueChange = onVolumeChange,
                valueRange = 0f..1.25f,
                modifier = Modifier.weight(1f),
                colors = SliderDefaults.colors(thumbColor = accent, activeTrackColor = accent),
            )
            Text(
                text = "${(deck.channelVolume * 100).toInt()}%",
                color = MixDeckColors.TextSecondary,
                fontFamily = FontFamily.Monospace,
                fontSize = 10.sp,
                modifier = Modifier.width(38.dp),
            )
        }
    }
}
