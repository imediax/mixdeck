package com.mixdeck.dj.automix

import com.mixdeck.dj.audio.TempoSyncMath
import com.mixdeck.dj.model.AudioConstants
import com.mixdeck.dj.model.AutoMixPlan
import com.mixdeck.dj.model.AutoMixRecipe
import com.mixdeck.dj.model.AutoMixStylePreference
import com.mixdeck.dj.model.DeckState
import com.mixdeck.dj.model.HarmonicCompatibility
import com.mixdeck.dj.model.TrackStructureProfile
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong

object AutoMixPlanner {

    fun plan(
        outDeck: DeckState,
        inDeck: DeckState,
        outStructure: TrackStructureProfile,
        inStructure: TrackStructureProfile,
        stylePreference: AutoMixStylePreference = AutoMixStylePreference.AUTO,
        stemsEnabled: Boolean = true,
        mixOutBarOffset: Int = 0,
        forceStartFromFrame: Long? = null,
    ): AutoMixPlan {
        val outBaseBpm = sanitizeBpm(outDeck.beatGrid?.bpm ?: outDeck.track?.bpm)
        val outStartBpm = sanitizeBpm(outDeck.effectiveBpm.takeIf { it > 0.0 } ?: outBaseBpm)
        val inBaseBpm = sanitizeBpm(inDeck.beatGrid?.bpm ?: inDeck.track?.bpm)

        val syncRatio = TempoSyncMath.computeSyncRatio(outStartBpm, inBaseBpm) ?: 1.0
        val bpmGapPercent = abs(syncRatio - 1.0) * 100.0

        val harmonic = CamelotWheel.evaluate(
            outKey = outDeck.effectiveCamelotKey,
            inKey = inDeck.effectiveCamelotKey,
            allowPitchFix = inDeck.keyLock,
        )

        val recipe = selectRecipe(
            stylePreference = stylePreference,
            stemsEnabled = stemsEnabled,
            harmonicCompatibility = harmonic.compatibility,
            bpmGapPercent = bpmGapPercent,
        )

        val outBars = outStructure.bars
        val inBars = inStructure.bars
        val outTotalFrames = max(outDeck.totalFrames, outBars.lastOrNull()?.endFrame ?: 1L)
        val inTotalFrames = max(inDeck.totalFrames, inBars.lastOrNull()?.endFrame ?: 1L)
        val outDurationSec = outTotalFrames.toDouble() / AudioConstants.SAMPLE_RATE
        val inDurationSec = inTotalFrames.toDouble() / AudioConstants.SAMPLE_RATE

        val baseBars = when (recipe) {
            AutoMixRecipe.ECHO_OUT -> 4
            AutoMixRecipe.STEM_DRUM_BRIDGE -> 8
            AutoMixRecipe.STEM_BLEND, AutoMixRecipe.EQ_BASS_SWAP -> {
                if (outBars.size < 32 || inBars.size < 32 || outDurationSec < 90.0 || inDurationSec < 90.0) 8 else 16
            }
        }
        val transitionBars = min(baseBars, max(4, min(outBars.size, inBars.size))).coerceAtLeast(1)

        val baseOutBar = (outStructure.suggestedMixOutBar + mixOutBarOffset).coerceIn(0, outBars.lastIndex)
        val baseInBar = inStructure.suggestedMixInBar.coerceIn(0, inBars.lastIndex)

        val outStartBar: Int
        val inStartBar: Int

        if (forceStartFromFrame != null) {
            outStartBar = findNext4BarIndexAtOrAfter(outBars.map { it.startFrame }, forceStartFromFrame)
            inStartBar = baseInBar
        } else {
            val pair = pickLowestVocalOverlapPair(
                outStructure = outStructure,
                inStructure = inStructure,
                baseOutBar = baseOutBar,
                baseInBar = baseInBar,
                transitionBars = transitionBars,
            )
            outStartBar = pair.first
            inStartBar = pair.second
        }

        val outFramesPerBar = ((60.0 / outBaseBpm) * AudioConstants.SAMPLE_RATE * 4.0).coerceAtLeast(4096.0)
        val inFramesPerBar = ((60.0 / inBaseBpm) * AudioConstants.SAMPLE_RATE * 4.0).coerceAtLeast(4096.0)

        val outStartFrame = outBars[outStartBar].startFrame.coerceIn(0L, max(0L, outTotalFrames - 1L))
        val inStartFrame = inBars[inStartBar].startFrame.coerceIn(0L, max(0L, inTotalFrames - 1L))

        val rawOutEndFrame = outStartFrame + (transitionBars * outFramesPerBar).roundToLong()
        val outEndFrame = rawOutEndFrame.coerceIn(outStartFrame + 1L, outTotalFrames)

        val remainingOutBars = outBars.size - outStartBar
        val needLoopRescue = recipe != AutoMixRecipe.ECHO_OUT && remainingOutBars < transitionBars
        val loopBars = if (outBars.size < 6) 2 else 4
        val outLoopStartFrame: Long
        val outLoopEndFrame: Long
        if (needLoopRescue) {
            val desiredStartBar = (outBars.size - loopBars).coerceIn(outStartBar, outBars.lastIndex)
            val loopStartBar = if (outBars.size >= loopBars) desiredStartBar else outStartBar
            val maxLoopStart = max(0L, outTotalFrames - 1024L)
            outLoopStartFrame = outBars[loopStartBar].startFrame.coerceIn(0L, maxLoopStart)
            val desiredLoopEnd = outLoopStartFrame + (loopBars * outFramesPerBar).roundToLong()
            val minLoopEnd = min(outTotalFrames, outLoopStartFrame + 1024L)
            outLoopEndFrame = desiredLoopEnd.coerceIn(minLoopEnd, outTotalFrames)
        } else {
            outLoopStartFrame = 0L
            outLoopEndFrame = 0L
        }

        // Padded HTDemucs stem slice windows (+/- 2 bars)
        val outPad = (2.0 * outFramesPerBar).roundToLong()
        val inPad = (2.0 * inFramesPerBar).roundToLong()
        val inSpan = (transitionBars * inFramesPerBar).roundToLong()
        val outWindowStart = (outStartFrame - outPad).coerceIn(0L, outTotalFrames)
        val outWindowEnd = (max(outEndFrame, outLoopEndFrame) + outPad).coerceIn(outWindowStart + 1L, outTotalFrames)
        val inWindowStart = (inStartFrame - inPad).coerceIn(0L, inTotalFrames)
        val inWindowEnd = (inStartFrame + inSpan + inPad).coerceIn(inWindowStart + 1L, inTotalFrames)

        val dbDiff = (outStructure.bodyRmsDb - inStructure.bodyRmsDb).toDouble()
        val trimLinear = if (dbDiff.isFinite()) {
            10.0.pow(dbDiff / 20.0).toFloat().coerceIn(0.50f, 1.50f)
        } else 1.0f

        val targetEndBpm = if (recipe == AutoMixRecipe.ECHO_OUT) inBaseBpm else inBaseBpm
        val pitchSemiTones = if (recipe == AutoMixRecipe.ECHO_OUT) 0f else harmonic.recommendedPitchSemiTones

        val trimDb = if (trimLinear > 0f) (20.0 * ln(trimLinear.toDouble()) / ln(10.0)) else 0.0
        val trimSign = if (trimDb >= 0.0) "+" else ""
        val loopTag = if (needLoopRescue) " · Loop" else ""
        val pitchTag = if (abs(pitchSemiTones) >= 0.5f) {
            val s = if (pitchSemiTones > 0f) "+" else ""
            " ($s${pitchSemiTones.roundToInt()}st)"
        } else ""
        val keyPart = harmonic.label
        val bpmPart = if (abs(outStartBpm - targetEndBpm) < 0.2) {
            "${outStartBpm.roundToInt()} BPM"
        } else {
            "${outStartBpm.roundToInt()}→${targetEndBpm.roundToInt()} BPM"
        }
        val summary = "${outDeck.id.name} → ${inDeck.id.name} · ${transitionBars}b ${recipe.label}$loopTag · $bpmPart · $keyPart$pitchTag · $trimSign${"%.1f".format(trimDb)}dB"

        return AutoMixPlan(
            outDeckId = outDeck.id,
            inDeckId = inDeck.id,
            outStartFrame = outStartFrame,
            outEndFrame = outEndFrame,
            inStartFrame = inStartFrame,
            outWindowStartFrame = outWindowStart,
            outWindowEndFrame = outWindowEnd,
            inWindowStartFrame = inWindowStart,
            inWindowEndFrame = inWindowEnd,
            transitionBars = transitionBars,
            recipe = recipe,
            outStartBpm = outStartBpm,
            targetEndBpm = targetEndBpm,
            bpmGapPercent = bpmGapPercent,
            inPitchSemiTones = pitchSemiTones,
            inGainTrimLinear = trimLinear,
            outLoopRescue = needLoopRescue,
            outLoopStartFrame = outLoopStartFrame,
            outLoopEndFrame = outLoopEndFrame,
            harmonicStatus = harmonic.compatibility,
            summaryText = summary,
        )
    }

