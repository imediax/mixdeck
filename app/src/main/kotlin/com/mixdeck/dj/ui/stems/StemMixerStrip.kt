package com.mixdeck.dj.ui.stems

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mixdeck.dj.model.DeckId
import com.mixdeck.dj.model.DeckState
import com.mixdeck.dj.model.StemId
import com.mixdeck.dj.model.StemSeparationState
import com.mixdeck.dj.ui.theme.MixDeckColors

// Display order favored by DJs: Vocals, Drums, Bass, Other
private val STEM_DISPLAY_ORDER = listOf(StemId.VOCALS, StemId.DRUMS, StemId.BASS, StemId.OTHER)

private fun stemAccent(id: StemId): Color = when (id) {
    StemId.VOCALS -> MixDeckColors.StemVocals
    StemId.DRUMS -> MixDeckColors.StemDrums
    StemId.BASS -> MixDeckColors.StemBass
    StemId.OTHER -> MixDeckColors.StemOther
}

/**
 * Portrait Dual-Deck Simultaneous Stem Mixer (User Option 1):
 * Shows Deck A directly above Deck B so the DJ can isolate Deck A's vocals
 * while dropping Deck B's drums live with two fingers.
 */
@Composable
fun DualDeckStemPanel(
    deckA: DeckState,
    deckB: DeckState,
    onSplitClick: (DeckId) -> Unit,
    onCancelSplit: (DeckId) -> Unit,
    onStemGain: (DeckId, StemId, Float) -> Unit,
    onToggleMute: (DeckId, StemId) -> Unit,
    onToggleSolo: (DeckId, StemId) -> Unit,
    onAcapella: (DeckId) -> Unit,
    onInstrumental: (DeckId) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .fillMaxHeight()
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.SpaceEvenly,
    ) {
        DeckStemCompactRow(
            deck = deckA,
            deckAccent = MixDeckColors.DeckA,
            onSplitClick = { onSplitClick(DeckId.A) },
            onCancelSplit = { onCancelSplit(DeckId.A) },
            onStemGain = { s, g -> onStemGain(DeckId.A, s, g) },
            onToggleMute = { s -> onToggleMute(DeckId.A, s) },
            onToggleSolo = { s -> onToggleSolo(DeckId.A, s) },
            onAcapella = { onAcapella(DeckId.A) },
            onInstrumental = { onInstrumental(DeckId.A) },
        )
        HorizontalDivider(color = MixDeckColors.Divider, modifier = Modifier.padding(vertical = 4.dp))
        DeckStemCompactRow(
            deck = deckB,
            deckAccent = MixDeckColors.DeckB,
            onSplitClick = { onSplitClick(DeckId.B) },
            onCancelSplit = { onCancelSplit(DeckId.B) },
            onStemGain = { s, g -> onStemGain(DeckId.B, s, g) },
            onToggleMute = { s -> onToggleMute(DeckId.B, s) },
            onToggleSolo = { s -> onToggleSolo(DeckId.B, s) },
            onAcapella = { onAcapella(DeckId.B) },
            onInstrumental = { onInstrumental(DeckId.B) },
        )
    }
}

@Composable
fun SingleDeckStemPanel(
    deck: DeckState,
    deckAccent: Color,
    onSplitClick: () -> Unit,
    onCancelSplit: () -> Unit,
    onStemGain: (StemId, Float) -> Unit,
    onToggleMute: (StemId) -> Unit,
    onToggleSolo: (StemId) -> Unit,
    onAcapella: () -> Unit,
    onInstrumental: () -> Unit,
    modifier: Modifier = Modifier,
) {
    DeckStemCompactRow(
        deck = deck,
        deckAccent = deckAccent,
        onSplitClick = onSplitClick,
        onCancelSplit = onCancelSplit,
        onStemGain = onStemGain,
        onToggleMute = onToggleMute,
        onToggleSolo = onToggleSolo,
        onAcapella = onAcapella,
        onInstrumental = onInstrumental,
        modifier = modifier.padding(horizontal = 6.dp, vertical = 4.dp),
    )
}

