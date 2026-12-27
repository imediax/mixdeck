package com.mixdeck.dj.ui.pads

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mixdeck.dj.audio.TempoSyncMath
import com.mixdeck.dj.model.DeckState
import com.mixdeck.dj.model.HotCue
import com.mixdeck.dj.ui.theme.MixDeckColors

private val LOOP_BARS = listOf(
    0.25f to "1/4",
    0.5f to "1/2",
    1f to "1",
    2f to "2",
    4f to "4",
    8f to "8",
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PerformancePadsPanel(
    deck: DeckState,
    accent: Color,
    onHotCueTap: (slot: Int) -> Unit,
    onHotCueClear: (slot: Int) -> Unit,
    onToggleLoop: (bars: Float) -> Unit,
    onClearLoop: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("HOT CUES (LONG-PRESS CLEAR)", color = MixDeckColors.TextSecondary, fontSize = 9.sp, fontWeight = FontWeight.Bold)
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (slot in 0..3) {
                val cue = deck.hotCues.getOrNull(slot)
                val cueColor = Color(cue?.colorArgb ?: HotCue.SLOT_COLORS[slot])
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(42.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (cue != null) cueColor.copy(alpha = 0.25f) else MixDeckColors.SurfaceElevated)
                        .border(1.dp, if (cue != null) cueColor else MixDeckColors.Divider, RoundedCornerShape(8.dp))
                        .combinedClickable(
                            onClick = { onHotCueTap(slot) },
                            onLongClick = { onHotCueClear(slot) },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("CUE ${slot + 1}", color = if (cue != null) cueColor else MixDeckColors.TextMuted, fontSize = 10.sp, fontWeight = FontWeight.Black)
                        if (cue != null) {
                            Text(TempoSyncMath.formatFrameTime(cue.framePosition), color = MixDeckColors.TextPrimary, fontSize = 8.sp, fontFamily = FontFamily.Monospace)
                        }
                    }
                }
            }
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("AUTO-LOOP (BARS)", color = MixDeckColors.TextSecondary, fontSize = 9.sp, fontWeight = FontWeight.Bold)
            if (deck.loop.active) {
                Text(
                    "EXIT LOOP",
                    color = Color.Black,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Black,
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(MixDeckColors.SyncGreen)
                        .clickable(onClick = onClearLoop)
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                )
            }
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            LOOP_BARS.forEach { (bars, label) ->
                val isActive = deck.loop.active && kotlin.math.abs(deck.loop.bars - bars) < 0.01f
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(34.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (isActive) MixDeckColors.SyncGreen else MixDeckColors.SurfaceElevated)
                        .border(0.5.dp, if (isActive) MixDeckColors.SyncGreen else MixDeckColors.Divider, RoundedCornerShape(6.dp))
                        .clickable { onToggleLoop(bars) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        label,
                        color = if (isActive) Color.Black else accent,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }
        }
    }
}
