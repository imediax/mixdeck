package com.mixdeck.dj.ui.deck

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mixdeck.dj.audio.TempoSyncMath
import com.mixdeck.dj.model.AudioConstants
import com.mixdeck.dj.model.DeckState
import com.mixdeck.dj.ui.theme.MixDeckColors

/**
 * Beat-Grid Edit Drawer: Tap Tempo (rolling 8-tap average), Nudge +-5ms / +-25ms,
 * Set Downbeat Here, /2 and x2 BPM, Reset Auto, and Save to Room.
 */
@Composable
fun BeatGridEditDrawer(
    deck: DeckState,
    accent: Color,
    onUpdateGrid: (bpm: Double, downbeatFrame: Long, saveToDb: Boolean) -> Unit,
    onResetAuto: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tapTimes = remember(deck.id) { mutableStateListOf<Long>() }
    val currentBpm = deck.beatGrid?.bpm ?: 120.0
    val currentDownbeat = deck.beatGrid?.downbeatFrame ?: 0L

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Status & BPM Readout
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "DECK ${deck.id.name} GRID: ${TempoSyncMath.formatBpm(deck.beatGrid?.bpm)} BPM",
                color = accent,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 12.sp,
            )
            Text(
                text = if (deck.beatGrid?.isUserEdited == true) "EDITED" else "AUTO",
                color = if (deck.beatGrid?.isUserEdited == true) MixDeckColors.AmberWarn else MixDeckColors.TextMuted,
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
            )
        }

        // Row 1: Grid Nudge Left / Right
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            GridActionButton("◀ 25ms", Modifier.weight(1f)) {
                val delta = (-0.025 * AudioConstants.SAMPLE_RATE).toLong()
                onUpdateGrid(currentBpm, (currentDownbeat + delta).coerceAtLeast(0L), false)
            }
            GridActionButton("◀ 5ms", Modifier.weight(1f)) {
                val delta = (-0.005 * AudioConstants.SAMPLE_RATE).toLong()
                onUpdateGrid(currentBpm, (currentDownbeat + delta).coerceAtLeast(0L), false)
            }
            GridActionButton("+5ms ▶", Modifier.weight(1f)) {
                val delta = (0.005 * AudioConstants.SAMPLE_RATE).toLong()
                onUpdateGrid(currentBpm, currentDownbeat + delta, false)
            }
            GridActionButton("+25ms ▶", Modifier.weight(1f)) {
                val delta = (0.025 * AudioConstants.SAMPLE_RATE).toLong()
                onUpdateGrid(currentBpm, currentDownbeat + delta, false)
            }
        }

        // Row 2: Tap Tempo, Set Downbeat Here, ÷2, ×2
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            GridActionButton("TAP", Modifier.weight(1.2f), bg = MixDeckColors.SurfacePressed, fg = accent) {
                val now = System.currentTimeMillis()
                if (tapTimes.isNotEmpty() && now - tapTimes.last() > 2500L) {
                    tapTimes.clear()
                }
                tapTimes.add(now)
                if (tapTimes.size > 8) tapTimes.removeAt(0)
                if (tapTimes.size >= 2) {
                    val avgMs = (tapTimes.last() - tapTimes.first()).toDouble() / (tapTimes.size - 1)
                    if (avgMs > 150.0) {
                        val newBpm = ((60000.0 / avgMs) * 100.0).toInt() / 100.0
                        onUpdateGrid(newBpm.coerceIn(50.0, 220.0), currentDownbeat, false)
                    }
                }
            }
            GridActionButton("SET 1", Modifier.weight(1.2f), fg = MixDeckColors.AmberWarn) {
                onUpdateGrid(currentBpm, deck.playheadFrame, false)
            }
            GridActionButton("÷2", Modifier.weight(0.8f)) {
                onUpdateGrid((currentBpm * 0.5).coerceAtLeast(45.0), currentDownbeat, false)
            }
            GridActionButton("×2", Modifier.weight(0.8f)) {
                onUpdateGrid((currentBpm * 2.0).coerceAtMost(240.0), currentDownbeat, false)
            }
        }

        // Row 3: Reset & Save
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            GridActionButton("RESET AUTO", Modifier.weight(1f), fg = MixDeckColors.TextSecondary) {
                tapTimes.clear()
                onResetAuto()
            }
            GridActionButton("SAVE GRID", Modifier.weight(1.2f), bg = accent.copy(alpha = 0.2f), fg = accent) {
                onUpdateGrid(currentBpm, currentDownbeat, true)
            }
        }
    }
}

@Composable
private fun GridActionButton(
    label: String,
    modifier: Modifier = Modifier,
    bg: Color = MixDeckColors.SurfaceElevated,
    fg: Color = MixDeckColors.TextPrimary,
    onClick: () -> Unit,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(bg)
            .border(0.5.dp, MixDeckColors.Divider, RoundedCornerShape(6.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = fg, fontSize = 10.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
    }
}
