package com.mixdeck.dj.automix

import com.mixdeck.dj.model.AudioConstants
import com.mixdeck.dj.model.AutoMixRecipe
import com.mixdeck.dj.model.BarProfile
import com.mixdeck.dj.model.BeatGrid
import com.mixdeck.dj.model.DeckId
import com.mixdeck.dj.model.DeckState
import com.mixdeck.dj.model.HarmonicCompatibility
import com.mixdeck.dj.model.TrackMetadata
import com.mixdeck.dj.model.TrackSection
import com.mixdeck.dj.model.TrackStructureProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToLong

class AutoMixPlannerTest {
    @Test
    fun picksStemBlendForCompatibleKeysAndSmoothTempoRampForMediumBpmGap() {
        val plan = AutoMixPlanner.plan(
            outDeck = fakeDeck(DeckId.A, bpm = 118.0, key = "8A", bars = 64),
            inDeck = fakeDeck(DeckId.B, bpm = 128.0, key = "9A", bars = 64),
            outStructure = fakeStructure("a", bpm = 118.0, bars = 64, bodyDb = -10f, mixOutBar = 44),
            inStructure = fakeStructure("b", bpm = 128.0, bars = 64, bodyDb = -12f, mixInBar = 4),
            stemsEnabled = true,
        )
        assertEquals(AutoMixRecipe.STEM_BLEND, plan.recipe)
        assertEquals(16, plan.transitionBars)
        assertEquals(0f, plan.inPitchSemiTones, 0.001f)
        assertTrue("Incoming quieter (-12 vs -10 dB) needs >1.0 trim, got ${plan.inGainTrimLinear}", plan.inGainTrimLinear in 1.20f..1.30f)
        assertEquals(118.0, plan.outStartBpm, 0.05)
        assertEquals(128.0, plan.targetEndBpm, 0.05)
        assertFalse(plan.outLoopRescue)
    }

    @Test
    fun picksStemDrumBridgeOnKeyClashAndEchoOutOnHugeBpmGapOrNoStems() {
        val clashStems = AutoMixPlanner.plan(
            outDeck = fakeDeck(DeckId.A, bpm = 124.0, key = "8A", bars = 64),
            inDeck = fakeDeck(DeckId.B, bpm = 126.0, key = "2B", bars = 64),
            outStructure = fakeStructure("a", 124.0, 64, -10f, mixOutBar = 48),
            inStructure = fakeStructure("b", 126.0, 64, -10f, mixInBar = 0),
            stemsEnabled = true,
        )
        assertEquals(AutoMixRecipe.STEM_DRUM_BRIDGE, clashStems.recipe)
        assertEquals(8, clashStems.transitionBars)

        val hugeGap = AutoMixPlanner.plan(
            outDeck = fakeDeck(DeckId.A, bpm = 92.0, key = "8A", bars = 64),
            inDeck = fakeDeck(DeckId.B, bpm = 128.0, key = "8A", bars = 64),
            outStructure = fakeStructure("a", 92.0, 64, -10f, mixOutBar = 52),
            inStructure = fakeStructure("b", 128.0, 64, -10f, mixInBar = 0),
            stemsEnabled = true,
        )
        assertEquals(AutoMixRecipe.ECHO_OUT, hugeGap.recipe)
        assertEquals(4, hugeGap.transitionBars)

        val noStemsCompatible = AutoMixPlanner.plan(
            outDeck = fakeDeck(DeckId.A, bpm = 122.0, key = "8A", bars = 64),
            inDeck = fakeDeck(DeckId.B, bpm = 124.0, key = "8A", bars = 64),
            outStructure = fakeStructure("a", 122.0, 64, -10f, mixOutBar = 44),
            inStructure = fakeStructure("b", 124.0, 64, -10f, mixInBar = 0),
            stemsEnabled = false,
        )
        assertEquals(AutoMixRecipe.EQ_BASS_SWAP, noStemsCompatible.recipe)
    }

