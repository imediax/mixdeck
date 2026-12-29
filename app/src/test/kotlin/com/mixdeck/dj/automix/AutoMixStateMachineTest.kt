package com.mixdeck.dj.automix

import com.mixdeck.dj.model.AutoMixRecipe
import com.mixdeck.dj.model.DeckId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoMixStateMachineTest {
    @Test
    fun selectsDirectionFromPlayingDeckOrDefaultsAToB() {
        assertEquals(DeckId.A, AutoMixController.selectOutgoingDeck(aPlaying = true, bPlaying = false))
        assertEquals(DeckId.B, AutoMixController.selectOutgoingDeck(aPlaying = false, bPlaying = true))
        assertEquals(DeckId.A, AutoMixController.selectOutgoingDeck(aPlaying = false, bPlaying = false))
        assertEquals(DeckId.A, AutoMixController.selectOutgoingDeck(aPlaying = true, bPlaying = true))
    }

    @Test
    fun stemSnapshotRestoresOnlyManualFullTrackStems() {
        val snap = AutoMixController.ManualStemSnapshot(
            deckId = DeckId.A,
            hadManualStems = true,
            gains = listOf(1f, 0.5f, 1f, 0.8f),
            muted = listOf(false, true, false, false),
            soloed = listOf(false, false, false, false),
        )
        assertTrue(snap.shouldRestoreOnCancel)
        val noManual = snap.copy(hadManualStems = false)
        assertFalse(noManual.shouldRestoreOnCancel)
    }

    @Test
    fun resolveFallbackRecipeNeverLeavesStemRecipeWhenUnprepared() {
        val stemPlan = AutoMixPlanner.plan(
            outDeck = AutoMixPlannerTest.fakeDeck(DeckId.A, 122.0, "8A", 64),
            inDeck = AutoMixPlannerTest.fakeDeck(DeckId.B, 124.0, "8A", 64),
            outStructure = AutoMixPlannerTest.fakeStructure("a", 122.0, 64, -10f, mixOutBar = 44),
            inStructure = AutoMixPlannerTest.fakeStructure("b", 124.0, 64, -10f, mixInBar = 0),
            stemsEnabled = true,
        )
        assertEquals(AutoMixRecipe.EQ_BASS_SWAP, AutoMixPlanner.resolveFallbackRecipe(stemPlan))
    }

    @Test
    fun echoTelemetryClearsStuckEnabledStateWhenWetDropsToZero() {
        val prev = com.mixdeck.dj.model.FxSlotState(
            type = com.mixdeck.dj.model.FxType.ECHO,
            enabled = true,
            yWetDry = 0.5f,
        )
        val cleared = com.mixdeck.dj.audio.DjEngineController.applyAutoMixEchoTelemetry(prev, echoWet = 0f)
        assertFalse(cleared.enabled)
        assertEquals(0f, cleared.yWetDry, 0.001f)

        val active = com.mixdeck.dj.audio.DjEngineController.applyAutoMixEchoTelemetry(prev, echoWet = 0.42f)
        assertTrue(active.enabled)
        assertEquals(0.42f, active.yWetDry, 0.001f)
    }

    @Test
    fun runningPitchMirrorSetsZeroForEchoOutAndPlanShiftOtherwise() {
        val base = AutoMixPlanner.plan(
            outDeck = AutoMixPlannerTest.fakeDeck(DeckId.A, 122.0, "8A", 64),
            inDeck = AutoMixPlannerTest.fakeDeck(DeckId.B, 122.0, "3A", 64),
            outStructure = AutoMixPlannerTest.fakeStructure("a", 122.0, 64, -10f, mixOutBar = 44),
            inStructure = AutoMixPlannerTest.fakeStructure("b", 122.0, 64, -10f, mixInBar = 0),
            stemsEnabled = false,
        )
        assertEquals(-1f, AutoMixController.effectiveInPitchSemiTones(base), 0.001f)
        val echoPlan = base.copy(recipe = AutoMixRecipe.ECHO_OUT, inPitchSemiTones = -1f)
        assertEquals(0f, AutoMixController.effectiveInPitchSemiTones(echoPlan), 0.001f)
    }
}
