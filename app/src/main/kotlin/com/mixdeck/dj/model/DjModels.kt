package com.mixdeck.dj.model

import androidx.compose.runtime.Immutable
import com.mixdeck.dj.automix.CamelotWheel
import kotlin.math.roundToInt

object AudioConstants {
    const val SAMPLE_RATE = 44100
    const val CHANNELS = 2
    const val BYTES_PER_SAMPLE = 2
    const val BYTES_PER_FRAME = CHANNELS * BYTES_PER_SAMPLE
}

enum class DeckId(val index: Int) {
    A(0),
    B(1);

    fun opposite(): DeckId = if (this == A) B else A
}

/**
 * Exact output index order matching StemSplitio/htdemucs-onnx:
 * [0 = drums, 1 = bass, 2 = other, 3 = vocals]
 */
enum class StemId(val index: Int, val label: String, val shortLabel: String) {
    DRUMS(0, "Drums", "DRM"),
    BASS(1, "Bass", "BAS"),
    OTHER(2, "Other", "OTH"),
    VOCALS(3, "Vocals", "VOC"),
}

enum class SyncMode(val id: Int) {
    BPM(0),
    GRID(1),
}

enum class CrossfaderCurve(val id: Int, val label: String) {
    SMOOTH(0, "Smooth"),
    LINEAR(1, "Linear"),
    SHARP_CUT(2, "Cut"),
}

enum class FxType(val id: Int, val label: String) {
    NONE(0, "Off"),
    ECHO(1, "Echo"),
    FLANGER(2, "Flanger"),
    REVERB(3, "Reverb"),
    BEAT_ROLL(4, "Roll"),
}

enum class PitchRange(val percent: Float, val label: String) {
    R8(0.08f, "±8%"),
    R16(0.16f, "±16%"),
    R50(0.50f, "±50%"),
}

enum class RecordingFormat(val extension: String, val mimeType: String, val label: String) {
    WAV("wav", "audio/wav", "WAV"),
    AAC("m4a", "audio/mp4", "AAC"),
}

enum class TrackSortOrder(val label: String) {
    TITLE("Title"),
    BPM("BPM"),
    KEY("Key"),
    DATE_ADDED("Date"),
}

@Immutable
data class BeatGrid(
    val bpm: Double,
    val downbeatFrame: Long,
    val isUserEdited: Boolean = false,
)

@Immutable
data class HotCue(
    val slot: Int,
    val framePosition: Long,
    val colorArgb: Long,
) {
    companion object {
        val SLOT_COLORS = longArrayOf(
            0xFFFF3B5C, // Cue 1: Neon Red
            0xFF00E5FF, // Cue 2: Cyan
            0xFF00E676, // Cue 3: Neon Green
            0xFFFF9100, // Cue 4: Amber
        )
    }
}

@Immutable
data class LoopState(
    val active: Boolean = false,
    val bars: Float = 1f,
    val startFrame: Long = 0L,
    val endFrame: Long = 0L,
)

@Immutable
class WaveformPeaks(
    val trackHash: String,
    val peaksPerSecond: Int,
    val frameCount: Long,
    val bass: ByteArray,
    val mid: ByteArray,
    val high: ByteArray,
) {
    val peakCount: Int get() = bass.size

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is WaveformPeaks) return false
        return trackHash == other.trackHash &&
            peaksPerSecond == other.peaksPerSecond &&
            frameCount == other.frameCount &&
            bass.size == other.bass.size
    }

    override fun hashCode(): Int {
        var result = trackHash.hashCode()
        result = 31 * result + peaksPerSecond
        result = 31 * result + frameCount.hashCode()
        result = 31 * result + bass.size
        return result
    }
}

@Immutable
data class TrackMetadata(
    val uriString: String,
    val trackHash: String,
    val title: String,
    val artist: String,
    val durationMs: Long,
    val fileSizeBytes: Long,
    val lastModifiedMs: Long,
    val folderUri: String,
    val bpm: Double? = null,
    val downbeatFrame: Long = 0L,
    val isUserEditedGrid: Boolean = false,
    val camelotKey: String? = null,
    val musicalKey: String? = null,
    val hasStemsCached: Boolean = false,
    val pcmCachePath: String? = null,
    val peaksFilePath: String? = null,
)

@Immutable
sealed interface StemSeparationState {
    data object Idle : StemSeparationState
    data class Running(val progress: Float, val currentChunk: Int, val totalChunks: Int) : StemSeparationState
    data object Ready : StemSeparationState
    data class Failed(val message: String) : StemSeparationState
}