    fun resolveFallbackRecipe(plan: AutoMixPlan): AutoMixRecipe = when (plan.recipe) {
        AutoMixRecipe.STEM_BLEND -> AutoMixRecipe.EQ_BASS_SWAP
        AutoMixRecipe.STEM_DRUM_BRIDGE -> AutoMixRecipe.ECHO_OUT
        AutoMixRecipe.EQ_BASS_SWAP, AutoMixRecipe.ECHO_OUT -> plan.recipe
    }

    /**
     * Computes octave-folded target tempo ratio for the outgoing master deck so
     * half/double-time pairs (e.g., 70 -> 140 BPM) stay near 1.0x instead of clamping to 1.50x.
     */
    fun computeTargetOutRatio(
        outBaseBpm: Double,
        inBaseBpm: Double,
        outStartRatio: Float,
        recipe: AutoMixRecipe,
    ): Float {
        if (recipe == AutoMixRecipe.ECHO_OUT || outBaseBpm <= 20.0 || inBaseBpm <= 20.0) {
            return outStartRatio
        }
        return TempoSyncMath.computeSyncRatio(inBaseBpm, outBaseBpm)?.toFloat() ?: outStartRatio
    }

    private fun selectRecipe(
        stylePreference: AutoMixStylePreference,
        stemsEnabled: Boolean,
        harmonicCompatibility: HarmonicCompatibility,
        bpmGapPercent: Double,
    ): AutoMixRecipe = when (stylePreference) {
        AutoMixStylePreference.ECHO -> AutoMixRecipe.ECHO_OUT
        AutoMixStylePreference.EQ -> AutoMixRecipe.EQ_BASS_SWAP
        AutoMixStylePreference.STEM -> {
            if (harmonicCompatibility == HarmonicCompatibility.CLASH) AutoMixRecipe.STEM_DRUM_BRIDGE
            else AutoMixRecipe.STEM_BLEND
        }
        AutoMixStylePreference.AUTO -> when {
            bpmGapPercent > 14.0 -> AutoMixRecipe.ECHO_OUT
            stemsEnabled -> {
                if (harmonicCompatibility == HarmonicCompatibility.CLASH) AutoMixRecipe.STEM_DRUM_BRIDGE
                else AutoMixRecipe.STEM_BLEND
            }
            else -> {
                if (harmonicCompatibility == HarmonicCompatibility.CLASH) AutoMixRecipe.ECHO_OUT
                else AutoMixRecipe.EQ_BASS_SWAP
            }
        }
    }

