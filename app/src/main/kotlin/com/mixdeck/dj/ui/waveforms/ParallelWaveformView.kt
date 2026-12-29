package com.mixdeck.dj.ui.waveforms

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mixdeck.dj.audio.TempoSyncMath
import com.mixdeck.dj.model.AudioConstants
import com.mixdeck.dj.model.AutoMixPlan
import com.mixdeck.dj.model.DeckId
import com.mixdeck.dj.model.DeckState
import com.mixdeck.dj.model.WaveformPeaks
import com.mixdeck.dj.ui.theme.MixDeckColors
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Vertically stacked parallel frequency-colored waveforms framed by slim 14dp
 * full-track overview seek bars above Deck A and below Deck B.
 * Zero per-frame list allocations inside Compose Canvas draw scope.
 */
@Composable
fun ParallelWaveformStack(
    deckA: DeckState,
    deckB: DeckState,
    onSeek: (DeckId, Long) -> Unit,
    onToggleMaster: (DeckId) -> Unit,
    onToggleSync: (DeckId) -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    autoMixPlan: AutoMixPlan? = null,
    onResetPitchSemiTones: (DeckId) -> Unit = {},
) {
    var zoomSeconds by remember { mutableFloatStateOf(4.5f) } // visible time window in seconds
    val textMeasurer = rememberTextMeasurer()

    val deckAZoneStart = when {
        autoMixPlan == null -> -1L
        autoMixPlan.outDeckId == DeckId.A -> autoMixPlan.outStartFrame
        else -> autoMixPlan.inStartFrame
    }
    val deckAZoneEnd = when {
        autoMixPlan == null -> -1L
        autoMixPlan.outDeckId == DeckId.A -> autoMixPlan.outEndFrame
        else -> autoMixPlan.inStartFrame + ((60.0 / (deckA.beatGrid?.bpm?.takeIf { it > 20.0 } ?: autoMixPlan.targetEndBpm)) * AudioConstants.SAMPLE_RATE * 4.0 * autoMixPlan.transitionBars).roundToLong()
    }
    val deckAIsOutZone = autoMixPlan?.outDeckId == DeckId.A

    val deckBZoneStart = when {
        autoMixPlan == null -> -1L
        autoMixPlan.outDeckId == DeckId.B -> autoMixPlan.outStartFrame
        else -> autoMixPlan.inStartFrame
    }
    val deckBZoneEnd = when {
        autoMixPlan == null -> -1L
        autoMixPlan.outDeckId == DeckId.B -> autoMixPlan.outEndFrame
        else -> autoMixPlan.inStartFrame + ((60.0 / (deckB.beatGrid?.bpm?.takeIf { it > 20.0 } ?: autoMixPlan.targetEndBpm)) * AudioConstants.SAMPLE_RATE * 4.0 * autoMixPlan.transitionBars).roundToLong()
    }
    val deckBIsOutZone = autoMixPlan?.outDeckId == DeckId.B

    // Normalize horizontal scale to Deck A/Master effective BPM so beat markers visually align
    val refBpm = when {
        deckA.isMaster && deckA.effectiveBpm > 0.0 -> deckA.effectiveBpm
        deckB.isMaster && deckB.effectiveBpm > 0.0 -> deckB.effectiveBpm
        deckA.effectiveBpm > 0.0 -> deckA.effectiveBpm
        deckB.effectiveBpm > 0.0 -> deckB.effectiveBpm
        else -> 120.0
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(Color(0xFF07090D))
            .border(0.5.dp, MixDeckColors.Divider),
    ) {
        // Slim Deck A Full-Track Overview Bar
        OverviewSeekStrip(
            deck = deckA,
            accent = MixDeckColors.DeckA,
            mixZoneStart = deckAZoneStart,
            mixZoneEnd = deckAZoneEnd,
            isOutZone = deckAIsOutZone,
            onSeek = { onSeek(DeckId.A, it) },
            modifier = Modifier.fillMaxWidth().height(14.dp),
        )

        // Deck A Compact Header
        DeckWaveHeader(
            deck = deckA,
            accent = MixDeckColors.DeckA,
            dimAccent = MixDeckColors.DeckADim,
            onMaster = { onToggleMaster(DeckId.A) },
            onSync = { onToggleSync(DeckId.A) },
            onResetPitchSemiTones = { onResetPitchSemiTones(DeckId.A) },
        )

        // Stacked Zoomed Waveforms with pinch-to-zoom
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(if (compact) 64.dp else 118.dp)
                .pointerInput(Unit) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        do {
                            val event = awaitPointerEvent()
                            if (event.changes.size >= 2) {
                                val zoom = event.calculateZoom()
                                if (abs(zoom - 1f) > 0.001f) {
                                    zoomSeconds = (zoomSeconds / zoom).coerceIn(1.5f, 16f)
                                    event.changes.forEach { it.consume() }
                                }
                            }
                        } while (event.changes.any { it.pressed })
                    }
                },
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                ZoomedDeckWaveform(
                    deck = deckA,
                    accent = MixDeckColors.DeckA,
                    refBpm = refBpm,
                    zoomSeconds = zoomSeconds,
                    textMeasurer = textMeasurer,
                    mixZoneStart = deckAZoneStart,
                    mixZoneEnd = deckAZoneEnd,
                    isOutZone = deckAIsOutZone,
                    onScrubFrames = { delta -> onSeek(DeckId.A, deckA.playheadFrame + delta) },
                    modifier = Modifier.fillMaxWidth().weight(1f),
                )
                HorizontalDivider(color = MixDeckColors.Divider, thickness = 1.dp)
                ZoomedDeckWaveform(
                    deck = deckB,
                    accent = MixDeckColors.DeckB,
                    refBpm = refBpm,
                    zoomSeconds = zoomSeconds,
                    textMeasurer = textMeasurer,
                    mixZoneStart = deckBZoneStart,
                    mixZoneEnd = deckBZoneEnd,
                    isOutZone = deckBIsOutZone,
                    onScrubFrames = { delta -> onSeek(DeckId.B, deckB.playheadFrame + delta) },
                    modifier = Modifier.fillMaxWidth().weight(1f),
                )
            }

            // Shared vertical center playhead needle across both decks
            Canvas(modifier = Modifier.fillMaxSize()) {
                val cx = size.width * 0.5f
                drawLine(Color.White, Offset(cx, 0f), Offset(cx, size.height), strokeWidth = 2.5f)
                drawRect(Color.White, Offset(cx - 3f, 0f), Size(6f, 4f))
                drawRect(Color.White, Offset(cx - 3f, size.height - 4f), Size(6f, 4f))
            }
        }

        // Deck B Compact Header
        DeckWaveHeader(
            deck = deckB,
            accent = MixDeckColors.DeckB,
            dimAccent = MixDeckColors.DeckBDim,
            onMaster = { onToggleMaster(DeckId.B) },
            onSync = { onToggleSync(DeckId.B) },
            onResetPitchSemiTones = { onResetPitchSemiTones(DeckId.B) },
        )

        // Slim Deck B Full-Track Overview Bar
        OverviewSeekStrip(
            deck = deckB,
            accent = MixDeckColors.DeckB,
            mixZoneStart = deckBZoneStart,
            mixZoneEnd = deckBZoneEnd,
            isOutZone = deckBIsOutZone,
            onSeek = { onSeek(DeckId.B, it) },
            modifier = Modifier.fillMaxWidth().height(14.dp),
        )
    }
}

