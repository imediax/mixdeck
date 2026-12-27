package com.mixdeck.dj.audio

import com.mixdeck.dj.model.CrossfaderCurve
import com.mixdeck.dj.model.PitchRange
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Pure Kotlin DSP / Sync / Mixer math shared across UI, Controller, and unit tests.
 */
object TempoSyncMath {
    const val MIN_RATIO = 0.50
    const val MAX_RATIO = 1.50

    fun sliderToRatio(sliderNormalized: Float, pitchRange: PitchRange): Double {
        val clamped = sliderNormalized.coerceIn(-1f, 1f).toDouble()
        return (1.0 + clamped * pitchRange.percent.toDouble()).coerceIn(MIN_RATIO, MAX_RATIO)
    }

    fun ratioToSlider(ratio: Double, pitchRange: PitchRange): Float {
        val range = pitchRange.percent.toDouble()
        if (range <= 0.0) return 0f
        return ((ratio - 1.0) / range).toFloat().coerceIn(-1f, 1f)
    }

    fun effectiveBpm(baseBpm: Double, ratio: Double): Double {
        if (baseBpm <= 0.0) return 0.0
        return baseBpm * ratio
    }

    /**
     * Computes BPM-sync tempo ratio from master effective BPM to slave base BPM,
     * applying smart half/double-time octave folding ({0.5, 1.0, 2.0}) to minimize
     * extreme speed jumps (e.g., 70 BPM <-> 140 BPM stays at ~1.0x).
     * Returns null if either BPM is invalid (<= 0).
     */
    fun computeSyncRatio(masterEffectiveBpm: Double, slaveBaseBpm: Double): Double? {
        if (masterEffectiveBpm <= 0.0 || slaveBaseBpm <= 0.0 ||
            !masterEffectiveBpm.isFinite() || !slaveBaseBpm.isFinite()
        ) {
            return null
        }
        val raw = masterEffectiveBpm / slaveBaseBpm
        val candidates = doubleArrayOf(raw * 0.5, raw, raw * 2.0)
        var best = raw
        var bestDist = abs(ln(max(0.01, raw)))
        for (c in candidates) {
            val d = abs(ln(max(0.01, c)))
            if (d < bestDist) {
                bestDist = d
                best = c
            }
        }
        return best.coerceIn(MIN_RATIO, MAX_RATIO)
    }

    /**
     * Signed beat phase error in [-0.5, +0.5). Positive means slave is behind master
     * and needs a slight speed-up nudge.
     */
    fun computeBeatPhaseError(
        masterFrame: Long,
        masterBaseBpm: Double,
        masterDownbeatFrame: Long,
        slaveFrame: Long,
        slaveBaseBpm: Double,
        slaveDownbeatFrame: Long,
        sampleRate: Int = 44100,
    ): Double {
        if (masterBaseBpm <= 0.0 || slaveBaseBpm <= 0.0) return 0.0
        val mFpb = (60.0 / masterBaseBpm) * sampleRate
        val sFpb = (60.0 / slaveBaseBpm) * sampleRate
        val mBeats = (masterFrame - masterDownbeatFrame) / mFpb
        val sBeats = (slaveFrame - slaveDownbeatFrame) / sFpb
        val mPhase = positiveFrac(mBeats)
        val sPhase = positiveFrac(sBeats)
        var err = mPhase - sPhase
        if (err > 0.5) err -= 1.0
        if (err < -0.5) err += 1.0
        return err
    }