    @Test
    fun enablesAutoLoopRescueOnShortOutroAndLateArmSnap() {
        val shortPlan = AutoMixPlanner.plan(
            outDeck = fakeDeck(DeckId.A, bpm = 120.0, key = "8A", bars = 12),
            inDeck = fakeDeck(DeckId.B, bpm = 124.0, key = "8A", bars = 12),
            outStructure = fakeStructure("a", 120.0, 12, -10f, mixOutBar = 8),
            inStructure = fakeStructure("b", 124.0, 12, -10f, mixInBar = 0),
            stemsEnabled = false,
        )
        assertEquals(8, shortPlan.transitionBars)
        assertTrue(shortPlan.outLoopRescue)
        assertTrue(shortPlan.outLoopEndFrame > shortPlan.outLoopStartFrame)
        assertTrue(shortPlan.outEndFrame <= shortPlan.outWindowEndFrame)

        val lateFrame = fakeStructure("a", 120.0, 32, -10f, mixOutBar = 20).bars[26].startFrame + 1000L
        val latePlan = AutoMixPlanner.plan(
            outDeck = fakeDeck(DeckId.A, bpm = 120.0, key = "8A", bars = 32),
            inDeck = fakeDeck(DeckId.B, bpm = 120.0, key = "8A", bars = 32),
            outStructure = fakeStructure("a", 120.0, 32, -10f, mixOutBar = 20),
            inStructure = fakeStructure("b", 120.0, 32, -10f, mixInBar = 0),
            stemsEnabled = false,
            forceStartFromFrame = lateFrame,
        )
        assertTrue(latePlan.outStartFrame >= lateFrame)
        assertTrue(latePlan.outLoopRescue)
    }

    @Test
    fun minimizesVocalOverlapAndUsesEffectiveShiftedKeyOnChainedMix() {
        val outStruct = fakeStructure("a", 120.0, 64, -10f, mixOutBar = 44, vocalBars = 44..47)
        val inStruct = fakeStructure("b", 120.0, 64, -10f, mixInBar = 0, vocalBars = 0..3)
        val plan = AutoMixPlanner.plan(
            outDeck = fakeDeck(DeckId.A, bpm = 120.0, key = "8A", bars = 64),
            inDeck = fakeDeck(DeckId.B, bpm = 120.0, key = "8A", bars = 64),
            outStructure = outStruct,
            inStructure = inStruct,
            stemsEnabled = true,
        )
        assertTrue(
            "Planner should avoid aligning bar 44 directly onto bar 0 vocals",
            plan.outStartFrame != outStruct.bars[44].startFrame || plan.inStartFrame != inStruct.bars[0].startFrame,
        )

        val chained = AutoMixPlanner.plan(
            outDeck = fakeDeck(DeckId.B, bpm = 120.0, key = "3A", bars = 64, pitchSemiTones = -1f),
            inDeck = fakeDeck(DeckId.A, bpm = 120.0, key = "8A", bars = 64),
            outStructure = fakeStructure("b", 120.0, 64, -10f, mixOutBar = 44),
            inStructure = fakeStructure("a", 120.0, 64, -10f, mixInBar = 0),
            stemsEnabled = true,
        )
        assertEquals(HarmonicCompatibility.PERFECT, chained.harmonicStatus)
        assertEquals(0f, chained.inPitchSemiTones, 0.001f)
    }

    @Test
    fun handlesNullBpmAndNullKeyWithoutNaN() {
        val plan = AutoMixPlanner.plan(
            outDeck = fakeDeck(DeckId.A, bpm = 0.0, key = null, bars = 16),
            inDeck = fakeDeck(DeckId.B, bpm = 0.0, key = null, bars = 16),
            outStructure = fakeStructure("a", 120.0, 16, -10f, mixOutBar = 8),
            inStructure = fakeStructure("b", 120.0, 16, -10f, mixInBar = 0),
            stemsEnabled = false,
        )
        assertTrue(plan.outStartBpm.isFinite() && plan.outStartBpm > 0.0)
        assertTrue(plan.targetEndBpm.isFinite() && plan.targetEndBpm > 0.0)
        assertTrue(plan.inGainTrimLinear.isFinite() && plan.inGainTrimLinear in 0.50f..1.50f)
        assertEquals(HarmonicCompatibility.CLASH, plan.harmonicStatus)
        assertEquals(0f, plan.inPitchSemiTones, 0.001f)
    }