@Composable
private fun DeckWaveHeader(
    deck: DeckState,
    accent: Color,
    dimAccent: Color,
    onMaster: () -> Unit,
    onSync: () -> Unit,
    onResetPitchSemiTones: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(20.dp)
            .background(MixDeckColors.Surface)
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Text(
            text = deck.id.name,
            color = accent,
            fontWeight = FontWeight.Black,
            fontSize = 10.sp,
        )
        val err = deck.loadError
        Text(
            text = if (err != null) "ERR: $err" else (deck.track?.title ?: "Empty Deck"),
            color = when {
                err != null -> MixDeckColors.KillRed
                deck.track != null -> MixDeckColors.TextPrimary
                else -> MixDeckColors.TextMuted
            },
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (deck.isAnalyzing) {
            Text("SCAN…", color = MixDeckColors.AmberWarn, fontSize = 9.sp, fontWeight = FontWeight.Bold)
        }
        deck.effectiveCamelotKey?.let { key ->
            Text(
                text = key,
                color = MixDeckColors.SyncGreen,
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
            )
        }
        if (abs(deck.pitchSemiTones) >= 0.5f) {
            val st = deck.pitchSemiTones.roundToInt()
            val sign = if (st > 0) "+" else ""
            Text(
                text = "$sign${st}st",
                color = Color.Black,
                fontSize = 8.sp,
                fontWeight = FontWeight.Black,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier
                    .clip(RoundedCornerShape(3.dp))
                    .background(MixDeckColors.AmberWarn)
                    .pointerInput(deck.id) { detectTapGestures { onResetPitchSemiTones() } }
                    .padding(horizontal = 3.dp, vertical = 1.dp),
            )
        }
        Text(
            text = TempoSyncMath.formatBpm(deck.effectiveBpm.takeIf { it > 0.0 } ?: deck.beatGrid?.bpm),
            color = accent,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace,
        )
        // Beat pulse indicator dot
        Canvas(modifier = Modifier.height(8.dp).padding(horizontal = 1.dp)) {
            val active = deck.isPlaying && deck.beatPhase < 0.25f
            val r = if (deck.barBeatIndex == 0 && active) 4f else 3f
            drawCircle(
                color = if (active) (if (deck.barBeatIndex == 0) Color.White else accent) else MixDeckColors.Divider,
                radius = r,
            )
        }
        Text(
            text = "M",
            color = if (deck.isMaster) Color.Black else MixDeckColors.TextMuted,
            fontSize = 8.sp,
            fontWeight = FontWeight.ExtraBold,
            modifier = Modifier
                .clip(RoundedCornerShape(3.dp))
                .background(if (deck.isMaster) MixDeckColors.AmberWarn else MixDeckColors.SurfaceElevated)
                .pointerInput(deck.id) { detectTapGestures { onMaster() } }
                .padding(horizontal = 4.dp, vertical = 1.dp),
        )
        Text(
            text = "SYNC",
            color = if (deck.isSynced) Color.Black else accent,
            fontSize = 8.sp,
            fontWeight = FontWeight.ExtraBold,
            modifier = Modifier
                .clip(RoundedCornerShape(3.dp))
                .background(if (deck.isSynced) MixDeckColors.SyncGreen else dimAccent)
                .pointerInput(deck.id) { detectTapGestures { onSync() } }
                .padding(horizontal = 5.dp, vertical = 1.dp),
        )
    }
}

