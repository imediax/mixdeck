#include <jni.h>
#include <array>
#include <memory>
#include <string>

#include "audio_engine.h"

namespace {
std::unique_ptr<mixdeck::AudioEngine> gEngine;

std::string jstringToStd(JNIEnv* env, jstring s) {
    if (!s) return {};
    const char* chars = env->GetStringUTFChars(s, nullptr);
    std::string out(chars ? chars : "");
    if (chars) env->ReleaseStringUTFChars(s, chars);
    return out;
}
} // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_com_mixdeck_dj_audio_NativeAudioEngine_nativeInit(JNIEnv*, jobject) {
    if (!gEngine) {
        gEngine = std::make_unique<mixdeck::AudioEngine>();
    }
    return gEngine->start() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_mixdeck_dj_audio_NativeAudioEngine_nativeRelease(JNIEnv*, jobject) {
    if (gEngine) {
        gEngine->stop();
        gEngine.reset();
    }
}

JNIEXPORT jboolean JNICALL
Java_com_mixdeck_dj_audio_NativeAudioEngine_nativeStartStream(JNIEnv*, jobject) {
    return (gEngine && gEngine->start()) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_mixdeck_dj_audio_NativeAudioEngine_nativeStopStream(JNIEnv*, jobject) {
    if (gEngine) gEngine->stop();
}

JNIEXPORT jboolean JNICALL
Java_com_mixdeck_dj_audio_NativeAudioEngine_nativeLoadTrackPcm(
    JNIEnv* env, jobject, jint deckIndex, jstring pcmPath) {
    if (!gEngine) return JNI_FALSE;
    return gEngine->deck(deckIndex).loadTrackPcm(jstringToStd(env, pcmPath)) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_mixdeck_dj_audio_NativeAudioEngine_nativeHotSwapStems(
    JNIEnv* env, jobject, jint deckIndex, jstring drumsPath, jstring bassPath, jstring otherPath, jstring vocalsPath) {
    if (!gEngine) return JNI_FALSE;
    std::array<std::string, 4> paths = {
        jstringToStd(env, drumsPath),
        jstringToStd(env, bassPath),
        jstringToStd(env, otherPath),
        jstringToStd(env, vocalsPath),
    };
    return gEngine->deck(deckIndex).hotSwapStems(paths) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_mixdeck_dj_audio_NativeAudioEngine_nativeClearStems(JNIEnv*, jobject, jint deckIndex) {
    if (gEngine) gEngine->deck(deckIndex).clearStems();
}

JNIEXPORT jboolean JNICALL
Java_com_mixdeck_dj_audio_NativeAudioEngine_nativeHotSwapWindowedStems(
    JNIEnv* env, jobject, jint deckIndex, jstring drumsPath, jstring bassPath, jstring otherPath, jstring vocalsPath, jlong windowStartFrame) {
    if (!gEngine) return JNI_FALSE;
    std::array<std::string, 4> paths = {
        jstringToStd(env, drumsPath),
        jstringToStd(env, bassPath),
        jstringToStd(env, otherPath),
        jstringToStd(env, vocalsPath),
    };
    return gEngine->deck(deckIndex).hotSwapWindowedStems(paths, static_cast<int64_t>(windowStartFrame)) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_mixdeck_dj_audio_NativeAudioEngine_nativeClearWindowedStemsIfInternal(JNIEnv*, jobject, jint deckIndex) {
    if (gEngine) gEngine->deck(deckIndex).clearWindowedStemsIfInternal();
}

JNIEXPORT void JNICALL
Java_com_mixdeck_dj_audio_NativeAudioEngine_nativeSetPitchSemiTones(JNIEnv*, jobject, jint deckIndex, jfloat semiTones) {
    if (gEngine) gEngine->setDeckPitchSemiTones(deckIndex, semiTones);
}

JNIEXPORT void JNICALL
Java_com_mixdeck_dj_audio_NativeAudioEngine_nativeSetAutoGainTrim(JNIEnv*, jobject, jint deckIndex, jfloat trimLinear) {
    if (gEngine) gEngine->setDeckAutoGainTrim(deckIndex, trimLinear);
}

JNIEXPORT void JNICALL
Java_com_mixdeck_dj_audio_NativeAudioEngine_nativeArmAutoMix(
    JNIEnv*, jobject,
    jint outDeck, jint recipe,
    jlong outStartFrame, jlong outEndFrame, jlong inStartFrame,
    jfloat transitionBeats, jfloat outStartRatio, jfloat outEndRatio,
    jfloat inPitchSemiTones, jfloat inGainTrim,
    jboolean useStemsOut, jboolean useStemsIn,
    jboolean useOutLoopRescue, jlong outLoopStartFrame, jlong outLoopEndFrame) {
    if (!gEngine) return;
    mixdeck::AutoMixSpec spec;
    spec.outDeck = outDeck == 1 ? 1 : 0;
    spec.inDeck = 1 - spec.outDeck;
    spec.recipe = recipe;
    spec.outStartFrame = static_cast<int64_t>(outStartFrame);
    spec.outEndFrame = static_cast<int64_t>(outEndFrame);
    spec.inStartFrame = static_cast<int64_t>(inStartFrame);
    spec.transitionBeats = transitionBeats;
    spec.outStartRatio = outStartRatio;
    spec.outEndRatio = outEndRatio;
    spec.inPitchSemiTones = inPitchSemiTones;
    spec.inGainTrim = inGainTrim;
    spec.useStemsOut = useStemsOut == JNI_TRUE;
    spec.useStemsIn = useStemsIn == JNI_TRUE;
    spec.useOutLoopRescue = useOutLoopRescue == JNI_TRUE;
    spec.outLoopStartFrame = static_cast<int64_t>(outLoopStartFrame);
    spec.outLoopEndFrame = static_cast<int64_t>(outLoopEndFrame);
    gEngine->armAutoMix(spec);
}

JNIEXPORT jboolean JNICALL
Java_com_mixdeck_dj_audio_NativeAudioEngine_nativeUpgradeAutoMixStems(
    JNIEnv*, jobject, jint recipe, jboolean useStemsOut, jboolean useStemsIn) {
    return (gEngine && gEngine->upgradeAutoMixStems(recipe, useStemsOut == JNI_TRUE, useStemsIn == JNI_TRUE)) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_mixdeck_dj_audio_NativeAudioEngine_nativeCancelAutoMix(JNIEnv*, jobject) {
    if (gEngine) gEngine->cancelAutoMix();
}

JNIEXPORT void JNICALL
Java_com_mixdeck_dj_audio_NativeAudioEngine_nativePlay(JNIEnv*, jobject, jint deckIndex) {
    if (gEngine) gEngine->deck(deckIndex).play();
}

JNIEXPORT void JNICALL
Java_com_mixdeck_dj_audio_NativeAudioEngine_nativePause(JNIEnv*, jobject, jint deckIndex) {
    if (gEngine) gEngine->deck(deckIndex).pause();
}

JNIEXPORT void JNICALL
Java_com_mixdeck_dj_audio_NativeAudioEngine_nativePlayBoth(JNIEnv*, jobject) {
    if (gEngine) gEngine->playBoth();
}

JNIEXPORT void JNICALL
Java_com_mixdeck_dj_audio_NativeAudioEngine_nativePauseBoth(JNIEnv*, jobject) {
    if (gEngine) gEngine->pauseBoth();
}

JNIEXPORT void JNICALL
Java_com_mixdeck_dj_audio_NativeAudioEngine_nativeSeekFrame(JNIEnv*, jobject, jint deckIndex, jlong frame) {
    if (gEngine) gEngine->deck(deckIndex).seekToFrame(static_cast<int64_t>(frame));
}

JNIEXPORT void JNICALL
Java_com_mixdeck_dj_audio_NativeAudioEngine_nativeSetCueFrame(JNIEnv*, jobject, jint deckIndex, jlong frame) {
    if (gEngine) gEngine->deck(deckIndex).setCueFrame(static_cast<int64_t>(frame));
}

JNIEXPORT void JNICALL
Java_com_mixdeck_dj_audio_NativeAudioEngine_nativeSetCuePreview(JNIEnv*, jobject, jint deckIndex, jboolean holding) {
    if (gEngine) gEngine->deck(deckIndex).setCuePreview(holding == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_com_mixdeck_dj_audio_NativeAudioEngine_nativeSetTempoSlider(JNIEnv*, jobject, jint deckIndex, jfloat value) {
    if (gEngine) gEngine->deck(deckIndex).setTempoSlider(value);
}

JNIEXPORT void JNICALL
Java_com_mixdeck_dj_audio_NativeAudioEngine_nativeSetPitchRange(JNIEnv*, jobject, jint deckIndex, jfloat percent) {
    if (gEngine) gEngine->deck(deckIndex).setPitchRange(percent);
}

JNIEXPORT void JNICALL
Java_com_mixdeck_dj_audio_NativeAudioEngine_nativeSetKeyLock(JNIEnv*, jobject, jint deckIndex, jboolean enabled) {
    if (gEngine) gEngine->deck(deckIndex).setKeyLock(enabled == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_com_mixdeck_dj_audio_NativeAudioEngine_nativeSetBeatGrid(JNIEnv*, jobject, jint deckIndex, jdouble bpm, jlong downbeatFrame) {
    if (gEngine) gEngine->deck(deckIndex).setBeatGrid(bpm, static_cast<int64_t>(downbeatFrame));
}

JNIEXPORT void JNICALL
Java_com_mixdeck_dj_audio_NativeAudioEngine_nativeSetChannelVolume(JNIEnv*, jobject, jint deckIndex, jfloat volume) {
    if (gEngine) gEngine->setChannelVolume(deckIndex, volume);
}

JNIEXPORT void JNICALL
Java_com_mixdeck_dj_audio_NativeAudioEngine_nativeSetCrossfader(JNIEnv*, jobject, jfloat position) {
    if (gEngine) gEngine->setCrossfader(position);
}

JNIEXPORT void JNICALL
Java_com_mixdeck_dj_audio_NativeAudioEngine_nativeSetCrossfaderCurve(JNIEnv*, jobject, jint curveId) {
    if (gEngine) gEngine->setCrossfaderCurve(curveId);
}

JNIEXPORT void JNICALL
Java_com_mixdeck_dj_audio_NativeAudioEngine_nativeSetMasterDeck(JNIEnv*, jobject, jint deckIndex) {
    if (gEngine) gEngine->setMasterDeck(deckIndex);
}

JNIEXPORT void JNICALL
Java_com_mixdeck_dj_audio_NativeAudioEngine_nativeSetSyncMode(JNIEnv*, jobject, jint modeId) {
    if (gEngine) gEngine->setSyncMode(modeId);
}

JNIEXPORT void JNICALL
Java_com_mixdeck_dj_audio_NativeAudioEngine_nativeSetDeckSync(JNIEnv*, jobject, jint deckIndex, jboolean enabled) {
    if (gEngine) gEngine->setDeckSyncEnabled(deckIndex, enabled == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_com_mixdeck_dj_audio_NativeAudioEngine_nativeSetStemGain(JNIEnv*, jobject, jint deckIndex, jint stemIndex, jfloat gain) {
    if (gEngine) gEngine->deck(deckIndex).setStemGain(stemIndex, gain);
}

JNIEXPORT void JNICALL
Java_com_mixdeck_dj_audio_NativeAudioEngine_nativeSetStemMuted(JNIEnv*, jobject, jint deckIndex, jint stemIndex, jboolean muted) {
    if (gEngine) gEngine->deck(deckIndex).setStemMuted(stemIndex, muted == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_com_mixdeck_dj_audio_NativeAudioEngine_nativeSetStemSolo(JNIEnv*, jobject, jint deckIndex, jint stemIndex, jboolean solo) {
    if (gEngine) gEngine->deck(deckIndex).setStemSolo(stemIndex, solo == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_com_mixdeck_dj_audio_NativeAudioEngine_nativeSetStemsActive(JNIEnv*, jobject, jint deckIndex, jboolean active) {
    if (gEngine) gEngine->deck(deckIndex).setStemsActive(active == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_com_mixdeck_dj_audio_NativeAudioEngine_nativeSetScratchState(JNIEnv*, jobject, jint deckIndex, jboolean touching, jfloat velocity) {
    if (gEngine) gEngine->deck(deckIndex).setScratchState(touching == JNI_TRUE, velocity);
}

JNIEXPORT void JNICALL
Java_com_mixdeck_dj_audio_NativeAudioEngine_nativeSetPitchBend(JNIEnv*, jobject, jint deckIndex, jfloat nudge) {
    if (gEngine) gEngine->deck(deckIndex).setPitchBendNudge(nudge);
}

JNIEXPORT void JNICALL
Java_com_mixdeck_dj_audio_NativeAudioEngine_nativeSetLoop(JNIEnv*, jobject, jint deckIndex, jlong startFrame, jlong endFrame, jfloat bars) {
    if (gEngine) gEngine->deck(deckIndex).setLoop(static_cast<int64_t>(startFrame), static_cast<int64_t>(endFrame), bars);
}

JNIEXPORT void JNICALL
Java_com_mixdeck_dj_audio_NativeAudioEngine_nativeClearLoop(JNIEnv*, jobject, jint deckIndex) {
    if (gEngine) gEngine->deck(deckIndex).clearLoop();
}

JNIEXPORT void JNICALL
Java_com_mixdeck_dj_audio_NativeAudioEngine_nativeSetEq(JNIEnv*, jobject, jint deckIndex, jfloat low, jfloat mid, jfloat high) {
    if (gEngine) gEngine->setEq(deckIndex, low, mid, high);
}

JNIEXPORT void JNICALL
Java_com_mixdeck_dj_audio_NativeAudioEngine_nativeSetEqKill(JNIEnv*, jobject, jint deckIndex, jboolean lowKill, jboolean midKill, jboolean highKill) {
    if (gEngine) gEngine->setEqKill(deckIndex, lowKill == JNI_TRUE, midKill == JNI_TRUE, highKill == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_com_mixdeck_dj_audio_NativeAudioEngine_nativeSetFilter(JNIEnv*, jobject, jint deckIndex, jfloat value) {
    if (gEngine) gEngine->setFilter(deckIndex, value);
}

JNIEXPORT void JNICALL
Java_com_mixdeck_dj_audio_NativeAudioEngine_nativeSetFxParams(
    JNIEnv*, jobject, jint deckIndex, jint fxType, jboolean enabled, jfloat xParam, jfloat yWetDry, jfloat beatDiv, jboolean targetMaster) {
    if (gEngine) gEngine->setFxParams(deckIndex, fxType, enabled == JNI_TRUE, xParam, yWetDry, beatDiv, targetMaster == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_com_mixdeck_dj_audio_NativeAudioEngine_nativeStartRecording(JNIEnv*, jobject) {
    if (gEngine) gEngine->startRecording();
}

JNIEXPORT void JNICALL
Java_com_mixdeck_dj_audio_NativeAudioEngine_nativeStopRecording(JNIEnv*, jobject) {
    if (gEngine) gEngine->stopRecording();
}

JNIEXPORT jint JNICALL
Java_com_mixdeck_dj_audio_NativeAudioEngine_nativeDrainRecordingPcm(JNIEnv* env, jobject, jshortArray dstArray) {
    if (!gEngine || !dstArray) return 0;
    const jsize len = env->GetArrayLength(dstArray);
    jshort* ptr = env->GetShortArrayElements(dstArray, nullptr);
    if (!ptr) return 0;
    const jint read = gEngine->drainRecordingPcm(ptr, static_cast<int32_t>(len));
    env->ReleaseShortArrayElements(dstArray, ptr, 0);
    return read;
}

JNIEXPORT void JNICALL
Java_com_mixdeck_dj_audio_NativeAudioEngine_nativeReadTelemetry(JNIEnv* env, jobject, jdoubleArray outArray) {
    if (!gEngine || !outArray) return;
    const jsize len = env->GetArrayLength(outArray);
    jdouble* ptr = env->GetDoubleArrayElements(outArray, nullptr);
    if (!ptr) return;
    gEngine->fillTelemetry(ptr, static_cast<int>(len));
    env->ReleaseDoubleArrayElements(outArray, ptr, 0);
}

} // extern "C"