    @Test
    fun computeTargetOutRatioUsesOctaveFoldingForHalfDoubleTime() {
        val ratio = AutoMixPlanner.computeTargetOutRatio(
            outBaseBpm = 70.0,
            inBaseBpm = 140.0,
            outStartRatio = 1.0f,
            recipe = AutoMixRecipe.STEM_BLEND,
        )
        assertEquals(1.0f, ratio, 0.001f)

        val echoRatio = AutoMixPlanner.computeTargetOutRatio(
            outBaseBpm = 118.0,
            inBaseBpm = 128.0,
            outStartRatio = 1.02f,
            recipe = AutoMixRecipe.ECHO_OUT,
        )
        assertEquals(1.02f, echoRatio, 0.001f)
    }

    @Test
    fun lateArmInsideFinal1023FramesDoesNotThrow() {
        val deck = fakeDeck(DeckId.A, 120.0, "8A", 16)
        val struct = fakeStructure("a", 120.0, 16, -10f, mixOutBar = 8)
        val veryLateFrame = deck.totalFrames - 100L // inside final 1023 frames
        val plan = AutoMixPlanner.plan(
            outDeck = deck,
            inDeck = fakeDeck(DeckId.B, 120.0, "8A", 16),
            outStructure = struct,
            inStructure = fakeStructure("b", 120.0, 16, -10f, mixInBar = 0),
            stemsEnabled = false,
            forceStartFromFrame = veryLateFrame,
        )
        assertTrue(plan.outStartFrame in 0L until deck.totalFrames)
        assertTrue(plan.outLoopEndFrame <= deck.totalFrames)
        assertTrue(plan.outLoopEndFrame >= plan.outLoopStartFrame)
    }

    companion object {
        fun fakeDeck(
            id: DeckId,
            bpm: Double,
            key: String?,
            bars: Int,
            pitchSemiTones: Float = 0f,
            keyLock: Boolean = true,
        ): DeckState {
            val safeBpm = if (bpm > 0.0) bpm else 120.0
            val framesPerBar = ((60.0 / safeBpm) * AudioConstants.SAMPLE_RATE * 4.0).roundToLong()
            val totalFrames = bars * framesPerBar
            return DeckState(
                id = id,
                track = TrackMetadata(
                    uriString = "content://test/${id.name}",
                    trackHash = "hash_${id.name}",
                    title = "Track ${id.name}",
                    artist = "Artist",
                    durationMs = (totalFrames * 1000L) / AudioConstants.SAMPLE_RATE,
                    fileSizeBytes = totalFrames * 4L,
                    lastModifiedMs = 0L,
                    folderUri = "content://folder",
                    bpm = if (bpm > 0.0) bpm else null,
                    camelotKey = key,
                ),
                totalFrames = totalFrames,
                beatGrid = if (bpm > 0.0) BeatGrid(bpm, 0L) else null,
                effectiveBpm = bpm,
                keyLock = keyLock,
                pitchSemiTones = pitchSemiTones,
            )
        }

        fun fakeStructure(
            hash: String,
            bpm: Double,
            bars: Int,
            bodyDb: Float,
            mixInBar: Int = 0,
            mixOutBar: Int = (bars - 16).coerceAtLeast(0),
            vocalBars: IntRange = IntRange.EMPTY,
        ): TrackStructureProfile {
            val framesPerBar = ((60.0 / bpm) * AudioConstants.SAMPLE_RATE * 4.0).roundToLong()
            val list = (0 until bars).map { b ->
                BarProfile(
                    barIndex = b,
                    startFrame = b * framesPerBar,
                    endFrame = (b + 1) * framesPerBar,
                    rmsDb = bodyDb,
                    bassEnergy = 0.5f,
                    midEnergy = 0.3f,
                    highEnergy = 0.2f,
                    vocalScore = if (b in vocalBars) 0.9f else 0.1f,
                    novelty = 0.1f,
                    section = if (b < bars / 4) TrackSection.INTRO else if (b >= bars * 3 / 4) TrackSection.OUTRO else TrackSection.MAIN,
                )
            }
            return TrackStructureProfile(
                trackHash = hash,
                gridSignature = "${(bpm * 100).roundToLong()}:0:${bars * framesPerBar}",
                bodyRmsDb = bodyDb,
                suggestedMixInBar = mixInBar,
                suggestedMixOutBar = mixOutBar,
                bars = list,
            )
        }
    }
}
