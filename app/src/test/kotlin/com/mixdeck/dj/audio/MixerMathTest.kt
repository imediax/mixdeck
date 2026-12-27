package com.mixdeck.dj.audio

import com.mixdeck.dj.model.CrossfaderCurve
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class MixerMathTest {

    @Test
    fun crossfaderCurvesMatchSpec() {
        // Smooth constant-power: midpoint ~0.7071, sum of squares = 1.0
        val (sa, sb) = TempoSyncMath.crossfaderGains(0.5f, CrossfaderCurve.SMOOTH)
        assertEquals(1.0f, sa * sa + sb * sb, 1e-4f)
        assertEquals(0.7071f, sa, 1e-3f)

        // Linear midpoint = 0.5 / 0.5
        val (la, lb) = TempoSyncMath.crossfaderGains(0.5f, CrossfaderCurve.LINEAR)
        assertEquals(0.5f, la, 1e-5f)
        assertEquals(0.5f, lb, 1e-5f)

        // Sharp scratch cut: both full volume in center plateau
        val (ca, cb) = TempoSyncMath.crossfaderGains(0.5f, CrossfaderCurve.SHARP_CUT)
        assertEquals(1.0f, ca, 1e-5f)
        assertEquals(1.0f, cb, 1e-5f)
        val (caEnd, cbEnd) = TempoSyncMath.crossfaderGains(1.0f, CrossfaderCurve.SHARP_CUT)
        assertEquals(0.0f, caEnd, 1e-5f)
        assertEquals(1.0f, cbEnd, 1e-5f)
    }

    @Test
    fun eqKnobFullKillAndUnityBoost() {
        assertEquals(0.0f, TempoSyncMath.eqKnobToLinearGain(0.0f, false), 1e-6f)
        assertEquals(0.0f, TempoSyncMath.eqKnobToLinearGain(0.8f, true), 1e-6f)
        assertEquals(1.0f, TempoSyncMath.eqKnobToLinearGain(0.5f, false), 1e-6f)
        assertEquals(2.0f, TempoSyncMath.eqKnobToLinearGain(1.0f, false), 1e-6f)
    }

    @Test
    fun beatLoopLengthsAt120Bpm() {
        // At 120 BPM (44100 Hz), 1 beat = 22050 frames, 1 bar (4 beats) = 88200 frames
        assertEquals(22050L, TempoSyncMath.computeLoopEndFrame(0L, 120.0, 0.25f))
        assertEquals(44100L, TempoSyncMath.computeLoopEndFrame(0L, 120.0, 0.5f))
        assertEquals(88200L, TempoSyncMath.computeLoopEndFrame(0L, 120.0, 1f))
        assertEquals(705600L, TempoSyncMath.computeLoopEndFrame(0L, 120.0, 8f))
        assertTrue(abs(TempoSyncMath.computeLoopEndFrame(1000L, 120.0, 2f) - 177400L) <= 1L)
    }
}
