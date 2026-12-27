package com.mixdeck.dj.ui.automix

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mixdeck.dj.model.AutoMixPhase
import com.mixdeck.dj.model.AutoMixUiState
import com.mixdeck.dj.ui.theme.MixDeckColors

@Composable
fun AutoMixTriggerPill(
    autoMix: AutoMixUiState,
    enabled: Boolean,
    onClick: () -> Unit,
    compact: Boolean = false,
) {
    val active = autoMix.visible || autoMix.phase == AutoMixPhase.ARMED || autoMix.phase == AutoMixPhase.RUNNING
    val bgColor = when (autoMix.phase) {
        AutoMixPhase.RUNNING -> MixDeckColors.SyncGreen
        AutoMixPhase.ARMED, AutoMixPhase.PREPARING_STEMS -> MixDeckColors.AmberWarn
        else -> if (active) MixDeckColors.DeckB else MixDeckColors.SurfaceElevated
    }
    val borderColor = when {
        autoMix.phase == AutoMixPhase.RUNNING -> MixDeckColors.SyncGreen
        autoMix.phase == AutoMixPhase.ARMED || autoMix.phase == AutoMixPhase.PREPARING_STEMS -> MixDeckColors.AmberWarn
        active -> MixDeckColors.DeckB
        enabled -> MixDeckColors.DeckB.copy(alpha = 0.75f)
        else -> MixDeckColors.Divider
    }
    val fgColor = when {
        active -> Color.Black
        enabled -> MixDeckColors.TextPrimary
        else -> MixDeckColors.TextMuted
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
        modifier = Modifier
            .clip(RoundedCornerShape(16.dp))
            .background(bgColor)
            .border(1.dp, borderColor, RoundedCornerShape(16.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = if (compact) 7.dp else 13.dp, vertical = if (compact) 3.dp else 5.dp),
    ) {
        Icon(
            imageVector = Icons.Default.AutoAwesome,
            contentDescription = "AutoMix AI",
            tint = fgColor,
            modifier = Modifier.size(if (compact) 12.dp else 14.dp),
        )
        Text(
            text = if (compact) " AUTO" else " AUTO MIX",
            color = fgColor,
            fontSize = if (compact) 8.sp else 10.sp,
            fontWeight = FontWeight.Black,
            letterSpacing = 0.5.sp,
            maxLines = 1,
        )
    }
}

@Composable
fun AutoMixBar(
    state: AutoMixUiState,
    onMixNow: () -> Unit,
    onArm: () -> Unit,
    onCycleStyle: () -> Unit,
    onToggleStems: () -> Unit,
    onNudgeOutBars: (Int) -> Unit,
    onCancel: () -> Unit,
    compact: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val headerText = when (state.phase) {
        AutoMixPhase.PLANNING -> "Analyzing track phrasing & loudness…"
        AutoMixPhase.PREPARING_STEMS -> state.prepStatus.ifBlank { "Splitting transition stems… ${(state.prepProgress * 100).toInt()}%" }
        AutoMixPhase.ARMED -> if (state.prepStatus.isNotBlank()) state.prepStatus else (state.plan?.summaryText ?: "Armed")
        AutoMixPhase.RUNNING -> "Mixing ${(state.mixProgress * 100).toInt()}% · ${state.plan?.summaryText ?: ""}"
        AutoMixPhase.COMPLETED -> "Mix complete ✓ · ${state.plan?.inDeckId?.name ?: ""} is live"
        AutoMixPhase.PREVIEW, AutoMixPhase.IDLE -> state.plan?.summaryText ?: "Ready"
    }

    val headerAccent = when (state.phase) {
        AutoMixPhase.RUNNING, AutoMixPhase.COMPLETED -> MixDeckColors.SyncGreen
        AutoMixPhase.ARMED, AutoMixPhase.PREPARING_STEMS -> MixDeckColors.AmberWarn
        else -> MixDeckColors.DeckB
    }

    val controlsInteractive = state.phase == AutoMixPhase.PREVIEW || state.phase == AutoMixPhase.COMPLETED
    val canNudge = state.phase == AutoMixPhase.PREVIEW

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(Color(0xFF101520))
            .border(0.5.dp, headerAccent.copy(alpha = 0.5f))
            .padding(horizontal = 8.dp, vertical = if (compact) 3.dp else 5.dp),
        verticalArrangement = Arrangement.spacedBy(if (compact) 2.dp else 4.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = Icons.Default.AutoAwesome,
                contentDescription = null,
                tint = headerAccent,
                modifier = Modifier.size(12.dp),
            )
            Text(
                text = headerText,
                color = MixDeckColors.TextPrimary,
                fontSize = if (compact) 9.sp else 10.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }

        if (state.phase == AutoMixPhase.PREPARING_STEMS || state.phase == AutoMixPhase.RUNNING) {
            val prog = if (state.phase == AutoMixPhase.PREPARING_STEMS) state.prepProgress else state.mixProgress
            LinearProgressIndicator(
                progress = { prog.coerceIn(0f, 1f) },
                color = headerAccent,
                trackColor = MixDeckColors.SurfaceElevated,
                modifier = Modifier.fillMaxWidth().height(2.5.dp),
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            ActionPill(
                label = "MIX NOW",
                icon = Icons.Default.PlayArrow,
                bg = if (state.phase == AutoMixPhase.PREPARING_STEMS || state.phase == AutoMixPhase.RUNNING) MixDeckColors.SyncGreen else MixDeckColors.DeckA,
                fg = Color.Black,
                enabled = controlsInteractive,
                compact = compact,
                onClick = onMixNow,
            )
            ActionPill(
                label = if (state.phase == AutoMixPhase.ARMED) "ARMED" else "ARM",
                icon = Icons.Default.Schedule,
                bg = if (state.phase == AutoMixPhase.ARMED) MixDeckColors.AmberWarn else MixDeckColors.SurfaceElevated,
                fg = if (state.phase == AutoMixPhase.ARMED) Color.Black else MixDeckColors.AmberWarn,
                enabled = controlsInteractive,
                compact = compact,
                onClick = onArm,
            )
            MiniTogglePill(
                label = "Style: ${state.stylePreference.label}",
                accent = MixDeckColors.TextPrimary,
                enabled = controlsInteractive,
                compact = compact,
                onClick = onCycleStyle,
            )
            MiniTogglePill(
                label = if (state.stemsEnabled) "Stems: ON" else "Stems: OFF",
                accent = if (state.stemsEnabled) MixDeckColors.SyncGreen else MixDeckColors.TextSecondary,
                enabled = controlsInteractive,
                compact = compact,
                onClick = onToggleStems,
            )
            if (canNudge) {
                MiniTogglePill("-8b", MixDeckColors.TextSecondary, true, compact) { onNudgeOutBars(-8) }
                MiniTogglePill("+8b", MixDeckColors.TextSecondary, true, compact) { onNudgeOutBars(+8) }
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(5.dp))
                    .background(MixDeckColors.SurfaceElevated)
                    .clickable(onClick = onCancel)
                    .padding(horizontal = 6.dp, vertical = if (compact) 2.dp else 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Cancel or close AutoMix",
                    tint = MixDeckColors.TextSecondary,
                    modifier = Modifier.size(if (compact) 12.dp else 14.dp),
                )
            }
        }
    }
}

@Composable
private fun ActionPill(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    bg: Color,
    fg: Color,
    enabled: Boolean,
    compact: Boolean,
    onClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        modifier = Modifier
            .clip(RoundedCornerShape(5.dp))
            .background(if (enabled) bg else bg.copy(alpha = 0.55f))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = if (compact) 6.dp else 8.dp, vertical = if (compact) 2.dp else 4.dp),
    ) {
        Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(if (compact) 11.dp else 13.dp))
        Text(label, color = fg, fontSize = if (compact) 8.sp else 9.sp, fontWeight = FontWeight.Black)
    }
}

@Composable
private fun MiniTogglePill(
    label: String,
    accent: Color,
    enabled: Boolean,
    compact: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(5.dp))
            .background(MixDeckColors.SurfaceElevated)
            .border(0.5.dp, MixDeckColors.Divider, RoundedCornerShape(5.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = if (compact) 5.dp else 7.dp, vertical = if (compact) 2.dp else 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = if (enabled) accent else MixDeckColors.TextMuted,
            fontSize = if (compact) 8.sp else 9.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}
