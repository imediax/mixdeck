package com.mixdeck.dj.ui.fx

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mixdeck.dj.model.DeckState
import com.mixdeck.dj.model.FxSlotState
import com.mixdeck.dj.model.FxType
import com.mixdeck.dj.ui.theme.MixDeckColors

private val FX_CHOICES = listOf(FxType.ECHO, FxType.FLANGER, FxType.REVERB, FxType.BEAT_ROLL)
private val BEAT_DIVS = listOf(0.125f to "1/8", 0.25f to "1/4", 0.5f to "1/2", 1.0f to "1")

/**
 * edjing-style live FX control surface with Effect selector, Deck/Master routing,
 * beat division chips, Latch toggle, and glowing XY touch pad.
 */
@Composable
fun LiveFxPanel(
    deck: DeckState,
    accent: Color,
    onUpdateFx: (FxSlotState) -> Unit,
    modifier: Modifier = Modifier,
) {
    val fx = deck.fx
    val activeType = if (fx.type == FxType.NONE) FxType.ECHO else fx.type

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        // Effect Chips + Route + Latch
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            FX_CHOICES.forEach { t ->
                val sel = activeType == t
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(24.dp)
                        .clip(RoundedCornerShape(5.dp))
                        .background(if (sel) accent.copy(alpha = 0.25f) else MixDeckColors.SurfaceElevated)
                        .border(0.5.dp, if (sel) accent else MixDeckColors.Divider, RoundedCornerShape(5.dp))
                        .clickable { onUpdateFx(fx.copy(type = t)) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(t.label.uppercase(), color = if (sel) accent else MixDeckColors.TextSecondary, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                }
            }
            Box(
                modifier = Modifier
                    .height(24.dp)
                    .clip(RoundedCornerShape(5.dp))
                    .background(if (fx.targetMaster) MixDeckColors.AmberWarn else MixDeckColors.SurfaceElevated)
                    .clickable { onUpdateFx(fx.copy(targetMaster = !fx.targetMaster)) }
                    .padding(horizontal = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(if (fx.targetMaster) "MST" else "DCK", color = if (fx.targetMaster) Color.Black else MixDeckColors.TextSecondary, fontSize = 8.sp, fontWeight = FontWeight.Black)
            }
            Box(
                modifier = Modifier
                    .height(24.dp)
                    .clip(RoundedCornerShape(5.dp))
                    .background(if (fx.latch) MixDeckColors.SyncGreen else MixDeckColors.SurfaceElevated)
                    .clickable { onUpdateFx(fx.copy(latch = !fx.latch, enabled = if (fx.latch) false else fx.enabled)) }
                    .padding(horizontal = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text("LCH", color = if (fx.latch) Color.Black else MixDeckColors.TextSecondary, fontSize = 8.sp, fontWeight = FontWeight.Black)
            }
        }

        // Beat division chips (for Echo / Beat Roll)
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("DIV:", color = MixDeckColors.TextMuted, fontSize = 8.sp, fontWeight = FontWeight.Bold)
            BEAT_DIVS.forEach { (div, label) ->
                val sel = kotlin.math.abs(fx.beatDivision - div) < 0.01f
                Text(
                    label,
                    color = if (sel) Color.Black else MixDeckColors.TextSecondary,
                    fontSize = 8.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(if (sel) accent else MixDeckColors.SurfaceElevated)
                        .clickable { onUpdateFx(fx.copy(beatDivision = div)) }
                        .padding(horizontal = 7.dp, vertical = 2.dp),
                )
            }
        }

        // Glowing XY Touch Pad
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(80.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(
                    Brush.linearGradient(
                        colors = listOf(Color(0xFF0B0E14), if (fx.enabled) accent.copy(alpha = 0.22f) else Color(0xFF141925)),
                    ),
                )
                .border(1.dp, if (fx.enabled) accent else MixDeckColors.Divider, RoundedCornerShape(8.dp))
                .pointerInput(activeType, fx.latch, fx.beatDivision, fx.targetMaster) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = true)
                        val x0 = (down.position.x / size.width).coerceIn(0f, 1f)
                        val y0 = (1f - down.position.y / size.height).coerceIn(0f, 1f)
                        onUpdateFx(fx.copy(type = activeType, enabled = true, xParam = x0, yWetDry = y0))
                        try {
                            while (true) {
                                val ev = awaitPointerEvent()
                                val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                                if (!ch.pressed) {
                                    ch.consume()
                                    break
                                }
                                val nx = (ch.position.x / size.width).coerceIn(0f, 1f)
                                val ny = (1f - ch.position.y / size.height).coerceIn(0f, 1f)
                                onUpdateFx(fx.copy(type = activeType, enabled = true, xParam = nx, yWetDry = ny))
                                ch.consume()
                            }
                        } finally {
                            if (!fx.latch) {
                                onUpdateFx(fx.copy(type = activeType, enabled = false, yWetDry = 0f))
                            }
                        }
                    }
                },
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val px = fx.xParam * size.width
                val py = (1f - fx.yWetDry) * size.height
                // Subtle crosshair grid
                drawLine(MixDeckColors.Divider, Offset(size.width * 0.5f, 0f), Offset(size.width * 0.5f, size.height), strokeWidth = 1f)
                drawLine(MixDeckColors.Divider, Offset(0f, size.height * 0.5f), Offset(size.width, size.height * 0.5f), strokeWidth = 1f)
                if (fx.enabled) {
                    drawCircle(accent.copy(alpha = 0.28f), radius = 26f, center = Offset(px, py))
                    drawCircle(accent, radius = 9f, center = Offset(px, py))
                } else {
                    drawCircle(MixDeckColors.TextMuted.copy(alpha = 0.4f), radius = 7f, center = Offset(px, py))
                }
            }
            Text(
                text = if (fx.enabled) "${activeType.label.uppercase()}  X:${(fx.xParam * 100).toInt()}%  WET:${(fx.yWetDry * 100).toInt()}%" else "TOUCH PAD · ${activeType.label.uppercase()}",
                color = if (fx.enabled) accent else MixDeckColors.TextMuted,
                fontSize = 9.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.align(Alignment.BottomEnd).padding(6.dp),
            )
        }
    }
}