@Immutable
data class StemMixState(
    val stemsAvailable: Boolean = false,
    val active: Boolean = false,
    val gains: List<Float> = listOf(1f, 1f, 1f, 1f),
    val muted: List<Boolean> = listOf(false, false, false, false),
    val soloed: List<Boolean> = listOf(false, false, false, false),
    val separationState: StemSeparationState = StemSeparationState.Idle,
) {
    fun isEffectivelyMuted(stemId: StemId): Boolean {
        val anySolo = soloed.any { it }
        return if (anySolo) !soloed[stemId.index] else muted[stemId.index]
    }
}

@Immutable
data class FxSlotState(
    val type: FxType = FxType.NONE,
    val enabled: Boolean = false,
    val latch: Boolean = false,
    val xParam: Float = 0.5f,
    val yWetDry: Float = 0.0f,
    val beatDivision: Float = 0.5f,
    val targetMaster: Boolean = false,
)

@Immutable
data class DeckState(
    val id: DeckId,
    val track: TrackMetadata? = null,
    val isLoading: Boolean = false,
    val isAnalyzing: Boolean = false,
    val loadError: String? = null,
    val isPlaying: Boolean = false,
    val playheadFrame: Long = 0L,
    val totalFrames: Long = 0L,
    val cueFrame: Long = 0L,
    val tempoSlider: Float = 0f,
    val pitchRange: PitchRange = PitchRange.R8,
    val keyLock: Boolean = true,
    val effectiveBpm: Double = 0.0,
    val effectiveRatio: Float = 1.0f,
    val beatGrid: BeatGrid? = null,
    val beatPhase: Float = 0f,
    val barBeatIndex: Int = 0,
    val isMaster: Boolean = false,
    val isSynced: Boolean = false,
    val eqLow: Float = 0.5f,
    val eqMid: Float = 0.5f,
    val eqHigh: Float = 0.5f,
    val eqLowKill: Boolean = false,
    val eqMidKill: Boolean = false,
    val eqHighKill: Boolean = false,
    val filterValue: Float = 0.5f,
    val channelVolume: Float = 0.85f,
    val vuLeft: Float = 0f,
    val vuRight: Float = 0f,
    val hotCues: List<HotCue?> = List(4) { null },
    val loop: LoopState = LoopState(),
    val fx: FxSlotState = FxSlotState(),
    val stems: StemMixState = StemMixState(),
    val waveform: WaveformPeaks? = null,
    val pitchSemiTones: Float = 0f,
    val autoGainTrim: Float = 1f,
) {
    val effectiveCamelotKey: String?
        get() = CamelotWheel.shiftBySemitones(track?.camelotKey, pitchSemiTones.roundToInt())
}

@Immutable
data class MixerState(
    val crossfader: Float = 0.5f,
    val crossfaderCurve: CrossfaderCurve = CrossfaderCurve.SMOOTH,
    val syncMode: SyncMode = SyncMode.GRID,
    val masterVuLeft: Float = 0f,
    val masterVuRight: Float = 0f,
)

@Immutable
data class RecordingState(
    val isRecording: Boolean = false,
    val format: RecordingFormat = RecordingFormat.WAV,
    val elapsedMs: Long = 0L,
    val lastSavedPath: String? = null,
    val error: String? = null,
)

@Immutable
data class DjSessionState(
    val deckA: DeckState = DeckState(DeckId.A, isMaster = true),
    val deckB: DeckState = DeckState(DeckId.B),
    val mixer: MixerState = MixerState(),
    val recording: RecordingState = RecordingState(),
    val autoMix: AutoMixUiState = AutoMixUiState(),
    val statusMessage: String? = null,
) {
    fun deck(id: DeckId): DeckState = if (id == DeckId.A) deckA else deckB
}

@Immutable
data class FolderRoot(
    val uriString: String,
    val displayName: String,
    val addedAtMs: Long,
)

@Immutable
data class BrowserFolderItem(
    val uriString: String,
    val name: String,
)

@Immutable
data class FolderAnalysisProgress(
    val isRunning: Boolean = false,
    val completed: Int = 0,
    val total: Int = 0,
    val currentTitle: String = "",
)

@Immutable
sealed interface StemModelState {
    data object Missing : StemModelState
    data class Downloading(val bytesRead: Long, val totalBytes: Long, val progress: Float) : StemModelState
    data object Verifying : StemModelState
    data class Ready(val path: String, val sizeBytes: Long, val isCustomImport: Boolean) : StemModelState
    data class Error(val message: String) : StemModelState
}
