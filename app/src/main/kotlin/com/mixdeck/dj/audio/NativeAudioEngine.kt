package com.mixdeck.dj.audio

import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class NativeAudioEngine @Inject constructor() {

    init {
        System.loadLibrary("mixdeck_audio")
    }

    fun init(): Boolean = nativeInit()
    fun release() = nativeRelease()
    fun startStream(): Boolean = nativeStartStream()
    fun stopStream() = nativeStopStream()

    fun loadTrackPcm(deckIndex: Int, pcmPath: String): Boolean = nativeLoadTrackPcm(deckIndex, pcmPath)
    fun hotSwapStems(deckIndex: Int, drumsPath: String, bassPath: String, otherPath: String, vocalsPath: String): Boolean =
        nativeHotSwapStems(deckIndex, drumsPath, bassPath, otherPath, vocalsPath)
    fun clearStems(deckIndex: Int) = nativeClearStems(deckIndex)
    fun hotSwapWindowedStems(
        deckIndex: Int,
        drumsPath: String,
        bassPath: String,
        otherPath: String,
        vocalsPath: String,
        windowStartFrame: Long,
    ): Boolean = nativeHotSwapWindowedStems(deckIndex, drumsPath, bassPath, otherPath, vocalsPath, windowStartFrame)
    fun clearWindowedStemsIfInternal(deckIndex: Int) = nativeClearWindowedStemsIfInternal(deckIndex)
    fun setPitchSemiTones(deckIndex: Int, semiTones: Float) = nativeSetPitchSemiTones(deckIndex, semiTones)
    fun setAutoGainTrim(deckIndex: Int, trimLinear: Float) = nativeSetAutoGainTrim(deckIndex, trimLinear)
    fun armAutoMix(
        outDeck: Int,
        recipe: Int,
        outStartFrame: Long,
        outEndFrame: Long,
        inStartFrame: Long,
        transitionBeats: Float,
        outStartRatio: Float,
        outEndRatio: Float,
        inPitchSemiTones: Float,
        inGainTrim: Float,
        useStemsOut: Boolean,
        useStemsIn: Boolean,
        useOutLoopRescue: Boolean,
        outLoopStartFrame: Long,
        outLoopEndFrame: Long,
    ) = nativeArmAutoMix(
        outDeck, recipe, outStartFrame, outEndFrame, inStartFrame,
        transitionBeats, outStartRatio, outEndRatio, inPitchSemiTones, inGainTrim,
        useStemsOut, useStemsIn, useOutLoopRescue, outLoopStartFrame, outLoopEndFrame,
    )
    fun upgradeAutoMixStems(recipe: Int, useStemsOut: Boolean, useStemsIn: Boolean): Boolean =
        nativeUpgradeAutoMixStems(recipe, useStemsOut, useStemsIn)
    fun cancelAutoMix() = nativeCancelAutoMix()

    fun play(deckIndex: Int) = nativePlay(deckIndex)
    fun pause(deckIndex: Int) = nativePause(deckIndex)
    fun playBoth() = nativePlayBoth()
    fun pauseBoth() = nativePauseBoth()
    fun seekFrame(deckIndex: Int, frame: Long) = nativeSeekFrame(deckIndex, frame)
    fun setCueFrame(deckIndex: Int, frame: Long) = nativeSetCueFrame(deckIndex, frame)
    fun setCuePreview(deckIndex: Int, holding: Boolean) = nativeSetCuePreview(deckIndex, holding)

    fun setTempoSlider(deckIndex: Int, value: Float) = nativeSetTempoSlider(deckIndex, value)
    fun setPitchRange(deckIndex: Int, percent: Float) = nativeSetPitchRange(deckIndex, percent)
    fun setKeyLock(deckIndex: Int, enabled: Boolean) = nativeSetKeyLock(deckIndex, enabled)
    fun setBeatGrid(deckIndex: Int, bpm: Double, downbeatFrame: Long) = nativeSetBeatGrid(deckIndex, bpm, downbeatFrame)

    fun setChannelVolume(deckIndex: Int, volume: Float) = nativeSetChannelVolume(deckIndex, volume)
    fun setCrossfader(position: Float) = nativeSetCrossfader(position)
    fun setCrossfaderCurve(curveId: Int) = nativeSetCrossfaderCurve(curveId)
    fun setMasterDeck(deckIndex: Int) = nativeSetMasterDeck(deckIndex)
    fun setSyncMode(modeId: Int) = nativeSetSyncMode(modeId)
    fun setDeckSync(deckIndex: Int, enabled: Boolean) = nativeSetDeckSync(deckIndex, enabled)

    fun setStemGain(deckIndex: Int, stemIndex: Int, gain: Float) = nativeSetStemGain(deckIndex, stemIndex, gain)
    fun setStemMuted(deckIndex: Int, stemIndex: Int, muted: Boolean) = nativeSetStemMuted(deckIndex, stemIndex, muted)
    fun setStemSolo(deckIndex: Int, stemIndex: Int, solo: Boolean) = nativeSetStemSolo(deckIndex, stemIndex, solo)
    fun setStemsActive(deckIndex: Int, active: Boolean) = nativeSetStemsActive(deckIndex, active)

    fun setScratchState(deckIndex: Int, touching: Boolean, velocity: Float) = nativeSetScratchState(deckIndex, touching, velocity)
    fun setPitchBend(deckIndex: Int, nudge: Float) = nativeSetPitchBend(deckIndex, nudge)

    fun setLoop(deckIndex: Int, startFrame: Long, endFrame: Long, bars: Float) = nativeSetLoop(deckIndex, startFrame, endFrame, bars)
    fun clearLoop(deckIndex: Int) = nativeClearLoop(deckIndex)

    fun setEq(deckIndex: Int, low: Float, mid: Float, high: Float) = nativeSetEq(deckIndex, low, mid, high)
    fun setEqKill(deckIndex: Int, lowKill: Boolean, midKill: Boolean, highKill: Boolean) =
        nativeSetEqKill(deckIndex, lowKill, midKill, highKill)
    fun setFilter(deckIndex: Int, value: Float) = nativeSetFilter(deckIndex, value)
    fun setFxParams(deckIndex: Int, fxType: Int, enabled: Boolean, xParam: Float, yWetDry: Float, beatDiv: Float, targetMaster: Boolean) =
        nativeSetFxParams(deckIndex, fxType, enabled, xParam, yWetDry, beatDiv, targetMaster)

    fun startRecording() = nativeStartRecording()
    fun stopRecording() = nativeStopRecording()
    fun drainRecordingPcm(dst: ShortArray): Int = nativeDrainRecordingPcm(dst)

    fun readTelemetry(out: DoubleArray) = nativeReadTelemetry(out)

    private external fun nativeInit(): Boolean
    private external fun nativeRelease()
    private external fun nativeStartStream(): Boolean
    private external fun nativeStopStream()
    private external fun nativeLoadTrackPcm(deckIndex: Int, pcmPath: String): Boolean
    private external fun nativeHotSwapStems(deckIndex: Int, drumsPath: String, bassPath: String, otherPath: String, vocalsPath: String): Boolean
    private external fun nativeClearStems(deckIndex: Int)
    private external fun nativeHotSwapWindowedStems(
        deckIndex: Int,
        drumsPath: String,
        bassPath: String,
        otherPath: String,
        vocalsPath: String,
        windowStartFrame: Long,
    ): Boolean
    private external fun nativeClearWindowedStemsIfInternal(deckIndex: Int)
    private external fun nativeSetPitchSemiTones(deckIndex: Int, semiTones: Float)
    private external fun nativeSetAutoGainTrim(deckIndex: Int, trimLinear: Float)
    private external fun nativeArmAutoMix(
        outDeck: Int,
        recipe: Int,
        outStartFrame: Long,
        outEndFrame: Long,
        inStartFrame: Long,
        transitionBeats: Float,
        outStartRatio: Float,
        outEndRatio: Float,
        inPitchSemiTones: Float,
        inGainTrim: Float,
        useStemsOut: Boolean,
        useStemsIn: Boolean,
        useOutLoopRescue: Boolean,
        outLoopStartFrame: Long,
        outLoopEndFrame: Long,
    )
    private external fun nativeUpgradeAutoMixStems(recipe: Int, useStemsOut: Boolean, useStemsIn: Boolean): Boolean
    private external fun nativeCancelAutoMix()
    private external fun nativePlay(deckIndex: Int)
    private external fun nativePause(deckIndex: Int)
    private external fun nativePlayBoth()
    private external fun nativePauseBoth()
    private external fun nativeSeekFrame(deckIndex: Int, frame: Long)
    private external fun nativeSetCueFrame(deckIndex: Int, frame: Long)
    private external fun nativeSetCuePreview(deckIndex: Int, holding: Boolean)
    private external fun nativeSetTempoSlider(deckIndex: Int, value: Float)
    private external fun nativeSetPitchRange(deckIndex: Int, percent: Float)
    private external fun nativeSetKeyLock(deckIndex: Int, enabled: Boolean)
    private external fun nativeSetBeatGrid(deckIndex: Int, bpm: Double, downbeatFrame: Long)
    private external fun nativeSetChannelVolume(deckIndex: Int, volume: Float)
    private external fun nativeSetCrossfader(position: Float)
    private external fun nativeSetCrossfaderCurve(curveId: Int)
    private external fun nativeSetMasterDeck(deckIndex: Int)
    private external fun nativeSetSyncMode(modeId: Int)
    private external fun nativeSetDeckSync(deckIndex: Int, enabled: Boolean)
    private external fun nativeSetStemGain(deckIndex: Int, stemIndex: Int, gain: Float)
    private external fun nativeSetStemMuted(deckIndex: Int, stemIndex: Int, muted: Boolean)
    private external fun nativeSetStemSolo(deckIndex: Int, stemIndex: Int, solo: Boolean)
    private external fun nativeSetStemsActive(deckIndex: Int, active: Boolean)
    private external fun nativeSetScratchState(deckIndex: Int, touching: Boolean, velocity: Float)
    private external fun nativeSetPitchBend(deckIndex: Int, nudge: Float)
    private external fun nativeSetLoop(deckIndex: Int, startFrame: Long, endFrame: Long, bars: Float)
    private external fun nativeClearLoop(deckIndex: Int)
    private external fun nativeSetEq(deckIndex: Int, low: Float, mid: Float, high: Float)
    private external fun nativeSetEqKill(deckIndex: Int, lowKill: Boolean, midKill: Boolean, highKill: Boolean)
    private external fun nativeSetFilter(deckIndex: Int, value: Float)
    private external fun nativeSetFxParams(deckIndex: Int, fxType: Int, enabled: Boolean, xParam: Float, yWetDry: Float, beatDiv: Float, targetMaster: Boolean)
    private external fun nativeStartRecording()
    private external fun nativeStopRecording()
    private external fun nativeDrainRecordingPcm(dstArray: ShortArray): Int
    private external fun nativeReadTelemetry(outArray: DoubleArray)

    companion object {
        const val TELEMETRY_SIZE = 37
    }
}
