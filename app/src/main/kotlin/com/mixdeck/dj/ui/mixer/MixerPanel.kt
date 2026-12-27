package com.mixdeck.dj.ui.mixer

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mixdeck.dj.model.DeckId
import com.mixdeck.dj.model.DeckState
import com.mixdeck.dj.model.MixerState
import com.mixdeck.dj.ui.theme.MixDeckColors
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Tactile vertical-drag rotary knob with double-tap reset to center (0.5f).
 */
@Composable
fun RotaryKnob(
    value: Float,
    label: String,
    accent: Color,
    onValueChange: (Float) -> Unit,
    onDoubleTapReset: () -> Unit,
    size: Dp = 36.dp,
    killed: Boolean = false,
    modifier: Modifier = Modifier,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = modifier) {
        Canvas(
            modifier = Modifier
                .size(size)
                .pointerInput(Unit) {
                    detectTapGestures(onDoubleTap = { onDoubleTapReset() })
                }
                .pointerInput(value) {
                    detectVerticalDragGestures { change, dragAmount ->
                        val next = (value - dragAmount / 130f).coerceIn(0f, 1f)
                        onValueChange(next)
                        change.consume()
                    }
                },
        ) {
            val cx = this.size.width * 0.5f
            val cy = this.size.height * 0.5f
            val r = minOf(cx, cy) - 3f
            val startAngle = 135f
            val sweepTotal = 270f
            val ringColor = if (killed) MixDeckColors.KillRed else accent

            // Background track arc
            drawArc(
                color = MixDeckColors.Divider,
                startAngle = startAngle,
                sweepAngle = sweepTotal,
                useCenter = false,
                topLeft = Offset(cx - r, cy - r),
                size = Size(r * 2f, r * 2f),
                style = Stroke(width = 4f, cap = StrokeCap.Round),
            )

            // Active arc from center (0.5) outward for bipolar feel
            val norm = value.coerceIn(0f, 1f)
            val centerAngle = startAngle + sweepTotal * 0.5f
            val valAngle = startAngle + sweepTotal * norm
            drawArc(
                color = ringColor,
                startAngle = minOf(centerAngle, valAngle),
                sweepAngle = kotlin.math.abs(valAngle - centerAngle).coerceAtLeast(2f),
                useCenter = false,
                topLeft = Offset(cx - r, cy - r),
                size = Size(r * 2f, r * 2f),
                style = Stroke(width = 4.5f, cap = StrokeCap.Round),
            )

            // Knob body
            drawCircle(color = MixDeckColors.SurfaceElevated, radius = r * 0.72f, center = Offset(cx, cy))
            val rad = Math.toRadians(valAngle.toDouble())
            val p1 = Offset(cx + (cos(rad) * r * 0.22f).toFloat(), cy + (sin(rad) * r * 0.22f).toFloat())
            val p2 = Offset(cx + (cos(rad) * r * 0.66f).toFloat(), cy + (sin(rad) * r * 0.66f).toFloat())
            drawLine(if (killed) MixDeckColors.KillRed else Color.White, p1, p2, strokeWidth = 3f, cap = StrokeCap.Round)
        }
        Text(
            text = label,
            color = if (killed) MixDeckColors.KillRed else MixDeckColors.TextSecondary,
            fontSize = 8.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
fun VerticalLedVuMeter(
    level: Float,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier.width(7.dp)) {
        val segments = 12
        val gap = 2f
        val segH = (size.height - gap * (segments - 1)) / segments
        val clamped = level.coerceIn(0f, 1f)
        for (i in 0 until segments) {
            val thresh = (i + 1).toFloat() / segments
            val lit = clamped >= thresh * 0.92f
            val color = when {
                i >= 10 -> if (lit) MixDeckColors.KillRed else MixDeckColors.SurfaceElevated
                i >= 7 -> if (lit) MixDeckColors.AmberWarn else MixDeckColors.SurfaceElevated
                else -> if (lit) MixDeckColors.SyncGreen else MixDeckColors.SurfaceElevated
            }
            val y = size.height - (i + 1) * segH - i * gap
            drawRect(color, Offset(0f, y), Size(size.width, segH))
        }
    }
}

@Composable
fun VerticalChannelFader(
    value: Float,
    accent: Color,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    Canvas(
        modifier = modifier
            .width(28.dp)
            .pointerInput(value) {
                detectVerticalDragGestures { change, dragAmount ->
                    val next = (value - dragAmount / size.height.coerceAtLeast(1)).coerceIn(0f, 1.25f)
                    onValueChange(next)
                    change.consume()
                }
            },
    ) {
        val cx = size.width * 0.5f
        val frac = (value / 1.25f).coerceIn(0f, 1f)
        val thumbY = size.height * (1f - frac)
        drawLine(MixDeckColors.Divider, Offset(cx, 6f), Offset(cx, size.height - 6f), strokeWidth = 5f, cap = StrokeCap.Round)
        drawLine(accent, Offset(cx, thumbY), Offset(cx, size.height - 6f), strokeWidth = 5f, cap = StrokeCap.Round)
        drawRect(
            color = MixDeckColors.TextPrimary,
            topLeft = Offset(cx - 11f, (thumbY - 5f).coerceIn(0f, size.height - 10f)),
            size = Size(22f, 10f),
        )
    }
}

/**
 * Full Portrait 2-Channel Mixer Panel: 3-band LR4 Full-Kill EQ + Kill buttons +
 * Bipolar LPF/HPF Filter + Channel Faders + Stereo LED VU Meters.
 */
@Composable
fun PortraitMixerPanel(
    deckA: DeckState,
    deckB: DeckState,
    mixer: MixerState,
    onEqChange: (DeckId, Float, Float, Float) -> Unit,
    onToggleKill: (DeckId, Int) -> Unit,
    onFilterChange: (DeckId, Float) -> Unit,
    onVolumeChange: (DeckId, Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .fillMaxHeight()
            .padding(horizontal = 10.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        DeckEqStrip(
            deck = deckA,
            accent = MixDeckColors.DeckA,
            onEqChange = { l, m, h -> onEqChange(DeckId.A, l, m, h) },
            onToggleKill = { band -> onToggleKill(DeckId.A, band) },
            onFilterChange = { onFilterChange(DeckId.A, it) },
            modifier = Modifier.weight(1f),
        )

        // Center faders + VU meters
        Row(
            modifier = Modifier.fillMaxHeight().padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            VerticalChannelFader(deckA.channelVolume, MixDeckColors.DeckA, { onVolumeChange(DeckId.A, it) }, Modifier.fillMaxHeight(0.88f))
            VerticalLedVuMeter(deckA.vuLeft, Modifier.fillMaxHeight(0.88f))
            VerticalLedVuMeter(mixer.masterVuLeft, Modifier.fillMaxHeight(0.88f))
            VerticalLedVuMeter(mixer.masterVuRight, Modifier.fillMaxHeight(0.88f))
            VerticalLedVuMeter(deckB.vuLeft, Modifier.fillMaxHeight(0.88f))
            VerticalChannelFader(deckB.channelVolume, MixDeckColors.DeckB, { onVolumeChange(DeckId.B, it) }, Modifier.fillMaxHeight(0.88f))
        }

        DeckEqStrip(
            deck = deckB,
            accent = MixDeckColors.DeckB,
            onEqChange = { l, m, h -> onEqChange(DeckId.B, l, m, h) },
            onToggleKill = { band -> onToggleKill(DeckId.B, band) },
            onFilterChange = { onFilterChange(DeckId.B, it) },
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun DeckEqStrip(
    deck: DeckState,
    accent: Color,
    onEqChange: (Float, Float, Float) -> Unit,
    onToggleKill: (Int) -> Unit,
    onFilterChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxHeight(),
        verticalArrangement = Arrangement.SpaceEvenly,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                RotaryKnob(deck.eqHigh, "HI", accent, { onEqChange(deck.eqLow, deck.eqMid, it) }, { onEqChange(deck.eqLow, deck.eqMid, 0.5f) }, size = 34.dp, killed = deck.eqHighKill)
                KillPill(deck.eqHighKill) { onToggleKill(2) }
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                RotaryKnob(deck.eqMid, "MID", accent, { onEqChange(deck.eqLow, it, deck.eqHigh) }, { onEqChange(deck.eqLow, 0.5f, deck.eqHigh) }, size = 34.dp, killed = deck.eqMidKill)
                KillPill(deck.eqMidKill) { onToggleKill(1) }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                RotaryKnob(deck.eqLow, "LOW", accent, { onEqChange(it, deck.eqMid, deck.eqHigh) }, { onEqChange(0.5f, deck.eqMid, deck.eqHigh) }, size = 34.dp, killed = deck.eqLowKill)
                KillPill(deck.eqLowKill) { onToggleKill(0) }
            }
            RotaryKnob(
                value = deck.filterValue,
                label = if (deck.filterValue < 0.48f) "LPF" else if (deck.filterValue > 0.52f) "HPF" else "FLT",
                accent = if (deck.filterValue < 0.48f || deck.filterValue > 0.52f) MixDeckColors.AmberWarn else accent,
                onValueChange = onFilterChange,
                onDoubleTapReset = { onFilterChange(0.5f) },
                size = 34.dp,
            )
        }
    }
}

@Composable
private fun KillPill(killed: Boolean, onClick: () -> Unit) {
    Text(
        text = "K",
        color = if (killed) Color.White else MixDeckColors.TextMuted,
        fontSize = 8.sp,
        fontWeight = FontWeight.Black,
        modifier = Modifier
            .clip(RoundedCornerShape(3.dp))
            .background(if (killed) MixDeckColors.KillRed else MixDeckColors.SurfaceElevated)
            .border(0.5.dp, if (killed) MixDeckColors.KillRed else MixDeckColors.Divider, RoundedCornerShape(3.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 1.dp),
    )
}

/**
 * Compact center mixer column for Landscape phone view.
 */
@Composable
fun LandscapeCenterMixer(
    deckA: DeckState,
    deckB: DeckState,
    onEqChange: (DeckId, Float, Float, Float) -> Unit,
    onToggleKill: (DeckId, Int) -> Unit,
    onFilterChange: (DeckId, Float) -> Unit,
    onVolumeChange: (DeckId, Float) -> Unit,
    topSlot: @Composable () -> Unit = {},
    crossfaderSlot: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxHeight()
            .padding(horizontal = 4.dp, vertical = 3.dp),
        verticalArrangement = Arrangement.SpaceBetween,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        topSlot()
        Row(
            modifier = Modifier.fillMaxWidth().weight(1f),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    RotaryKnob(deckA.eqHigh, "HI", MixDeckColors.DeckA, { onEqChange(DeckId.A, deckA.eqLow, deckA.eqMid, it) }, { onEqChange(DeckId.A, deckA.eqLow, deckA.eqMid, 0.5f) }, size = 24.dp, killed = deckA.eqHighKill)
                    RotaryKnob(deckA.eqMid, "MID", MixDeckColors.DeckA, { onEqChange(DeckId.A, deckA.eqLow, it, deckA.eqHigh) }, { onEqChange(DeckId.A, deckA.eqLow, 0.5f, deckA.eqHigh) }, size = 24.dp, killed = deckA.eqMidKill)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    RotaryKnob(deckA.eqLow, "LOW", MixDeckColors.DeckA, { onEqChange(DeckId.A, it, deckA.eqMid, deckA.eqHigh) }, { onEqChange(DeckId.A, 0.5f, deckA.eqMid, deckA.eqHigh) }, size = 24.dp, killed = deckA.eqLowKill)
                    RotaryKnob(deckA.filterValue, "FLT", MixDeckColors.DeckA, { onFilterChange(DeckId.A, it) }, { onFilterChange(DeckId.A, 0.5f) }, size = 24.dp)
                }
                KillPill(deckA.eqLowKill) { onToggleKill(DeckId.A, 0) }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(3.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxHeight(0.85f),
            ) {
                VerticalLedVuMeter(deckA.vuLeft, Modifier.fillMaxHeight())
                VerticalLedVuMeter(deckB.vuLeft, Modifier.fillMaxHeight())
            }

            Column(
                modifier = Modifier.weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    RotaryKnob(deckB.eqHigh, "HI", MixDeckColors.DeckB, { onEqChange(DeckId.B, deckB.eqLow, deckB.eqMid, it) }, { onEqChange(DeckId.B, deckB.eqLow, deckB.eqMid, 0.5f) }, size = 24.dp, killed = deckB.eqHighKill)
                    RotaryKnob(deckB.eqMid, "MID", MixDeckColors.DeckB, { onEqChange(DeckId.B, deckB.eqLow, it, deckB.eqHigh) }, { onEqChange(DeckId.B, deckB.eqLow, 0.5f, deckB.eqHigh) }, size = 24.dp, killed = deckB.eqMidKill)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    RotaryKnob(deckB.eqLow, "LOW", MixDeckColors.DeckB, { onEqChange(DeckId.B, it, deckB.eqMid, deckB.eqHigh) }, { onEqChange(DeckId.B, 0.5f, deckB.eqMid, deckB.eqHigh) }, size = 24.dp, killed = deckB.eqLowKill)
                    RotaryKnob(deckB.filterValue, "FLT", MixDeckColors.DeckB, { onFilterChange(DeckId.B, it) }, { onFilterChange(DeckId.B, 0.5f) }, size = 24.dp)
                }
                KillPill(deckB.eqLowKill) { onToggleKill(DeckId.B, 0) }
            }
        }
        crossfaderSlot()
    }
}
