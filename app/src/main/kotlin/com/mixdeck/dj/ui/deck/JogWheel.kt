package com.mixdeck.dj.ui.deck

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import com.mixdeck.dj.model.AudioConstants
import com.mixdeck.dj.model.DeckState
import com.mixdeck.dj.ui.theme.MixDeckColors
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Tactile vinyl jog wheel with concentric touch zones:
 *  - Inner 68% radius: vinyl scratch (signed angular velocity forwarded to C++ cubic interpolator)
 *  - Outer 32% ring: momentary pitch-bend nudge (+-6%)
 */
@Composable
fun JogWheel(
    deck: DeckState,
    accent: Color,
    onScratch: (touching: Boolean, velocityRatio: Float) -> Unit,
    onPitchBend: (nudgeRatio: Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    var activeMode by remember { mutableStateOf(0) } // 0=idle, 1=scratch, 2=bend
    var lastScratchTimeMs by remember { mutableFloatStateOf(0f) }

    // 33 1/3 RPM rotation angle tied directly to canonical playhead frame
    val seconds = deck.playheadFrame.toDouble() / AudioConstants.SAMPLE_RATE
    val angleRad = ((seconds * (33.3333 / 60.0)) * 2.0 * PI) % (2.0 * PI)

    Canvas(
        modifier = modifier
            .aspectRatio(1f)
            .pointerInput(deck.id) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = true)
                    val cx = size.width * 0.5f
                    val cy = size.height * 0.5f
                    val radius = minOf(cx, cy).coerceAtLeast(1f)
                    val dx0 = down.position.x - cx
                    val dy0 = down.position.y - cy
                    val distFrac = hypot(dx0, dy0) / radius
                    val isScratch = distFrac <= 0.68f
                    activeMode = if (isScratch) 1 else 2

                    var prevAngle = atan2(dy0, dx0)
                    var prevTimeNs = down.uptimeMillis
                    if (isScratch) {
                        onScratch(true, 0f)
                    }

                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) {
                                change.consume()
                                break
                            }
                            val dx = change.position.x - cx
                            val dy = change.position.y - cy
                            val curAngle = atan2(dy, dx)
                            var dAngle = curAngle - prevAngle
                            if (dAngle > PI) dAngle -= (2.0 * PI).toFloat()
                            if (dAngle < -PI) dAngle += (2.0 * PI).toFloat()
                            val dtSec = ((change.uptimeMillis - prevTimeNs).coerceAtLeast(4L)) / 1000f

                            if (isScratch) {
                                // 1 revolution per 1.8s = 1.0x nominal 33 1/3 RPM velocity
                                val nominalOmega = (2.0 * PI / 1.8).toFloat()
                                val vel = ((dAngle / dtSec) / nominalOmega).coerceIn(-6f, 6f)
                                onScratch(true, vel)
                            } else {
                                val bend = (dAngle * 0.35f).coerceIn(-0.06f, 0.06f)
                                onPitchBend(bend)
                            }
                            prevAngle = curAngle
                            prevTimeNs = change.uptimeMillis
                            lastScratchTimeMs = change.uptimeMillis.toFloat()
                            change.consume()
                        }
                    } finally {
                        if (isScratch) onScratch(false, 0f) else onPitchBend(0f)
                        activeMode = 0
                    }
                }
            },
    ) {
        val cx = size.width * 0.5f
        val cy = size.height * 0.5f
        val outerR = minOf(cx, cy) - 3f
        val innerR = outerR * 0.68f

        // Outer pitch-bend rim ring
        drawCircle(color = MixDeckColors.SurfaceElevated, radius = outerR, center = Offset(cx, cy))
        drawCircle(
            color = if (activeMode == 2) accent else accent.copy(alpha = 0.45f),
            radius = outerR - 2f,
            center = Offset(cx, cy),
            style = Stroke(width = if (activeMode == 2) 5f else 3f),
        )

        // Subtle rim grip notches
        for (i in 0 until 24) {
            val a = (i * (2.0 * PI / 24.0) + angleRad * 0.25)
            val r0 = outerR * 0.86f
            val r1 = outerR * 0.94f
            drawLine(
                color = MixDeckColors.Divider,
                start = Offset(cx + (cos(a) * r0).toFloat(), cy + (sin(a) * r0).toFloat()),
                end = Offset(cx + (cos(a) * r1).toFloat(), cy + (sin(a) * r1).toFloat()),
                strokeWidth = 2f,
                cap = StrokeCap.Round,
            )
        }

        // Inner vinyl platter
        drawCircle(
            color = if (activeMode == 1) Color(0xFF1A1F2B) else Color(0xFF0E1117),
            radius = innerR,
            center = Offset(cx, cy),
        )
        // Vinyl grooves
        for (f in floatArrayOf(0.88f, 0.76f, 0.64f, 0.52f)) {
            drawCircle(
                color = Color.White.copy(alpha = 0.05f),
                radius = innerR * f,
                center = Offset(cx, cy),
                style = Stroke(width = 1f),
            )
        }

        // Rotating platter needle stripe synced to playhead
        val markerX = cx + (cos(angleRad) * innerR * 0.90f).toFloat()
        val markerY = cy + (sin(angleRad) * innerR * 0.90f).toFloat()
        drawLine(
            color = accent,
            start = Offset(cx + (cos(angleRad) * innerR * 0.28f).toFloat(), cy + (sin(angleRad) * innerR * 0.28f).toFloat()),
            end = Offset(markerX, markerY),
            strokeWidth = 4f,
            cap = StrokeCap.Round,
        )

        // Center spindle label
        drawCircle(color = MixDeckColors.Surface, radius = innerR * 0.30f, center = Offset(cx, cy))
        drawCircle(
            color = if (deck.isPlaying) accent else MixDeckColors.TextMuted,
            radius = innerR * 0.30f,
            center = Offset(cx, cy),
            style = Stroke(width = 2.5f),
        )
        // Small cue dot on inner rim
        drawCircle(
            color = MixDeckColors.AmberWarn,
            radius = 3.5f,
            center = Offset(cx, cy - innerR * 0.90f),
        )
    }
}