@Composable
private fun OverviewSeekStrip(
    deck: DeckState,
    accent: Color,
    mixZoneStart: Long,
    mixZoneEnd: Long,
    isOutZone: Boolean,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    Canvas(
        modifier = modifier
            .background(Color(0xFF0E121A))
            .pointerInput(deck.totalFrames, deck.isPlaying) {
                detectTapGestures(
                    onTap = { offset ->
                        if (deck.totalFrames > 0L && !deck.isPlaying) {
                            val frac = (offset.x / size.width).coerceIn(0f, 1f)
                            onSeek((frac * deck.totalFrames).toLong())
                        }
                    },
                    onLongPress = { offset ->
                        if (deck.totalFrames > 0L) {
                            val frac = (offset.x / size.width).coerceIn(0f, 1f)
                            onSeek((frac * deck.totalFrames).toLong())
                        }
                    },
                )
            }
            .pointerInput(deck.totalFrames, deck.isPlaying) {
                detectHorizontalDragGestures { change, _ ->
                    if (deck.totalFrames > 0L) {
                        val frac = (change.position.x / size.width).coerceIn(0f, 1f)
                        onSeek((frac * deck.totalFrames).toLong())
                        change.consume()
                    }
                }
            },
    ) {
        val peaks = deck.waveform
        val total = deck.totalFrames
        if (peaks != null && peaks.peakCount > 0) {
            val cols = size.width.toInt().coerceAtLeast(1)
            val step = 2
            var x = 0
            while (x < cols) {
                val pStart = (x.toLong() * peaks.peakCount / cols).toInt().coerceIn(0, peaks.peakCount - 1)
                val pEnd = (((x + step).toLong() * peaks.peakCount) / cols).toInt().coerceIn(pStart + 1, peaks.peakCount)
                var maxB = 0; var maxM = 0; var maxH = 0
                for (i in pStart until pEnd) {
                    val b = peaks.bass[i].toInt() and 0xFF
                    val m = peaks.mid[i].toInt() and 0xFF
                    val h = peaks.high[i].toInt() and 0xFF
                    if (b > maxB) maxB = b
                    if (m > maxM) maxM = m
                    if (h > maxH) maxH = h
                }
                val amp = max(maxB, max(maxM, maxH)) / 255f
                val barH = (amp * size.height * 0.9f).coerceAtLeast(1f)
                val color = blendFreqColor(maxB / 255f, maxM / 255f, maxH / 255f, alpha = 0.72f)
                val y = (size.height - barH) * 0.5f
                drawRect(color, Offset(x.toFloat(), y), Size(step.toFloat() - 0.3f, barH))
                x += step
            }
        }
        // AutoMix planned transition zone overlay
        if (total > 0L && mixZoneStart >= 0L && mixZoneEnd > mixZoneStart) {
            val zx1 = (mixZoneStart.toFloat() / total.toFloat()).coerceIn(0f, 1f) * size.width
            val zx2 = (mixZoneEnd.toFloat() / total.toFloat()).coerceIn(0f, 1f) * size.width
            if (zx2 > zx1) {
                val fillCol = if (isOutZone) Color(0x38FFAB00) else Color(0x3800E676)
                val edgeCol = if (isOutZone) Color(0xDDFFAB00) else Color(0xDD00E676)
                drawRect(fillCol, Offset(zx1, 0f), Size(zx2 - zx1, size.height))
                drawLine(edgeCol, Offset(zx1, 0f), Offset(zx1, size.height), strokeWidth = 2f)
                drawLine(edgeCol, Offset(zx2, 0f), Offset(zx2, size.height), strokeWidth = 2f)
            }
        }
        // Hot cue ticks
        if (total > 0L) {
            for (cue in deck.hotCues) {
                if (cue != null) {
                    val cx = (cue.framePosition.toFloat() / total.toFloat()) * size.width
                    drawLine(Color(cue.colorArgb), Offset(cx, 0f), Offset(cx, size.height), strokeWidth = 2f)
                }
            }
            // Playhead cursor
            val px = (deck.playheadFrame.toFloat() / total.toFloat()).coerceIn(0f, 1f) * size.width
            drawRect(Color.Black.copy(alpha = 0.38f), Offset.Zero, Size(px, size.height))
            drawLine(accent, Offset(px, 0f), Offset(px, size.height), strokeWidth = 2.5f)
        }
    }
}