    private fun findNext4BarIndexAtOrAfter(barStartFrames: List<Long>, targetFrame: Long): Int {
        if (barStartFrames.isEmpty()) return 0
        var bar = 0
        while (bar < barStartFrames.size) {
            if (barStartFrames[bar] >= targetFrame) return bar
            bar += 4
        }
        return barStartFrames.lastIndex
    }

    private fun pickLowestVocalOverlapPair(
        outStructure: TrackStructureProfile,
        inStructure: TrackStructureProfile,
        baseOutBar: Int,
        baseInBar: Int,
        transitionBars: Int,
    ): Pair<Int, Int> {
        val outMax = outStructure.bars.lastIndex
        val inMax = inStructure.bars.lastIndex
        val outCandidates = ArrayList<Int>()
        val inCandidates = ArrayList<Int>()
        for (d in intArrayOf(-8, -4, 0, 4, 8)) {
            val ob = (baseOutBar + d).coerceIn(0, outMax)
            if (ob !in outCandidates) outCandidates.add(ob)
            val ib = (baseInBar + d).coerceIn(0, inMax)
            if (ib !in inCandidates) inCandidates.add(ib)
        }

        var bestOut = baseOutBar
        var bestIn = baseInBar
        var bestCost = Float.POSITIVE_INFINITY
        for (ob in outCandidates) {
            for (ib in inCandidates) {
                var clash = 0f
                val evalBars = min(transitionBars, min(outStructure.bars.size - ob, inStructure.bars.size - ib)).coerceAtLeast(1)
                for (k in 0 until evalBars) {
                    clash += outStructure.bars[ob + k].vocalScore * inStructure.bars[ib + k].vocalScore
                }
                clash /= evalBars
                val distPenalty = 0.015f * (abs(ob - baseOutBar) + abs(ib - baseInBar))
                val cost = clash + distPenalty
                if (cost < bestCost) {
                    bestCost = cost
                    bestOut = ob
                    bestIn = ib
                }
            }
        }
        return bestOut to bestIn
    }

    private fun sanitizeBpm(bpm: Double?): Double =
        if (bpm != null && bpm.isFinite() && bpm > 20.0) bpm else 120.0
}
