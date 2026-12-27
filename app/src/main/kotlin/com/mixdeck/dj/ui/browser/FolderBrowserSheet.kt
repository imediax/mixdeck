package com.mixdeck.dj.ui.browser

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.mixdeck.dj.audio.TempoSyncMath
import com.mixdeck.dj.model.BrowserFolderItem
import com.mixdeck.dj.model.DeckId
import com.mixdeck.dj.model.FolderRoot
import com.mixdeck.dj.model.TrackMetadata
import com.mixdeck.dj.model.TrackSortOrder
import com.mixdeck.dj.ui.FolderBrowserUiState
import com.mixdeck.dj.ui.theme.MixDeckColors
import java.util.Locale

@Composable
fun FolderBrowserSheet(
    state: FolderBrowserUiState,
    roots: List<FolderRoot>,
    onAddFolder: (Uri) -> Unit,
    onRemoveRoot: (String) -> Unit,
    onOpenFolder: (BrowserFolderItem, Boolean) -> Unit,
    onBackToRoots: () -> Unit,
    onSearchChange: (String) -> Unit,
    onSortChange: (TrackSortOrder) -> Unit,
    onLoadTrack: (DeckId, TrackMetadata) -> Unit,
    onDismiss: () -> Unit,
    onAnalyzeFolder: (() -> Unit)? = null,
    isAnalyzingFolder: Boolean = false,
) {
    if (!state.isOpen) return

    val folderPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri != null) onAddFolder(uri)
    }

    val filteredTracks = remember(state.tracks, state.searchQuery, state.sortOrder) {
        val q = state.searchQuery.trim().lowercase(Locale.US)
        val matched = if (q.isEmpty()) state.tracks else {
            state.tracks.filter {
                it.title.lowercase(Locale.US).contains(q) ||
                    it.artist.lowercase(Locale.US).contains(q) ||
                    (it.camelotKey?.lowercase(Locale.US)?.contains(q) == true)
            }
        }
        when (state.sortOrder) {
            TrackSortOrder.TITLE -> matched.sortedBy { it.title.lowercase(Locale.US) }
            TrackSortOrder.BPM -> matched.sortedByDescending { it.bpm ?: -1.0 }
            TrackSortOrder.KEY -> matched.sortedBy { it.camelotKey ?: "ZZ" }
            TrackSortOrder.DATE_ADDED -> matched.sortedByDescending { it.lastModifiedMs }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MixDeckColors.Background,
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // Header
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MixDeckColors.Surface)
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (state.breadcrumbs.isNotEmpty()) {
                        IconButton(onClick = {
                            if (state.breadcrumbs.size > 1) {
                                onOpenFolder(state.breadcrumbs[state.breadcrumbs.size - 2], false)
                            } else {
                                onBackToRoots()
                            }
                        }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = MixDeckColors.TextPrimary)
                        }
                    }
                    Text(
                        text = if (state.breadcrumbs.isEmpty()) "LOCAL FOLDERS" else state.breadcrumbs.last().name,
                        color = MixDeckColors.TextPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
                    )
                    if (state.breadcrumbs.isNotEmpty() && onAnalyzeFolder != null) {
                        Button(
                            onClick = onAnalyzeFolder,
                            enabled = !isAnalyzingFolder,
                            colors = ButtonDefaults.buttonColors(containerColor = MixDeckColors.SurfaceElevated),
                            modifier = Modifier.padding(end = 6.dp).height(32.dp),
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                        ) {
                            Text(if (isAnalyzingFolder) "Analyzing…" else "Analyze", fontSize = 11.sp, color = MixDeckColors.SyncGreen)
                        }
                    }
                    IconButton(onClick = { folderPicker.launch(null) }) {
                        Icon(Icons.Default.CreateNewFolder, contentDescription = "Add Folder", tint = MixDeckColors.DeckA)
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "Close", tint = MixDeckColors.TextSecondary)
                    }
                }

                // Breadcrumbs
                if (state.breadcrumbs.isNotEmpty()) {
                    LazyRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MixDeckColors.Surface)
                            .padding(horizontal = 12.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        item {
                            Text(
                                text = "Roots",
                                color = MixDeckColors.DeckA,
                                fontSize = 11.sp,
                                modifier = Modifier.clickable { onBackToRoots() }.padding(vertical = 2.dp),
                            )
                        }
                        items(state.breadcrumbs) { crumb ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("/", color = MixDeckColors.TextMuted, fontSize = 11.sp, modifier = Modifier.padding(end = 6.dp))
                                Text(
                                    text = crumb.name,
                                    color = if (crumb == state.breadcrumbs.last()) MixDeckColors.TextPrimary else MixDeckColors.DeckA,
                                    fontSize = 11.sp,
                                    fontWeight = if (crumb == state.breadcrumbs.last()) FontWeight.Bold else FontWeight.Normal,
                                    modifier = Modifier.clickable { onOpenFolder(crumb, false) }.padding(vertical = 2.dp),
                                )
                            }
                        }
                    }
                }

                HorizontalDivider(color = MixDeckColors.Divider)

                // Search & Sort when inside a folder
                if (state.breadcrumbs.isNotEmpty()) {
                    OutlinedTextField(
                        value = state.searchQuery,
                        onValueChange = onSearchChange,
                        placeholder = { Text("Search title, artist, or key…", fontSize = 12.sp) },
                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = MixDeckColors.DeckA,
                            unfocusedBorderColor = MixDeckColors.Divider,
                            focusedTextColor = MixDeckColors.TextPrimary,
                            unfocusedTextColor = MixDeckColors.TextPrimary,
                        ),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                    )

                    LazyRow(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        items(TrackSortOrder.entries) { order ->
                            FilterChip(
                                selected = state.sortOrder == order,
                                onClick = { onSortChange(order) },
                                label = { Text(order.label, fontSize = 11.sp) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = MixDeckColors.DeckADim,
                                    selectedLabelColor = MixDeckColors.DeckA,
                                ),
                            )
                        }
                    }
                }

                state.error?.let { err ->
                    Text(
                        text = err,
                        color = MixDeckColors.KillRed,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                    )
                }

                if (state.isLoading) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = MixDeckColors.DeckA)
                    }
                } else if (state.breadcrumbs.isEmpty()) {
                    // Folder Roots List
                    if (roots.isEmpty()) {
                        Column(
                            modifier = Modifier.fillMaxSize().padding(28.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Icon(Icons.Default.Folder, contentDescription = null, tint = MixDeckColors.DeckA, modifier = Modifier.size(48.dp))
                            Spacer(Modifier.height(12.dp))
                            Text("No music folders added yet", color = MixDeckColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "Pick any folder containing MP3, WAV, M4A, FLAC, or OGG files. Access is remembered offline.",
                                color = MixDeckColors.TextSecondary,
                                fontSize = 12.sp,
                            )
                            Spacer(Modifier.height(16.dp))
                            Button(
                                onClick = { folderPicker.launch(null) },
                                colors = ButtonDefaults.buttonColors(containerColor = MixDeckColors.DeckA, contentColor = Color.Black),
                            ) {
                                Text("Add Music Folder", fontWeight = FontWeight.Bold)
                            }
                        }
                    } else {
                        LazyColumn(modifier = Modifier.fillMaxSize()) {
                            items(roots, key = { it.uriString }) { root ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { onOpenFolder(BrowserFolderItem(root.uriString, root.displayName), true) }
                                        .padding(horizontal = 16.dp, vertical = 14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(Icons.Default.Folder, contentDescription = null, tint = MixDeckColors.DeckB, modifier = Modifier.size(26.dp))
                                    Spacer(Modifier.width(12.dp))
                                    Text(root.displayName, color = MixDeckColors.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                                    IconButton(onClick = { onRemoveRoot(root.uriString) }) {
                                        Icon(Icons.Default.Delete, contentDescription = "Remove", tint = MixDeckColors.TextMuted, modifier = Modifier.size(18.dp))
                                    }
                                }
                                HorizontalDivider(color = MixDeckColors.Divider)
                            }
                        }
                    }
                } else {
                    // Subfolders + Tracks
                    LazyColumn(modifier = Modifier.fillMaxSize()) {
                        items(state.subfolders, key = { it.uriString }) { folder ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onOpenFolder(folder, false) }
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(Icons.Default.Folder, contentDescription = null, tint = MixDeckColors.DeckB, modifier = Modifier.size(22.dp))
                                Spacer(Modifier.width(12.dp))
                                Text(folder.name, color = MixDeckColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            }
                            HorizontalDivider(color = MixDeckColors.Divider)
                        }

                        if (filteredTracks.isEmpty() && state.subfolders.isEmpty()) {
                            item {
                                Box(modifier = Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                                    Text("No supported audio files found here", color = MixDeckColors.TextSecondary, fontSize = 13.sp)
                                }
                            }
                        }

                        items(filteredTracks, key = { it.trackHash }) { track ->
                            TrackBrowserRow(track = track, onLoadA = { onLoadTrack(DeckId.A, track) }, onLoadB = { onLoadTrack(DeckId.B, track) })
                            HorizontalDivider(color = MixDeckColors.Divider)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TrackBrowserRow(
    track: TrackMetadata,
    onLoadA: () -> Unit,
    onLoadB: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Default.MusicNote, contentDescription = null, tint = MixDeckColors.TextSecondary, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = track.title,
                color = MixDeckColors.TextPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (track.artist.isNotBlank()) {
                    Text(track.artist, color = MixDeckColors.TextSecondary, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (track.durationMs > 0L) {
                    Text(TempoSyncMath.formatDuration(track.durationMs), color = MixDeckColors.TextMuted, fontSize = 10.sp)
                }
                track.bpm?.let {
                    Text("${TempoSyncMath.formatBpm(it)} BPM", color = MixDeckColors.DeckA, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                }
                track.camelotKey?.let {
                    Text(it, color = MixDeckColors.SyncGreen, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                }
                if (track.hasStemsCached) {
                    Text(
                        "STEMS",
                        color = Color.Black,
                        fontSize = 8.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(3.dp))
                            .background(MixDeckColors.StemVocals)
                            .padding(horizontal = 4.dp, vertical = 1.dp),
                    )
                }
            }
        }
        Spacer(Modifier.width(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(MixDeckColors.DeckADim)
                    .clickable(onClick = onLoadA)
                    .padding(horizontal = 10.dp, vertical = 7.dp),
            ) {
                Text("A", color = MixDeckColors.DeckA, fontSize = 12.sp, fontWeight = FontWeight.ExtraBold)
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(MixDeckColors.DeckBDim)
                    .clickable(onClick = onLoadB)
                    .padding(horizontal = 10.dp, vertical = 7.dp),
            ) {
                Text("B", color = MixDeckColors.DeckB, fontSize = 12.sp, fontWeight = FontWeight.ExtraBold)
            }
        }
    }
}