@Composable
private fun DeckStemCompactRow(
    deck: DeckState,
    deckAccent: Color,
    onSplitClick: () -> Unit,
    onCancelSplit: () -> Unit,
    onStemGain: (StemId, Float) -> Unit,
    onToggleMute: (StemId) -> Unit,
    onToggleSolo: (StemId) -> Unit,
    onAcapella: () -> Unit,
    onInstrumental: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val stems = deck.stems
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        // Header row: Deck badge | Split button or progress ring | ACA | INST
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text("DECK ${deck.id.name}", color = deckAccent, fontSize = 10.sp, fontWeight = FontWeight.Black)

            when (val sep = stems.separationState) {
                is StemSeparationState.Running -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .background(MixDeckColors.SurfaceElevated)
                            .clickable(onClick = onCancelSplit)
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    ) {
                        CircularProgressIndicator(
                            progress = { sep.progress.coerceIn(0f, 1f) },
                            modifier = Modifier.size(13.dp),
                            color = MixDeckColors.StemVocals,
                            strokeWidth = 2.dp,
                        )
                        Spacer(Modifier.width(4.dp))
                        Text("${(sep.progress * 100).toInt()}% ✕", color = MixDeckColors.TextPrimary, fontSize = 9.sp, fontFamily = FontFamily.Monospace)
                    }
                }
                is StemSeparationState.Failed -> {
                    Text(
                        text = "RETRY SPLIT",
                        color = Color.White,
                        fontSize = 8.sp,
                        fontWeight = FontWeight.Black,
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .background(MixDeckColors.KillRed)
                            .clickable(enabled = deck.track != null, onClick = onSplitClick)
                            .padding(horizontal = 7.dp, vertical = 3.dp),
                    )
                }
                else -> {
                    Text(
                        text = if (stems.active) "STEMS ON" else "SPLIT STEMS",
                        color = if (stems.active) Color.Black else MixDeckColors.TextPrimary,
                        fontSize = 8.sp,
                        fontWeight = FontWeight.Black,
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .background(if (stems.active) MixDeckColors.SyncGreen else MixDeckColors.StemVocals.copy(alpha = 0.85f))
                            .clickable(enabled = deck.track != null && !stems.active, onClick = onSplitClick)
                            .padding(horizontal = 7.dp, vertical = 3.dp),
                    )
                }
            }

            Spacer(Modifier.weight(1f))

            val isAca = stems.soloed[StemId.VOCALS.index] && !stems.soloed[StemId.DRUMS.index]
            val isInst = stems.muted[StemId.VOCALS.index] && stems.soloed.none { it }
            Text(
                "ACA",
                color = if (isAca) Color.Black else MixDeckColors.StemVocals,
                fontSize = 8.sp,
                fontWeight = FontWeight.Black,
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .background(if (isAca) MixDeckColors.StemVocals else MixDeckColors.SurfaceElevated)
                    .clickable(enabled = stems.stemsAvailable, onClick = onAcapella)
                    .padding(horizontal = 6.dp, vertical = 3.dp),
            )
            Text(
                "INST",
                color = if (isInst) Color.Black else MixDeckColors.DeckA,
                fontSize = 8.sp,
                fontWeight = FontWeight.Black,
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .background(if (isInst) MixDeckColors.DeckA else MixDeckColors.SurfaceElevated)
                    .clickable(enabled = stems.stemsAvailable, onClick = onInstrumental)
                    .padding(horizontal = 6.dp, vertical = 3.dp),
            )
        }

        // Inline error message if stem separation failed
        val sepFail = stems.separationState as? StemSeparationState.Failed
        if (sepFail != null) {
            Text(
                text = sepFail.message,
                color = MixDeckColors.KillRed,
                fontSize = 9.sp,
                maxLines = 2,
            )
        }

        // 4 Interactive Stem Pads (tap=mute, long-press=solo, drag-horizontal=gain 0..150%)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            STEM_DISPLAY_ORDER.forEach { stemId ->
                StemFaderPad(
                    stemId = stemId,
                    gain = stems.gains[stemId.index],
                    isSolo = stems.soloed[stemId.index],
                    isAudible = !stems.isEffectivelyMuted(stemId),
                    enabled = stems.stemsAvailable,
                    onGainChange = { onStemGain(stemId, it) },
                    onTapMute = { onToggleMute(stemId) },
                    onLongPressSolo = { onToggleSolo(stemId) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun StemFaderPad(
    stemId: StemId,
    gain: Float,
    isSolo: Boolean,
    isAudible: Boolean,
    enabled: Boolean,
    onGainChange: (Float) -> Unit,
    onTapMute: () -> Unit,
    onLongPressSolo: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val accent = stemAccent(stemId)
    val fillFraction = (gain / 1.5f).coerceIn(0f, 1f)
    val borderColor = when {
        !enabled -> MixDeckColors.Divider
        isSolo -> MixDeckColors.AmberWarn
        isAudible -> accent
        else -> MixDeckColors.Divider
    }

    Box(
        modifier = modifier
            .height(34.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(MixDeckColors.SurfaceElevated)
            .border(if (isSolo) 1.5.dp else 0.75.dp, borderColor, RoundedCornerShape(6.dp))
            .combinedClickable(
                enabled = enabled,
                onClick = onTapMute,
                onLongClick = onLongPressSolo,
            )
            .pointerInput(enabled, gain) {
                if (!enabled) return@pointerInput
                detectHorizontalDragGestures { change, drag ->
                    val next = (gain + drag / size.width.coerceAtLeast(1) * 1.5f).coerceIn(0f, 1.5f)
                    onGainChange(next)
                    change.consume()
                }
            },
    ) {
        if (enabled && isAudible) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(fillFraction)
                    .fillMaxHeight()
                    .background(accent.copy(alpha = 0.30f)),
            )
        }
        Column(
            modifier = Modifier.align(Alignment.Center),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = stemId.label.uppercase(),
                color = if (enabled && isAudible) Color.White else MixDeckColors.TextMuted,
                fontSize = 8.sp,
                fontWeight = FontWeight.Black,
            )
            Text(
                text = if (!enabled) "--" else if (isSolo) "SOLO" else if (!isAudible) "MUTE" else "${(gain * 100).toInt()}%",
                color = if (isSolo) MixDeckColors.AmberWarn else if (enabled && isAudible) accent else MixDeckColors.TextMuted,
                fontSize = 7.sp,
                fontFamily = FontFamily.Monospace,
            )
        }
    }
}