    /**
     * Computes target slave frame to snap phase to master's beat (within +-0.5 beat)
     * or 4-beat bar downbeat (within +-0.5 bar).
     */
    fun computePhaseAlignedFrame(
        masterFrame: Long,
        masterBaseBpm: Double,
        masterDownbeatFrame: Long,
        slaveFrame: Long,
        slaveBaseBpm: Double,
        slaveDownbeatFrame: Long,
        slaveTotalFrames: Long,
        alignToBar: Boolean,
        sampleRate: Int = 44100,
    ): Long {
        if (masterBaseBpm <= 0.0 || slaveBaseBpm <= 0.0 || slaveTotalFrames <= 0L) return slaveFrame
        val mFpb = (60.0 / masterBaseBpm) * sampleRate
        val sFpb = (60.0 / slaveBaseBpm) * sampleRate
        val periodBeats = if (alignToBar) 4.0 else 1.0

        val mBeats = (masterFrame - masterDownbeatFrame) / mFpb
        val sBeats = (slaveFrame - slaveDownbeatFrame) / sFpb
        val mPhase = positiveFrac(mBeats / periodBeats)
        val sPhase = positiveFrac(sBeats / periodBeats)

        var deltaNorm = mPhase - sPhase
        if (deltaNorm > 0.5) deltaNorm -= 1.0
        if (deltaNorm < -0.5) deltaNorm += 1.0

        val deltaFrames = Math.round(deltaNorm * periodBeats * sFpb)
        return (slaveFrame + deltaFrames).coerceIn(0L, max(0L, slaveTotalFrames - 1L))
    }

    fun computeQuantizedFrame(
        rawFrame: Long,
        bpm: Double,
        downbeatFrame: Long,
        totalFrames: Long,
        sampleRate: Int = 44100,
    ): Long {
        if (bpm <= 0.0 || totalFrames <= 0L) return rawFrame.coerceIn(0L, max(0L, totalFrames - 1L))
        val fpb = (60.0 / bpm) * sampleRate
        val beatIdx = Math.round((rawFrame - downbeatFrame) / fpb)
        val snapped = downbeatFrame + Math.round(beatIdx * fpb)
        return snapped.coerceIn(0L, max(0L, totalFrames - 1L))
    }

    fun computeLoopEndFrame(startFrame: Long, bpm: Double, bars: Float, sampleRate: Int = 44100): Long {
        val effectiveBpm = if (bpm > 0.0) bpm else 120.0
        val fpb = (60.0 / effectiveBpm) * sampleRate
        val beats = (bars * 4f).toDouble()
        return startFrame + Math.round(beats * fpb).coerceAtLeast(1024L)
    }

    fun crossfaderGains(position: Float, curve: CrossfaderCurve): Pair<Float, Float> {
        val xf = position.coerceIn(0f, 1f)
        return when (curve) {
            CrossfaderCurve.SMOOTH -> {
                val angle = xf * (PI / 2.0)
                cos(angle).toFloat() to sin(angle).toFloat()
            }
            CrossfaderCurve.LINEAR -> (1f - xf) to xf
            CrossfaderCurve.SHARP_CUT -> {
                val a = if (xf <= 0.90f) 1f else (1f - xf) / 0.10f
                val b = if (xf >= 0.10f) 1f else xf / 0.10f
                a.coerceIn(0f, 1f) to b.coerceIn(0f, 1f)
            }
        }
    }

    fun eqKnobToLinearGain(knob: Float, killed: Boolean): Float {
        if (killed) return 0f
        val k = knob.coerceIn(0f, 1f)
        return if (k <= 0.5f) {
            // Smooth curve reaching exact 0.0 (-inf dB) at 0.0 and 1.0 (0 dB) at 0.5
            (k * 2f) * (k * 2f)
        } else {
            // 0.5 -> 1.0 (0 dB), 1.0 -> 2.0 (+6 dB)
            1f + (k - 0.5f) * 2f
        }
    }

    private fun positiveFrac(v: Double): Double {
        var f = v - kotlin.math.floor(v)
        if (f < 0.0) f += 1.0
        return f
    }

    fun formatDuration(ms: Long): String {
        val totalSec = max(0L, ms / 1000L)
        val min = totalSec / 60L
        val sec = totalSec % 60L
        return "%d:%02d".format(min, sec)
    }

    fun formatBpm(bpm: Double?): String {
        if (bpm == null || bpm <= 0.0 || !bpm.isFinite()) return "---.--"
        return "%.2f".format(bpm)
    }

    fun formatFrameTime(frame: Long, sampleRate: Int = 44100): String {
        val ms = (max(0L, frame) * 1000L) / sampleRate
        return formatDuration(ms)
    }

    fun sanitizeRatioDisplay(slider: Float, pitchRange: PitchRange): String {
        val pct = (slider * pitchRange.percent * 100f)
        val sign = if (pct >= 0f) "+" else ""
        return "$sign%.1f%%".format(pct)
    }
}