@Composable
private fun ZoomedDeckWaveform(
    deck: DeckState,
    accent: Color,
    refBpm: Double,
    zoomSeconds: Float,
    textMeasurer: TextMeasurer,
    mixZoneStart: Long,
    mixZoneEnd: Long,
    isOutZone: Boolean,
    onScrubFrames: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val labelStyle = remember {
        TextStyle(color = Color.White.copy(alpha = 0.85f), fontSize = 8.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
    }

    Canvas(
        modifier = modifier
            .background(Color(0xFF06080C))
            .pointerInput(deck.totalFrames, zoomSeconds) {
                detectHorizontalDragGestures { change, dragAmount ->
                    if (deck.totalFrames > 0L && size.width > 0) {
                        val framesVisible = zoomSeconds * AudioConstants.SAMPLE_RATE
                        val deltaFrames = (-dragAmount / size.width * framesVisible).toLong()
                        onScrubFrames(deltaFrames)
                        change.consume()
                    }
                }
            },
    ) {
        val w = size.width
        val h = size.height
        val midY = h * 0.5f
        val halfH = h * 0.44f

        // Compute visible source frame window, normalized by deck's BPM vs refBpm so beats line up
        val deckBaseBpm = deck.beatGrid?.bpm ?: 0.0
        val bpmScale = if (deckBaseBpm > 0.0 && refBpm > 0.0) {
            (deckBaseBpm / refBpm).coerceIn(0.5, 2.0)
        } else 1.0
        val visibleFrames = (zoomSeconds * AudioConstants.SAMPLE_RATE * bpmScale).toLong().coerceAtLeast(4410L)
        val halfWindow = visibleFrames / 2L
        val centerFrame = deck.playheadFrame
        val startFrame = centerFrame - halfWindow
        val endFrame = centerFrame + halfWindow
        val pxPerFrame = w / visibleFrames.toFloat()

        // AutoMix planned transition zone overlay
        if (mixZoneStart >= 0L && mixZoneEnd > mixZoneStart) {
            val zx1 = ((mixZoneStart - startFrame) * pxPerFrame).coerceIn(0f, w)
            val zx2 = ((mixZoneEnd - startFrame) * pxPerFrame).coerceIn(0f, w)
            if (zx2 > zx1) {
                val fillCol = if (isOutZone) Color(0x2EFFAB00) else Color(0x2E00E676)
                val edgeCol = if (isOutZone) Color(0xCCFFAB00) else Color(0xCC00E676)
                drawRect(fillCol, Offset(zx1, 0f), Size(zx2 - zx1, h))
                if (mixZoneStart in startFrame..endFrame) {
                    drawLine(edgeCol, Offset(zx1, 0f), Offset(zx1, h), strokeWidth = 2f)
                }
                if (mixZoneEnd in startFrame..endFrame) {
                    drawLine(edgeCol, Offset(zx2, 0f), Offset(zx2, h), strokeWidth = 2f)
                }
            }
        }

        // Active Loop Shaded Region
        if (deck.loop.active && deck.loop.endFrame > deck.loop.startFrame) {
            val lx1 = ((deck.loop.startFrame - startFrame) * pxPerFrame).coerceIn(0f, w)
            val lx2 = ((deck.loop.endFrame - startFrame) * pxPerFrame).coerceIn(0f, w)
            if (lx2 > lx1) {
                drawRect(MixDeckColors.SyncGreen.copy(alpha = 0.16f), Offset(lx1, 0f), Size(lx2 - lx1, h))
                drawLine(MixDeckColors.SyncGreen, Offset(lx1, 0f), Offset(lx1, h), strokeWidth = 1.5f)
                drawLine(MixDeckColors.SyncGreen, Offset(lx2, 0f), Offset(lx2, h), strokeWidth = 1.5f)
            }
        }

        // RGB-blended 3-band waveform peaks
        val peaks: WaveformPeaks? = deck.waveform
        if (peaks != null && peaks.peakCount > 0) {
            val pps = peaks.peaksPerSecond.toDouble()
            val barStepPx = 2f
            val numBars = (w / barStepPx).toInt()
            for (b in 0 until numBars) {
                val fx0 = startFrame + ((b * barStepPx) / pxPerFrame).toLong()
                val fx1 = startFrame + (((b + 1) * barStepPx) / pxPerFrame).toLong()
                if (fx1 < 0L || fx0 >= peaks.frameCount) continue
                val p0 = ((fx0.coerceAtLeast(0L) * pps) / AudioConstants.SAMPLE_RATE).toInt().coerceIn(0, peaks.peakCount - 1)
                val p1 = max(p0 + 1, ((fx1.coerceAtMost(peaks.frameCount - 1) * pps) / AudioConstants.SAMPLE_RATE).toInt().coerceIn(p0 + 1, peaks.peakCount))

                var maxB = 0; var maxM = 0; var maxH = 0
                for (i in p0 until p1) {
                    val bv = peaks.bass[i].toInt() and 0xFF
                    val mv = peaks.mid[i].toInt() and 0xFF
                    val hv = peaks.high[i].toInt() and 0xFF
                    if (bv > maxB) maxB = bv
                    if (mv > maxM) maxM = mv
                    if (hv > maxH) maxH = hv
                }
                val bNorm = maxB / 255f
                val mNorm = maxM / 255f
                val hNorm = maxH / 255f
                val amp = max(bNorm, max(mNorm, hNorm))
                if (amp < 0.01f) continue

                val x = b * barStepPx
                val barHalf = amp * halfH
                val col = blendFreqColor(bNorm, mNorm, hNorm, alpha = 0.92f)
                drawLine(col, Offset(x, midY - barHalf), Offset(x, midY + barHalf), strokeWidth = 1.6f)
                // Inner bright high-frequency core highlight
                if (hNorm > 0.15f) {
                    val hHalf = hNorm * halfH * 0.65f
                    drawLine(MixDeckColors.WaveHigh.copy(alpha = 0.6f), Offset(x, midY - hHalf), Offset(x, midY + hHalf), strokeWidth = 1.0f)
                }
            }
        } else {
            // Subtle center baseline before peaks load
            drawLine(accent.copy(alpha = 0.25f), Offset(0f, midY), Offset(w, midY), strokeWidth = 1f)
        }

        // Beat-grid lines and bar numbers
        val grid = deck.beatGrid
        if (grid != null && grid.bpm > 0.0) {
            val fpb = (60.0 / grid.bpm) * AudioConstants.SAMPLE_RATE
            val firstBeatIdx = ceil((startFrame - grid.downbeatFrame) / fpb).toLong()
            val lastBeatIdx = floor((endFrame - grid.downbeatFrame) / fpb).toLong()
            for (bi in firstBeatIdx..lastBeatIdx) {
                val bf = grid.downbeatFrame + (bi * fpb).toLong()
                if (bf < 0L) continue
                val x = (bf - startFrame) * pxPerFrame
                val isDownbeat = ((bi % 4L) + 4L) % 4L == 0L
                if (isDownbeat) {
                    drawLine(Color.White.copy(alpha = 0.85f), Offset(x, 0f), Offset(x, h), strokeWidth = 1.6f)
                    val barNum = (bi / 4L) + 1L
                    if (barNum >= 1L && x in 2f..(w - 20f)) {
                        drawText(textMeasurer, "$barNum", Offset(x + 2f, 1f), labelStyle)
                    }
                } else {
                    drawLine(accent.copy(alpha = 0.35f), Offset(x, h * 0.15f), Offset(x, h * 0.85f), strokeWidth = 0.9f)
                }
            }
        }

        // Cue point marker
        if (deck.cueFrame in startFrame..endFrame && deck.totalFrames > 0L) {
            val cx = (deck.cueFrame - startFrame) * pxPerFrame
            drawLine(MixDeckColors.AmberWarn, Offset(cx, 0f), Offset(cx, h), strokeWidth = 1.8f)
        }

        // Hot Cue flags
        for (cue in deck.hotCues) {
            if (cue != null && cue.framePosition in startFrame..endFrame) {
                val cx = (cue.framePosition - startFrame) * pxPerFrame
                val c = Color(cue.colorArgb)
                drawLine(c, Offset(cx, 0f), Offset(cx, h), strokeWidth = 2f)
                drawRect(c, Offset(cx, 0f), Size(11f, 10f))
            }
        }
    }
}

private fun blendFreqColor(bass: Float, mid: Float, high: Float, alpha: Float): Color {
    val total = (bass + mid + high).coerceAtLeast(1e-4f)
    val wb = bass / total
    val wm = mid / total
    val wh = high / total
    // Bass: Red/Amber (1.0, 0.32, 0.18), Mid: Green/Cyan (0.05, 0.90, 0.62), High: Blue/White (0.85, 0.94, 1.0)
    val r = (wb * 1.00f + wm * 0.05f + wh * 0.85f).coerceIn(0f, 1f)
    val g = (wb * 0.32f + wm * 0.90f + wh * 0.94f).coerceIn(0f, 1f)
    val b = (wb * 0.18f + wm * 0.62f + wh * 1.00f).coerceIn(0f, 1f)
    return Color(r, g, b, alpha)
}
