package com.mixdeck.dj.model

import androidx.compose.runtime.Immutable

enum class TrackSection {
    INTRO,
    BUILD,
    MAIN,
    BREAKDOWN,
    OUTRO,
}

@Immutable
data class BarProfile(
    val barIndex: Int,
    val startFrame: Long,
    val endFrame: Long,
    val rmsDb: Float,
    val bassEnergy: Float,
    val midEnergy: Float,
    val highEnergy: Float,
    val vocalScore: Float,
    val novelty: Float,
    val section: TrackSection,
)

@Immutable
data class TrackStructureProfile(
    val trackHash: String,
    val gridSignature: String,
    val bodyRmsDb: Float,
    val suggestedMixInBar: Int,
    val suggestedMixOutBar: Int,
    val bars: List<BarProfile>,
)

enum class HarmonicCompatibility {
    PERFECT,
    GOOD,
    PITCH_FIXABLE,
    CLASH,
}

@Immutable
data class HarmonicMatch(
    val compatibility: HarmonicCompatibility,
    val recommendedPitchSemiTones: Float,
    val label: String,
)

enum class AutoMixRecipe(val id: Int, val label: String) {
    EQ_BASS_SWAP(0, "EQ Bass Swap"),
    STEM_BLEND(1, "Stem Blend"),
    STEM_DRUM_BRIDGE(2, "Stem Bridge"),
    ECHO_OUT(3, "Echo Out"),
}

enum class AutoMixStylePreference(val label: String) {
    AUTO("Auto"),
    STEM("Stem"),
    EQ("EQ"),
    ECHO("Echo"),
}

enum class AutoMixPhase(val engineId: Int) {
    IDLE(0),
    PLANNING(-1),
    PREVIEW(-2),
    PREPARING_STEMS(-3),
    ARMED(1),
    RUNNING(2),
    COMPLETED(3),
}

@Immutable
data class AutoMixPlan(
    val outDeckId: DeckId,
    val inDeckId: DeckId,
    val outStartFrame: Long,
    val outEndFrame: Long,
    val inStartFrame: Long,
    val outWindowStartFrame: Long,
    val outWindowEndFrame: Long,
    val inWindowStartFrame: Long,
    val inWindowEndFrame: Long,
    val transitionBars: Int,
    val recipe: AutoMixRecipe,
    val outStartBpm: Double,
    val targetEndBpm: Double,
    val bpmGapPercent: Double,
    val inPitchSemiTones: Float,
    val inGainTrimLinear: Float,
    val outLoopRescue: Boolean,
    val outLoopStartFrame: Long,
    val outLoopEndFrame: Long,
    val harmonicStatus: HarmonicCompatibility,
    val summaryText: String,
)

@Immutable
data class AutoMixUiState(
    val visible: Boolean = false,
    val phase: AutoMixPhase = AutoMixPhase.IDLE,
    val plan: AutoMixPlan? = null,
    val stylePreference: AutoMixStylePreference = AutoMixStylePreference.AUTO,
    val stemsEnabled: Boolean = true,
    val mixOutBarOffset: Int = 0,
    val prepProgress: Float = 0f,
    val prepStatus: String = "",
    val mixProgress: Float = 0f,
    val error: String? = null,
)
