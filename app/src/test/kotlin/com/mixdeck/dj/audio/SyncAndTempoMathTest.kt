package com.mixdeck.dj.audio

import com.mixdeck.dj.model.PitchRange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class SyncAndTempoMathTest {

    @Test
    fun tempoSliderMapsAllPitchRanges() {
        assertEquals(1.0, TempoSyncMath.sliderToRatio(0f, PitchRange.R8), 1e-6)
        assertEquals(1.08, TempoSyncMath.sliderToRatio(1f, PitchRange.R8), 1e-6)
        assertEquals(0.92, TempoSyncMath.sliderToRatio(-1f, PitchRange.R8), 1e-6)

        assertEquals(1.16, TempoSyncMath.sliderToRatio(1f, PitchRange.R16), 1e-6)
        assertEquals(0.84, TempoSyncMath.sliderToRatio(-1f, PitchRange.R16), 1e-6)

        assertEquals(1.50, TempoSyncMath.sliderToRatio(1f, PitchRange.R50), 1e-6)
        assertEquals(0.50, TempoSyncMath.sliderToRatio(-1f, PitchRange.R50), 1e-6)

        assertEquals(0.5f, TempoSyncMath.ratioToSlider(1.04, PitchRange.R8), 1e-4f)
    }

    @Test
    fun octaveFoldingHandlesHalfAndDoubleTimeBpm() {
        // 140 BPM master -> 70 BPM slave folds to 1.0x (not 2.0x)
        val r1 = TempoSyncMath.computeSyncRatio(140.0, 70.0)
        assertNotNull(r1)
        assertEquals(1.0, r1!!, 1e-6)

        // 72 BPM master -> 140 BPM slave folds to 144/140 = 1.02857x
        val r2 = TempoSyncMath.computeSyncRatio(72.0, 140.0)
        assertNotNull(r2)
        assertEquals(144.0 / 140.0, r2!!, 1e-5)

        // 118 BPM -> 128 BPM matches directly
        val r3 = TempoSyncMath.computeSyncRatio(118.0, 128.0)
        assertNotNull(r3)
        assertEquals(118.0 / 128.0, r3!!, 1e-5)
    }

    @Test
    fun syncRatioClampsExtremeAndRejectsZeroBpm() {
        assertNull(TempoSyncMath.computeSyncRatio(0.0, 128.0))
        assertNull(TempoSyncMath.computeSyncRatio(128.0, 0.0))
        assertNull(TempoSyncMath.computeSyncRatio(Double.NaN, 128.0))

        // Extreme non-octave ratio clamps cleanly within [0.5, 1.5]
        val clamped = TempoSyncMath.computeSyncRatio(100.0, 135.0)
        assertNotNull(clamped)
        assertEquals(1.0, clamped!!.coerceIn(0.5, 1.5) / clamped, 1e-9)
    }

    @Test
    fun beatPhaseErrorAndBarAlignment() {
        val sr = 44100
        val bpm = 120.0 // 22050 frames/beat
        val fpb = 22050L

        // Master at beat 0.25, slave at beat 0.0 -> error = +0.25 (slave behind)
        val err = TempoSyncMath.computeBeatPhaseError(
            masterFrame = fpb / 4,
            masterBaseBpm = bpm,
            masterDownbeatFrame = 0L,
            slaveFrame = 0L,
            slaveBaseBpm = bpm,
            slaveDownbeatFrame = 0L,
            sampleRate = sr,
        )
        assertEquals(0.25, err, 1e-3)

        // Align to nearest beat
        val aligned = TempoSyncMath.computePhaseAlignedFrame(
            masterFrame = fpb * 10 + fpb / 4,
            masterBaseBpm = bpm,
            masterDownbeatFrame = 0L,
            slaveFrame = fpb * 4,
            slaveBaseBpm = bpm,
            slaveDownbeatFrame = 0L,
            slaveTotalFrames = sr * 60L,
            alignToBar = false,
            sampleRate = sr,
        )
        assertEquals(fpb * 4 + fpb / 4, aligned)
    }
}
