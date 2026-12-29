# MixDeck AutoMix AI Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Build one-button on-device two-deck (`A → B` / `B → A`) **AutoMix AI** into MixDeck with fast bar-by-bar phrase/loudness/vocal analysis, Camelot harmonic & BPM transition planning, windowed HTDemucs 4-stem separation, real-time zero-alloc C++ automation, and uncluttered phone Portrait & Landscape UI.

**Architecture:** A pure-Kotlin analysis and planning layer (`TrackStructureAnalyzer`, `CamelotWheel`, `AutoMixPlanner`) maps each track's canonical 44.1 kHz stereo PCM into bar-aligned energy/vocal/section profiles and outputs an immutable `AutoMixPlan`. When Stems are enabled, `OnnxStemSeparator` slices only the ~25–30s transition windows via `OverlapAddProcessor` (reusing cached full-track stems with zero wait) and hot-swaps them clicklessly into C++ `DeckEngine` as internal windowed stems. A lock-free, zero-alloc C++ `AutoMixEngine` inside `AudioEngine::onAudioReady` executes all 4 transition recipes sample-accurately (with internal equal-power crossfading, smoothed auto-gain trim, synchronized BPM ramps, and optional `±1` semitone pitch nudge) while streaming live values back over 37-double telemetry to Compose.

**Tech Stack:** Kotlin 2.3.20, Jetpack Compose (Material 3), Hilt 2.61, Coroutines/StateFlow, ONNX Runtime Android 1.32.0 (HTDemucs FP16), C++20 (Android NDK 28.2 / CMake 3.22.1), Google Oboe 1.11.2, SoundTouch 2.4.1, JUnit 4.

**Spec:** `docs/superpowers/specs/2026-12-28-automix-ai-design.md`

## Global Constraints

- `AudioEngine::onAudioReady` must remain strictly zero-alloc, zero-lock, zero-IO, and zero-JNI.
- Preserve existing Room v1 schema (`MixDeckDatabase` version = 1); cache structure profiles as compact binary files in `context.filesDir/structure/<trackHash>.struct`.
- Preserve existing full-track stem caching (`filesDir/stems/<trackHash>/`); store windowed AutoMix slices separately in `filesDir/stems_window/<trackHash>_<start>_<len>/` (LRU capped at 4 windows).
- Internal windowed AutoMix stems must never flip `DeckState.stems.active` / `stemsAvailable` / `StemSeparationState.Ready` or disable `SPLIT STEMS` in `StemMixerStrip`.
- Every shell command running Gradle or `adb` on Windows must set `JAVA_HOME="C:\Program Files\Android\Android Studio\jbr"` and `ANDROID_HOME="C:\Users\caleb\AppData\Local\Android\Sdk"`.
- Zero stubs or placeholder audio logic; all DSP, analysis, windowed ONNX slicing, and C++ automation must execute for real.

## Review Focus

- **Short tracks (< 30s, e.g., 24s test WAVs) or vocal-heavy outros:** Must clamp transition length to 8 or 4 bars, keep all frame bounds inside `[0, totalFrames]`, and activate Auto-Loop Rescue when remaining outro bars are fewer than `transitionBars` (pinned in Tasks 2 & 3).
- **Late `ARM` (`playhead >= outStartFrame`) or `outStartFrame` arriving before windowed stem prep completes:** Late `ARM` must snap forward to the next 4-bar downbeat with Auto-Loop Rescue if needed; unfinished stem prep must never pause or stall playback and must run the DSP fallback cleanly (pinned in Tasks 3 & 6).
- **Windowed HTDemucs slicing at non-zero `startFrame` (both multi-chunk and shorter than 1 chunk):** Must read exact source frames `[startFrame, startFrame + frameCount)`, emit exact `frameCount` output frames with no duplicate tail chunk, and clamp safely to file end (pinned in Task 4).
- **Missing/un-analyzed BPM or `null`/malformed Camelot keys:** Must never throw or produce `NaN` ratios/gains; unknown keys degrade to `HarmonicCompatibility.CLASH` with `0f` semitone shift (pinned in Tasks 1 & 3).
- **Chained `A → B` then `B → A` after a retained `±1st` pitch nudge, plus manual override mid-`RUNNING`:** Follow-up planning must use each deck's effective shifted Camelot key; manual crossfader/pause/seek cancels automation immediately, unloads internal windowed stems without disturbing manual full-track stems, and restores snapshotted full-track stem gains/mutes/solos (pinned in Tasks 1, 3, & 6).

---

## File Structure

- `app/src/main/kotlin/com/mixdeck/dj/model/AutoMixModels.kt` — Immutable data models for structure analysis, plans, recipes, and UI state.
- `app/src/main/kotlin/com/mixdeck/dj/model/DjModels.kt` — Add `pitchSemiTones`, `autoGainTrim` to `DeckState` and `autoMix: AutoMixUiState` to `DjSessionState`.
- `app/src/main/kotlin/com/mixdeck/dj/automix/CamelotWheel.kt` — Pure Camelot notation parsing, semitone shifting, and harmonic compatibility scoring.
- `app/src/main/kotlin/com/mixdeck/dj/analysis/TrackStructureAnalyzer.kt` — Single-pass PCM bar-by-bar RMS/energy/vocal/novelty/section analyzer + binary file cache.
- `app/src/main/kotlin/com/mixdeck/dj/automix/AutoMixPlanner.kt` — Pure deterministic transition planner (BPM ramp, Camelot pitch fix, vocal-clash minimization, loudness trim, recipe selection, Auto-Loop Rescue, stem window bounds).
- `app/src/main/kotlin/com/mixdeck/dj/stems/OverlapAddProcessor.kt` — Extend `process(...)` with optional `startFrame` / `frameCount` window slicing.
- `app/src/main/kotlin/com/mixdeck/dj/stems/OnnxStemSeparator.kt` — Add `prepareWindowedStems(...)` with full-cache reuse and 4-window LRU cache under `filesDir/stems_window/`.
- `app/src/main/cpp/pcm_mmap_source.{h,cpp}` — Add `windowStartFrame`, `windowFrameCount`, `isWindowed`, and `StemMmapSet::openWindowed(...)`.
- `app/src/main/cpp/deck_engine.{h,cpp}` — Add `hotSwapWindowedStems`, `clearWindowedStemsIfInternal`, 64-frame clickless window-edge crossfade, `setPitchSemiTones`, `setAutoTempoOverride`, and `isUsingInternalWindowedStems`.
- `app/src/main/cpp/automix_engine.h` — Header-only zero-alloc C++ `AutoMixEngine` state machine (`IDLE`/`ARMED`/`RUNNING`/`COMPLETED`) and exact curves for all 4 recipes.
- `app/src/main/cpp/audio_engine.{h,cpp}` — Integrate `AutoMixEngine`, internal `SMOOTH` curve override while `RUNNING`, smoothed `autoGainTrim_[2]`, and 37-double telemetry.
- `app/src/main/cpp/jni_bridge.cpp` & `app/src/main/kotlin/com/mixdeck/dj/audio/NativeAudioEngine.kt` — JNI bridge for windowed stems, semitone pitch, auto-gain trim, arm/upgrade/cancel AutoMix, and `TELEMETRY_SIZE = 37`.
- `app/src/main/kotlin/com/mixdeck/dj/automix/AutoMixController.kt` — Stateful orchestrator bridging `TrackStructureAnalyzer`, `AutoMixPlanner`, `OnnxStemSeparator`, and `DjEngineController`.
- `app/src/main/kotlin/com/mixdeck/dj/audio/DjEngineController.kt` — 37-double telemetry mirroring, manual-override AutoMix cancellation hooks, `resetPitchSemiTones`, per-load trim/pitch reset.
- `app/src/main/kotlin/com/mixdeck/dj/ui/DjViewModel.kt` — Expose AutoMix UI intents and `resetDeckPitchSemiTones`.
- `app/src/main/kotlin/com/mixdeck/dj/ui/automix/AutoMixBar.kt` — Compact 2-row dark-club AutoMix control strip.
- `app/src/main/kotlin/com/mixdeck/dj/ui/waveforms/ParallelWaveformView.kt` — Render translucent `MIX OUT`/`MIX IN` zones on overview + zoomed waveforms, plus tappable `±1st` badge in `DeckWaveHeader`.
- `app/src/main/kotlin/com/mixdeck/dj/ui/DjMainScreen.kt` — Add `✦ AUTO MIX` pill beside `PLAY A+B` (Portrait) and `✦ AUTO` (Landscape) and mount `AutoMixBar`.

---

### Task 1: AutoMix Domain Models & Camelot Harmonic Wheel

**Files:**
- Create: `app/src/main/kotlin/com/mixdeck/dj/model/AutoMixModels.kt`
- Modify: `app/src/main/kotlin/com/mixdeck/dj/model/DjModels.kt:190-260`
- Create: `app/src/main/kotlin/com/mixdeck/dj/automix/CamelotWheel.kt`
- Test: `app/src/test/kotlin/com/mixdeck/dj/automix/CamelotWheelTest.kt`

**Interfaces:**
- Consumes: `DeckId`, `DeckState`, `DjSessionState` from `DjModels.kt`.
- Produces:
  - `enum class TrackSection { INTRO, BUILD, MAIN, BREAKDOWN, OUTRO }`
  - `data class BarProfile(val barIndex: Int, val startFrame: Long, val endFrame: Long, val rmsDb: Float, val bassEnergy: Float, val midEnergy: Float, val highEnergy: Float, val vocalScore: Float, val novelty: Float, val section: TrackSection)`
  - `data class TrackStructureProfile(val trackHash: String, val gridSignature: String, val bodyRmsDb: Float, val suggestedMixInBar: Int, val suggestedMixOutBar: Int, val bars: List<BarProfile>)`
  - `enum class HarmonicCompatibility { PERFECT, GOOD, PITCH_FIXABLE, CLASH }`
  - `data class HarmonicMatch(val compatibility: HarmonicCompatibility, val recommendedPitchSemiTones: Float, val label: String)`
  - `enum class AutoMixRecipe(val id: Int, val label: String)` — `EQ_BASS_SWAP(0, "EQ Bass Swap")`, `STEM_BLEND(1, "Stem Blend")`, `STEM_DRUM_BRIDGE(2, "Stem Bridge")`, `ECHO_OUT(3, "Echo Out")`
  - `enum class AutoMixStylePreference(val label: String)` — `AUTO("Auto")`, `STEM("Stem")`, `EQ("EQ")`, `ECHO("Echo")`
  - `enum class AutoMixPhase(val engineId: Int)` — `IDLE(0)`, `PLANNING(-1)`, `PREVIEW(-2)`, `PREPARING_STEMS(-3)`, `ARMED(1)`, `RUNNING(2)`, `COMPLETED(3)`
  - `data class AutoMixPlan(...)` (all frame bounds, recipe, BPMs, `inPitchSemiTones`, `inGainTrimLinear`, `outLoopRescue`, `outLoopStartFrame`, `outLoopEndFrame`, `harmonicStatus`, `summaryText`, `bpmGapPercent`)
  - `data class AutoMixUiState(val visible: Boolean = false, val phase: AutoMixPhase = AutoMixPhase.IDLE, val plan: AutoMixPlan? = null, val stylePreference: AutoMixStylePreference = AutoMixStylePreference.AUTO, val stemsEnabled: Boolean = true, val mixOutBarOffset: Int = 0, val prepProgress: Float = 0f, val prepStatus: String = "", val mixProgress: Float = 0f, val error: String? = null)`
  - `object CamelotWheel`: `parse(key: String?): Pair<Int, Char>?`, `shiftBySemitones(key: String?, semiTones: Int): String?`, `evaluate(outKey: String?, inKey: String?, allowPitchFix: Boolean = true): HarmonicMatch`
  - `DeckState.pitchSemiTones: Float = 0f`, `DeckState.autoGainTrim: Float = 1f`, `DeckState.effectiveCamelotKey: String?`

- [ ] **Step 1: Write failing tests in `CamelotWheelTest.kt`**

```kotlin
package com.mixdeck.dj.automix

import com.mixdeck.dj.model.HarmonicCompatibility
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CamelotWheelTest {
    @Test
    fun perfectMatchesSameAdjacentAndRelative() {
        assertEquals(HarmonicCompatibility.PERFECT, CamelotWheel.evaluate("8A", "8A").compatibility)
        assertEquals(HarmonicCompatibility.PERFECT, CamelotWheel.evaluate("12A", "1A").compatibility)
        assertEquals(HarmonicCompatibility.PERFECT, CamelotWheel.evaluate("1B", "12B").compatibility)
        assertEquals(HarmonicCompatibility.PERFECT, CamelotWheel.evaluate("8A", "8B").compatibility)
    }

    @Test
    fun goodMatchesEnergyBoostAndDiagonal() {
        assertEquals(HarmonicCompatibility.GOOD, CamelotWheel.evaluate("8A", "10A").compatibility)
        assertEquals(HarmonicCompatibility.GOOD, CamelotWheel.evaluate("8A", "9B").compatibility)
    }

    @Test
    fun pitchFixableRecommendsSingleSemitoneShiftAndWrapsWheel() {
        // 8A -> 3A is +7 on Camelot wheel (+1 semitone); shifting 3A by -1 semitone gives 8A
        val m = CamelotWheel.evaluate("8A", "3A", allowPitchFix = true)
        assertEquals(HarmonicCompatibility.PITCH_FIXABLE, m.compatibility)
        assertEquals(-1f, m.recommendedPitchSemiTones, 0.001f)
        assertEquals("8A", CamelotWheel.shiftBySemitones("3A", -1))
        assertEquals("3A", CamelotWheel.shiftBySemitones("8A", +1))
        // When key lock off (allowPitchFix = false), falls back to CLASH with 0st
        val disabled = CamelotWheel.evaluate("8A", "3A", allowPitchFix = false)
        assertEquals(HarmonicCompatibility.CLASH, disabled.compatibility)
        assertEquals(0f, disabled.recommendedPitchSemiTones, 0.001f)
    }

    @Test
    fun nullOrMalformedKeysDegradeSafelyToClash() {
        assertNull(CamelotWheel.parse(null))
        assertNull(CamelotWheel.parse("13A"))
        assertNull(CamelotWheel.shiftBySemitones("bad", 1))
        val m = CamelotWheel.evaluate(null, "8A")
        assertEquals(HarmonicCompatibility.CLASH, m.compatibility)
        assertEquals(0f, m.recommendedPitchSemiTones, 0.001f)
    }
}
```

- [ ] **Step 2: Run test to verify it fails**
Run: `.\gradlew.bat testDebugUnitTest --tests "com.mixdeck.dj.automix.CamelotWheelTest"`
Expected: FAIL (missing `AutoMixModels` and `CamelotWheel`).

- [ ] **Step 3: Create `AutoMixModels.kt`, update `DjModels.kt`, and implement `CamelotWheel.kt`**
- Define all `@Immutable` models in `AutoMixModels.kt` matching the Interfaces block above.
- Update `DeckState` in `DjModels.kt` to add `val pitchSemiTones: Float = 0f`, `val autoGainTrim: Float = 1f`, and computed property `effectiveCamelotKey: String?` delegating to `CamelotWheel.shiftBySemitones(track?.camelotKey, kotlin.math.round(pitchSemiTones).toInt())`. Add `val autoMix: AutoMixUiState = AutoMixUiState()` to `DjSessionState`.
- Implement `CamelotWheel` using modular arithmetic on 1..12 (`+1 semitone = +7 mod 12`, `-1 semitone = +5 mod 12`), checking `PERFECT`, `GOOD`, then `PITCH_FIXABLE` (trying `+1` and `-1` semitone for a `PERFECT` match when `allowPitchFix` is true), else `CLASH`.

- [ ] **Step 4: Run test to verify it passes**
Run: `.\gradlew.bat testDebugUnitTest --tests "com.mixdeck.dj.automix.CamelotWheelTest"`
Expected: PASS (4/4).

- [ ] **Step 5: Commit**
```bash
git add app/src/main/kotlin/com/mixdeck/dj/model/AutoMixModels.kt app/src/main/kotlin/com/mixdeck/dj/model/DjModels.kt app/src/main/kotlin/com/mixdeck/dj/automix/CamelotWheel.kt app/src/test/kotlin/com/mixdeck/dj/automix/CamelotWheelTest.kt
git commit -m "feat(automix): add AutoMix domain models and Camelot harmonic wheel"
```

---

### Task 2: Bar-by-Bar Track Structure, Loudness & Vocal-Presence Analyzer

**Files:**
- Create: `app/src/main/kotlin/com/mixdeck/dj/analysis/TrackStructureAnalyzer.kt`
- Test: `app/src/test/kotlin/com/mixdeck/dj/analysis/TrackStructureAnalyzerTest.kt`

**Interfaces:**
- Consumes: `FftMath`, `AudioConstants`, `BeatGrid`, `BarProfile`, `TrackSection`, `TrackStructureProfile`.
- Produces:
  - `object TrackStructureAnalyzer`:
    - `fun gridSignature(grid: BeatGrid, totalFrames: Long): String`
    - `fun analyzeFile(trackHash: String, pcmFile: File, grid: BeatGrid, sampleRate: Int = AudioConstants.SAMPLE_RATE): TrackStructureProfile`
    - `fun saveToFile(profile: TrackStructureProfile, file: File)`
    - `fun loadFromFile(expectedTrackHash: String, expectedGridSignature: String, file: File): TrackStructureProfile?`

- [ ] **Step 1: Write failing tests in `TrackStructureAnalyzerTest.kt`**

```kotlin
package com.mixdeck.dj.analysis

import com.mixdeck.dj.model.BeatGrid
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

class TrackStructureAnalyzerTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun distinguishesLoudBodyCenterVocalsAndQuietOutro() {
        // 32 bars at 120 BPM (2.0s/bar = 88,200 frames/bar -> 64s total)
        // Bars 0..7: quiet rhythmic bass intro (no vocals)
        // Bars 8..23: loud full mix + centered 880 Hz / 1320 Hz formant vocal harmonics
        // Bars 24..31: instrumental outro (bass + wide L/R pads, no center vocal)
        val sr = 44100
        val framesPerBar = sr * 2
        val totalBars = 32
        val pcm = tempFolder.newFile("structured.pcm")
        writeSyntheticStructuredTrack(pcm, totalBars, framesPerBar, sr)

        val grid = BeatGrid(bpm = 120.0, downbeatFrame = 0L)
        val profile = TrackStructureAnalyzer.analyzeFile("hash1", pcm, grid, sr)

        assertEquals(totalBars, profile.bars.size)
        val vocalBodyAvg = profile.bars.subList(8, 24).map { it.vocalScore }.average()
        val outroVocalAvg = profile.bars.subList(24, 32).map { it.vocalScore }.average()
        assertTrue("Expected vocal body ($vocalBodyAvg) > outro ($outroVocalAvg)", vocalBodyAvg > outroVocalAvg + 0.12)
        assertTrue("Suggested mix-in bar (${profile.suggestedMixInBar}) should be in first 35%", profile.suggestedMixInBar in 0..11)
        assertTrue("Suggested mix-out bar (${profile.suggestedMixOutBar}) should be in outro/tail", profile.suggestedMixOutBar >= 20)
        assertTrue("Body RMS should reflect loud body (-20..-3 dBFS), got ${profile.bodyRmsDb}", profile.bodyRmsDb in -20f..-3f)

        // Binary cache round-trip + invalidation on grid change
        val cacheFile = tempFolder.newFile("hash1.struct")
        TrackStructureAnalyzer.saveToFile(profile, cacheFile)
        val reloaded = TrackStructureAnalyzer.loadFromFile("hash1", profile.gridSignature, cacheFile)
        assertNotNull(reloaded)
        assertEquals(profile.bars.size, reloaded!!.bars.size)
        assertEquals(profile.suggestedMixOutBar, reloaded.suggestedMixOutBar)
        assertNull(TrackStructureAnalyzer.loadFromFile("hash1", "different_grid", cacheFile))
    }

    @Test
    fun handlesShortTrackWithSilentTailSafely() {
        // 12 bars (~24s at 120 BPM) where final 2 bars are digital silence
        val sr = 44100
        val framesPerBar = sr * 2
        val pcm = tempFolder.newFile("short_silent_tail.pcm")
        writeSyntheticStructuredTrack(pcm, totalBars = 12, framesPerBar = framesPerBar, sr = sr, silentLastBars = 2)

        val grid = BeatGrid(bpm = 120.0, downbeatFrame = 0L)
        val profile = TrackStructureAnalyzer.analyzeFile("short", pcm, grid, sr)

        assertTrue(profile.bars.isNotEmpty())
        assertTrue(profile.suggestedMixInBar in 0 until profile.bars.size)
        assertTrue(profile.suggestedMixOutBar in 0 until profile.bars.size)
        assertTrue(profile.bars.all { it.startFrame >= 0L && it.endFrame <= pcm.length() / 4L })
    }
}
```
*(Implement helper `writeSyntheticStructuredTrack` inside the test file generating stereo int16 PCM with bass 80 Hz in all non-silent bars, wide out-of-phase pads on L/R in outro, and strong centered L==R 700 Hz + 1400 Hz tone in vocal bars.)*

- [ ] **Step 2: Run test to verify it fails**
Run: `.\gradlew.bat testDebugUnitTest --tests "com.mixdeck.dj.analysis.TrackStructureAnalyzerTest"`
Expected: FAIL (`TrackStructureAnalyzer` not found).

- [ ] **Step 3: Implement `TrackStructureAnalyzer.kt`**
- Single buffered sequential pass over `pcmFile` using `BufferedInputStream`: slice into 4-beat bars starting at `grid.downbeatFrame` (`framesPerBar = (60.0 / grid.bpm) * sampleRate * 4.0`).
- Per bar: compute integrated stereo RMS dBFS (`20 * log10(rms.coerceAtLeast(1e-5))`), 1024-pt Hann FFT averaged across 4 evenly spaced windows in the bar (`bass`: `20..180 Hz`, `mid`: `180..2800 Hz`, `high`: `2800..12000 Hz`, `vocalBand`: `300..3000 Hz`), center dominance `sum(|L+R|) / (sum(|L+R|) + sum(|L-R|) + eps)`, and spectral peakiness (`maxBin / meanBin` in vocal band). Combine into `vocalScore in [0f, 1f]`.
- Compute 4-bar backward-vs-forward band-energy L1 delta as `novelty`. Label `TrackSection` (`INTRO`, `BUILD`, `MAIN`, `BREAKDOWN`, `OUTRO`) relative to `bodyRmsDb` (median RMS dBFS of top 50% loudest bars).
- Select 4-bar-aligned `suggestedMixInBar` (first 35%, favoring non-silent rhythmic entry with low `vocalScore`) and `suggestedMixOutBar` (final 40%, favoring non-silent low-vocal outro/breakdown phrase with maximum usable bars remaining; fall back safely on short tracks).
- Implement `saveToFile` / `loadFromFile` using `DataOutputStream` / `DataInputStream` with magic header `"MDST"` + version `1` + `trackHash` + `gridSignature`.

- [ ] **Step 4: Run test to verify it passes**
Run: `.\gradlew.bat testDebugUnitTest --tests "com.mixdeck.dj.analysis.TrackStructureAnalyzerTest"`
Expected: PASS (2/2).

- [ ] **Step 5: Commit**
```bash
git add app/src/main/kotlin/com/mixdeck/dj/analysis/TrackStructureAnalyzer.kt app/src/test/kotlin/com/mixdeck/dj/analysis/TrackStructureAnalyzerTest.kt
git commit -m "feat(automix): add bar-by-bar TrackStructureAnalyzer with vocal score and binary cache"
```

---

### Task 3: Deterministic AutoMix Transition Planner

**Files:**
- Create: `app/src/main/kotlin/com/mixdeck/dj/automix/AutoMixPlanner.kt`
- Test: `app/src/test/kotlin/com/mixdeck/dj/automix/AutoMixPlannerTest.kt`

**Interfaces:**
- Consumes: `TempoSyncMath`, `CamelotWheel`, `AutoMixModels`, `DeckState`.
- Produces:
  - `object AutoMixPlanner`:
    - `fun plan(outDeck: DeckState, inDeck: DeckState, outStructure: TrackStructureProfile, inStructure: TrackStructureProfile, stylePreference: AutoMixStylePreference = AutoMixStylePreference.AUTO, stemsEnabled: Boolean = true, mixOutBarOffset: Int = 0, forceStartFromFrame: Long? = null): AutoMixPlan`
    - `fun resolveFallbackRecipe(plan: AutoMixPlan): AutoMixRecipe` (maps `STEM_BLEND` → `EQ_BASS_SWAP`, `STEM_DRUM_BRIDGE` → `ECHO_OUT`, leaves DSP recipes unchanged)

- [ ] **Step 1: Write failing tests in `AutoMixPlannerTest.kt`**

```kotlin
package com.mixdeck.dj.automix

import com.mixdeck.dj.model.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoMixPlannerTest {
    @Test
    fun picksStemBlendForCompatibleKeysAndSmoothTempoRampForMediumBpmGap() {
        // 118 BPM (8A) -> 128 BPM (9A): ~8.5% gap -> 16-bar STEM_BLEND with tempo ramp 118 -> 128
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
        assertTrue("Incoming quieter (-12 vs -10 dB) needs >1.0 trim", plan.inGainTrimLinear in 1.20f..1.30f)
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
        // 12-bar (~24s) track: remaining bars after bar 8 is 4 < 8 -> triggers Auto-Loop Rescue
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

        // Late ARM past suggested mix-out snaps forward to next 4-bar boundary with loop rescue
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
        // Outgoing vocals at bars 44..47, quiet at 48..55; incoming vocals at bars 0..3, quiet at 4..11
        val outStruct = fakeStructure("a", 120.0, 64, -10f, mixOutBar = 44, vocalBars = 44..47)
        val inStruct = fakeStructure("b", 120.0, 64, -10f, mixInBar = 0, vocalBars = 0..3)
        val plan = AutoMixPlanner.plan(
            outDeck = fakeDeck(DeckId.A, bpm = 120.0, key = "8A", bars = 64),
            inDeck = fakeDeck(DeckId.B, bpm = 120.0, key = "8A", bars = 64),
            outStructure = outStruct,
            inStructure = inStruct,
            stemsEnabled = true,
        )
        assertTrue("Planner should avoid aligning bar 44 directly onto bar 0 vocals",
            plan.outStartFrame != outStruct.bars[44].startFrame || plan.inStartFrame != inStruct.bars[0].startFrame)

        // Chained reverse mix B -> A where Deck B still has retained pitchSemiTones = -1f (3A shifted -1st -> 8A!)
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
}
```

- [ ] **Step 2: Run test to verify it fails**
Run: `.\gradlew.bat testDebugUnitTest --tests "com.mixdeck.dj.automix.AutoMixPlannerTest"`
Expected: FAIL (`AutoMixPlanner` not found).

- [ ] **Step 3: Implement `AutoMixPlanner.kt`**
- Use `outDeck.effectiveCamelotKey` and `inDeck.effectiveCamelotKey` with `CamelotWheel.evaluate(..., allowPitchFix = inDeck.keyLock)`.
- Compute `syncRatio = TempoSyncMath.computeSyncRatio(outStartBpm, inBaseBpm)` and `bpmGapPercent = abs(syncRatio - 1.0) * 100.0`.
- Apply spec recipe selection rules (`stylePreference == AUTO` vs explicit override) and transition lengths (`16` bars default, `8` bars if either track `< 32` bars or `STEM_DRUM_BRIDGE`, `4` bars for `ECHO_OUT`).
- Refine 4-bar-aligned `(outStartBar, inStartBar)` within `±8` bars of `(suggestedMixOutBar + mixOutBarOffset, suggestedMixInBar)` minimizing `sum(outBar.vocalScore * inBar.vocalScore)`. When `forceStartFromFrame != null`, snap `outStartBar` forward to the first 4-bar boundary whose `startFrame >= forceStartFromFrame` (clamped safely to last valid bar).
- Enable `outLoopRescue` (4-bar loop, or 2-bar if `< 6` bars in track) when remaining bars after `outStartBar` are `< transitionBars` and `recipe != ECHO_OUT`.
- Clamp `inGainTrimLinear = 10^((outBodyRmsDb - inBodyRmsDb)/20)` to `[0.50f, 1.50f]`.
- Compute padded stem windows `[start - 2 bars, end + 2 bars]` clamped to `[0, totalFrames]`.
- Format concise `summaryText` (e.g. `"A → B · 16b Stem Blend · 118→128 BPM · 8A→9A · +1.2dB"`).

- [ ] **Step 4: Run test to verify it passes**
Run: `.\gradlew.bat testDebugUnitTest --tests "com.mixdeck.dj.automix.AutoMixPlannerTest"`
Expected: PASS (4/4).

- [ ] **Step 5: Commit**
```bash
git add app/src/main/kotlin/com/mixdeck/dj/automix/AutoMixPlanner.kt app/src/test/kotlin/com/mixdeck/dj/automix/AutoMixPlannerTest.kt
git commit -m "feat(automix): add deterministic AutoMixPlanner with vocal-clash avoidance and loop rescue"
```

---

### Task 4: Windowed HTDemucs Stem Slicing & Window Cache

**Files:**
- Modify: `app/src/main/kotlin/com/mixdeck/dj/stems/OverlapAddProcessor.kt:35-168`
- Modify: `app/src/main/kotlin/com/mixdeck/dj/stems/OnnxStemSeparator.kt:30-269`
- Test: `app/src/test/kotlin/com/mixdeck/dj/stems/OverlapAddProcessorTest.kt`

**Interfaces:**
- Consumes: `StemCacheManager`, `StemModelManager`, `WavHeaderParser`.
- Produces:
  - `OverlapAddProcessor.process(..., startFrame: Long = 0L, frameCount: Long = -1L): Long`
  - `data class PreparedStemWindow(val wavPaths: List<String>, val windowStartFrame: Long, val windowFrameCount: Long, val isFullTrack: Boolean)`
  - `suspend fun OnnxStemSeparator.prepareWindowedStems(trackHash: String, pcmFile: File, windowStartFrame: Long, windowFrameCount: Long, totalTrackFrames: Long, onProgress: (Float) -> Unit): PreparedStemWindow`

- [ ] **Step 1: Add failing windowed slicing tests to `OverlapAddProcessorTest.kt`**

Add two tests to `OverlapAddProcessorTest`:
1. `windowedSliceAtNonZeroStartMatchesSourceExactly`: create a 5,000-frame stereo sine PCM, call `OverlapAddProcessor.process(..., nSamples = 1000, overlap = 250, startFrame = 1234L, frameCount = 2100L)`, assert return value `== 2100L`, each WAV length `== 44L + 2100L * 4L`, and samples match source frames `1234..3333` scaled by `scales[s]` within `±2` LSB!
2. `windowedSliceShorterThanSingleChunkAndClampedToEnd`: create a 2,000-frame PCM, request `startFrame = 1500L, frameCount = 800L` (exceeds file end by 300), assert return value `== 500L`, exactly 1 chunk call, and exact sample match against frames `1500..1999`.

- [ ] **Step 2: Run test to verify it fails**
Run: `.\gradlew.bat testDebugUnitTest --tests "com.mixdeck.dj.stems.OverlapAddProcessorTest"`
Expected: FAIL (unrecognized `startFrame` / `frameCount` parameters).

- [ ] **Step 3: Implement windowed slicing in `OverlapAddProcessor.kt` and `prepareWindowedStems` in `OnnxStemSeparator.kt`**
- In `OverlapAddProcessor.process`: add `startFrame: Long = 0L` and `frameCount: Long = -1L`. Compute `fileFrames = pcmFile.length() / AudioConstants.BYTES_PER_FRAME`, clamp `safeStart = startFrame.coerceIn(0L, fileFrames)`, `effectiveFrames = (if (frameCount < 0L) fileFrames - safeStart else min(frameCount, fileFrames - safeStart)).toInt()`. Seek `raf.seek((safeStart + start) * AudioConstants.BYTES_PER_FRAME)` on each chunk while keeping `c = 0 until nChunks` relative to `effectiveFrames`.
- In `OnnxStemSeparator`:
  - Add `windowCacheRoot = File(context.filesDir, "stems_window").apply { mkdirs() }`.
  - Add `suspend fun prepareWindowedStems(...)` running on `stemDispatcher`:
    1. Check `cacheManager.getValidStemPaths(trackHash, totalTrackFrames)` — if found, return `PreparedStemWindow(paths, 0L, totalTrackFrames, isFullTrack = true)` immediately!
    2. Check `filesDir/stems_window/${trackHash}_${safeStart}_${safeCount}/` (verify `.complete` marker and 4 WAV headers matching `safeCount` frames) — if valid, touch directory `lastModified` and return immediately.
    3. Otherwise run `runSeparationWithProvider` (reusing existing XNNPACK/NNAPI → CPU fallback) with `startFrame = safeStart, frameCount = safeCount`, write `.complete`, evict oldest window directories beyond 4 entries, and return `PreparedStemWindow(paths, safeStart, safeCount, isFullTrack = false)`.
  - Ensure `CancellationException` cleanly deletes partial temp window directory.

- [ ] **Step 4: Run test to verify it passes**
Run: `.\gradlew.bat testDebugUnitTest --tests "com.mixdeck.dj.stems.OverlapAddProcessorTest"`
Expected: PASS (4/4).

- [ ] **Step 5: Commit**
```bash
git add app/src/main/kotlin/com/mixdeck/dj/stems/OverlapAddProcessor.kt app/src/main/kotlin/com/mixdeck/dj/stems/OnnxStemSeparator.kt app/src/test/kotlin/com/mixdeck/dj/stems/OverlapAddProcessorTest.kt
git commit -m "feat(automix): add windowed HTDemucs overlap-add slicing and LRU window cache"
```

---

### Task 5: Native C++ Windowed Stems, Semitone Pitch & Real-Time `AutoMixEngine`

**Files:**
- Modify: `app/src/main/cpp/pcm_mmap_source.h` & `app/src/main/cpp/pcm_mmap_source.cpp`
- Modify: `app/src/main/cpp/deck_engine.h` & `app/src/main/cpp/deck_engine.cpp`
- Create: `app/src/main/cpp/automix_engine.h`
- Modify: `app/src/main/cpp/audio_engine.h` & `app/src/main/cpp/audio_engine.cpp`
- Modify: `app/src/main/cpp/jni_bridge.cpp`
- Modify: `app/src/main/kotlin/com/mixdeck/dj/audio/NativeAudioEngine.kt`

**Interfaces:**
- Consumes: Existing `DeckEngine`, `AudioEngine`, `LinkwitzRileyEq3`, `BipolarSvfFilter`, `DeckFxUnit`, `SoundTouch`.
- Produces (JNI & `NativeAudioEngine`):
  - `const val TELEMETRY_SIZE = 37` (indices 29..36: `autoMixState`, `autoMixProgress`, `appliedCrossfader`, `appliedOutEqLow`, `appliedInEqLow`, `appliedOutFilter`, `appliedInFilter`, `appliedOutEchoWet`)
  - `fun hotSwapWindowedStems(deckIndex: Int, drumsPath: String, bassPath: String, otherPath: String, vocalsPath: String, windowStartFrame: Long): Boolean`
  - `fun clearWindowedStemsIfInternal(deckIndex: Int)`
  - `fun setPitchSemiTones(deckIndex: Int, semiTones: Float)`
  - `fun setAutoGainTrim(deckIndex: Int, trimLinear: Float)`
  - `fun armAutoMix(outDeck: Int, recipe: Int, outStartFrame: Long, outEndFrame: Long, inStartFrame: Long, transitionBeats: Float, outStartRatio: Float, outEndRatio: Float, inPitchSemiTones: Float, inGainTrim: Float, useStemsOut: Boolean, useStemsIn: Boolean, useOutLoopRescue: Boolean, outLoopStartFrame: Long, outLoopEndFrame: Long)`
  - `fun upgradeAutoMixStems(recipe: Int, useStemsOut: Boolean, useStemsIn: Boolean)`
  - `fun cancelAutoMix()`

- [ ] **Step 1: Extend `StemMmapSet` (`pcm_mmap_source.{h,cpp}`) for windowed offsets**
- Add fields `int64_t windowStartFrame = 0;`, `int64_t windowFrameCount = 0;`, `bool isWindowed = false;` to `StemMmapSet`.
- Add `static std::unique_ptr<StemMmapSet> openWindowed(const std::array<std::string, 4>& wavPaths, int64_t windowStartFrame, bool isWindowed);` (and keep `open(wavPaths)` calling `openWindowed(wavPaths, 0, false)`).
- Add helper `bool containsFrame(int64_t globalFrame) const noexcept` and adjust `readMixedFrame` / `readMixedInterpolated` to subtract `windowStartFrame` before reading `stems[i]`.

- [ ] **Step 2: Extend `DeckEngine` (`deck_engine.{h,cpp}`) for windowed stems, semitone pitch & tempo override**
- Add `DeckCommandType::CLEAR_INTERNAL_STEMS = 9`.
- Add `bool hotSwapWindowedStems(const std::array<std::string, 4>& wavPaths, int64_t windowStartFrame)` (validates `windowStartFrame >= 0 && windowStartFrame + newSet->windowFrameCount <= expectedFrames`, marks `isWindowed = true`, does NOT overwrite `hasStemsLoaded_` user-full-stem flag — track `hasInternalWindowStems_` separately so `snapshotTelemetry().stemsActive` only reports `true` for user full-track stems!).
- Add `void clearWindowedStemsIfInternal()` queuing `CLEAR_INTERNAL_STEMS` (crossfades 64 frames back to `activeSource_` and retires `activeStems_` ONLY when `activeStems_->isWindowed`).
- In `produceChunk` / `readSourceStereoFrame`: when reading stems from a windowed set, blend smoothly over 64 frames at `[windowStartFrame, windowStartFrame + 64)` and `(windowEnd - 64, windowEnd]` against `activeSource_` so crossing either boundary is 100% clickless.
- Add `std::atomic<float> pitchSemiTones_{0.0f}` + `setPitchSemiTones(float)` applied inside `applySoundTouchParams` via `soundTouch_.setPitchSemiTones(keyLock ? semi : 0.0f)` (track `lastPitchSemiTones_`).
- Add `std::atomic<bool> autoTempoActive_{false}` and `std::atomic<float> autoTempoRatio_{1.0f}` + `setAutoTempoOverride(bool, float)`; when active and not synced-slave, `produceChunk` uses `autoTempoRatio_` as `baseRatio`.

- [ ] **Step 3: Create header-only real-time `app/src/main/cpp/automix_engine.h`**
- Strictly zero-alloc, zero-lock, zero-IO.
- Double-buffered `AutoMixSpec slots_[2]` + `std::atomic<int> activeSlot_{0}` + `std::atomic<int> state_{0}` (`0=IDLE, 1=ARMED, 2=RUNNING, 3=COMPLETED`).
- Implement `smoothstep(edge0, edge1, x)` and exact recipe evaluators matching Spec Section 5.4 (`EQ_BASS_SWAP`, `STEM_BLEND`, `STEM_DRUM_BRIDGE`, `ECHO_OUT`) returning an `AutoMixFrameTargets` struct (crossfader, out/in EQ L/M/H + kills, out/in filter, out Echo enabled/wet/feedback/beatDiv, out/in stem gains `[4]`, out master tempo ratio, in pitch semitones, in gain trim).
- Track `elapsedBeats_` per audio callback (`numFrames / kCanonicalSampleRate * (outEffBpm / 60.0)`) so progress `p = clamp(elapsedBeats_ / spec.transitionBeats, 0.0, 1.0)` advances monotonically even when `outLoopRescue` is looping `outDeck`!
- Support `upgradeStems(recipe, useStemsOut, useStemsIn)` atomically ONLY while `state_ == ARMED` (ignored safely if already `RUNNING`).

- [ ] **Step 4: Wire `AutoMixEngine` into `audio_engine.{h,cpp}`, `jni_bridge.cpp`, and `NativeAudioEngine.kt`**
- Add `autoGainTrim_[2]` (atomic targets) + smoothed per-sample `smoothedAutoTrim_[2]` (1-pole ~20 ms ramp) in `AudioEngine::onAudioReady`.
- In `onAudioReady`:
  - Tick `autoMix_.step(...)`:
    - When `ARMED` triggers `RUNNING`: seek `inDeck` to `inStartFrame` (for `ECHO_OUT`, defer `inDeck.play()` until `p >= 0.75f`), set master/slave + GRID sync (`!ECHO_OUT`), enable `outLoopRescue` if configured, set `inDeck.setPitchSemiTones(spec.inPitchSemiTones)`, set `autoGainTrim_[inDeck] = spec.inGainTrim`.
    - While `RUNNING`: apply `AutoMixFrameTargets` to `crossfader_`, EQ/kills, filter, Echo FX, stem gains (when `useStems*`), `outDeck.setAutoTempoOverride(...)`, and force `CrossfaderCurve::SMOOTH` (`0`) locally for `computeCrossfaderGains` without mutating `crossfaderCurve_`.
    - When `p >= 1.0f` transitions to `COMPLETED`: pause `outDeck`, clear `outDeck` loop & FX, reset `outDeck` EQ/filter/stem gains/tempo-override to neutral, call `clearWindowedStemsIfInternal()` on both decks, transfer `masterDeck_` to `inDeck`, disengage `deckSynced_[inDeck]`, set `inDeck.setTempoSlider(0.0f)` & `inDeck.setAutoTempoOverride(false, 1.0f)`, pin `crossfader_` to `inDeck` side (`0.0f` or `1.0f`), retain `autoGainTrim_[inDeck]` and `inPitchSemiTones`.
- Expand `fillTelemetry` and `NativeAudioEngine.TELEMETRY_SIZE` to `37` doubles.
- Add `nativeHotSwapWindowedStems`, `nativeClearWindowedStemsIfInternal`, `nativeSetPitchSemiTones`, `nativeSetAutoGainTrim`, `nativeArmAutoMix`, `nativeUpgradeAutoMixStems`, `nativeCancelAutoMix`.

- [ ] **Step 5: Build native C++20 + APK and run all JVM tests**
Run:
```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
$env:ANDROID_HOME = "C:\Users\caleb\AppData\Local\Android\Sdk"
$env:Path = "$env:JAVA_HOME\bin;$env:ANDROID_HOME\platform-tools;$env:Path"
.\gradlew.bat testDebugUnitTest assembleDebug
```
Expected: `BUILD SUCCESSFUL` with native C++20 compiling cleanly for `arm64-v8a` and `x86_64` and all JVM tests passing.

- [ ] **Step 6: Commit**
```bash
git add app/src/main/cpp/ app/src/main/kotlin/com/mixdeck/dj/audio/NativeAudioEngine.kt
git commit -m "feat(automix): add native C++ windowed stems, semitone pitch, and real-time AutoMixEngine"
```

---

### Task 6: AutoMix Orchestrator, Telemetry Sync & Manual Override Integration

**Files:**
- Create: `app/src/main/kotlin/com/mixdeck/dj/automix/AutoMixController.kt`
- Modify: `app/src/main/kotlin/com/mixdeck/dj/audio/DjEngineController.kt`
- Modify: `app/src/main/kotlin/com/mixdeck/dj/ui/DjViewModel.kt`
- Test: `app/src/test/kotlin/com/mixdeck/dj/automix/AutoMixStateMachineTest.kt`

**Interfaces:**
- Consumes: `TrackStructureAnalyzer`, `AutoMixPlanner`, `OnnxStemSeparator`, `StemModelManager`, `DjEngineController`.
- Produces (`AutoMixController`, `@Singleton`):
  - `fun openAndPlan()` (auto-selects direction: playing deck → other deck, or A → B if both paused/playing; computes or loads `TrackStructureProfile` for both decks; opens `AutoMixBar` in `PREVIEW`)
  - `fun runMixNow(): Boolean` (returns `false` only if user forced Stems ON without model installed so ViewModel opens `StemModelSetupSheet`)
  - `fun armAutoMix(): Boolean` (concurrent background stem prep + immediate DSP fallback arming + automatic mid-flight upgrade if prep finishes before `outStartFrame`)
  - `fun cycleStylePreference()`
  - `fun toggleStemsEnabled(): Boolean` (returns `false` if turning ON without model installed)
  - `fun nudgeMixOutBars(deltaBars: Int)` (re-plans immediately in `PREVIEW`)
  - `fun cancelAutoMix(reason: String? = null)`
  - `fun dismissBar()`
  - `fun onNativeAutoMixStateChanged(engineState: Int, progress: Float)` (called from `DjEngineController` telemetry loop on state transitions)

- [ ] **Step 1: Write failing tests in `AutoMixStateMachineTest.kt`**

```kotlin
package com.mixdeck.dj.automix

import com.mixdeck.dj.model.*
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
            outDeck = fakeDeck(DeckId.A, 122.0, "8A", 64),
            inDeck = fakeDeck(DeckId.B, 124.0, "8A", 64),
            outStructure = fakeStructure("a", 122.0, 64, -10f, mixOutBar = 44),
            inStructure = fakeStructure("b", 124.0, 64, -10f, mixInBar = 0),
            stemsEnabled = true,
        )
        assertEquals(AutoMixRecipe.EQ_BASS_SWAP, AutoMixPlanner.resolveFallbackRecipe(stemPlan))
    }
}
```

- [ ] **Step 2: Run test to verify it fails**
Run: `.\gradlew.bat testDebugUnitTest --tests "com.mixdeck.dj.automix.AutoMixStateMachineTest"`
Expected: FAIL (`AutoMixController` not found).

- [ ] **Step 3: Implement `AutoMixController.kt`, update `DjEngineController.kt` and `DjViewModel.kt`**
- In `DjEngineController.kt`:
  - Update telemetry loop to read all 37 doubles; while `autoMixState == 2 (RUNNING)`, mirror `appliedCrossfader`, `appliedOutEqLow`, `appliedInEqLow`, `appliedOutFilter`, `appliedInFilter`, `appliedOutEchoWet`, and `autoMixProgress` straight into `DjSessionState`.
  - Register a callback hook `onAutoMixNativeTransition` + `onManualOverride` so calling `setCrossfader`, `pauseDeck(activeOutDeck)`, `togglePlayPause(activeOutDeck)`, or `seekFrame` while `ARMED`/`RUNNING` invokes `cancelAutoMix` cleanly.
  - On `loadTrack(deckId, ...)`: reset `pitchSemiTones = 0f` and `autoGainTrim = 1f` natively & in `DeckState`, and cancel AutoMix if that deck was part of an active plan.
  - Add `resetPitchSemiTones(deckId: DeckId)` setting native pitch shift to `0f` and updating `DeckState`.
- In `AutoMixController.kt`:
  - Maintain `structureDir = File(context.filesDir, "structure").apply { mkdirs() }`.
  - Handle `MIX NOW` per Spec 5.3.1: prep stems if enabled (keeping `outDeck` playing if running, waiting quietly if paused), jump to `max(0, outStartFrame - 4 bars)`, start `outDeck`, arm C++ engine.
  - Handle `ARM` per Spec 5.3.1: snap late playhead forward if `playhead >= outStartFrame`; arm C++ immediately with `resolveFallbackRecipe(plan)` while prepping windowed stems concurrently on `StemDispatcher`; if prep completes while still `ARMED`, call `hotSwapWindowedStems` + `upgradeAutoMixStems`; if engine already entered `RUNNING`, cancel stem prep cleanly.
  - Snapshot pre-existing manual full-track stem gains/mutes/solos before `RUNNING` and restore on cancel; on `COMPLETED`, sync Kotlin `DeckState` (`isMaster`, `isSynced`, `tempoSlider = 0f`, `pitchSemiTones`, `autoGainTrim`, crossfader) cleanly and transition UI state to `COMPLETED` (auto-dismissing or showing quick `"Mix Complete ✓"` pill).
- Wire all actions in `DjViewModel.kt` (opening `StemModelSetupSheet` when `runMixNow()` or `toggleStemsEnabled()` returns `false`).

- [ ] **Step 4: Run all unit tests**
Run: `.\gradlew.bat testDebugUnitTest`
Expected: PASS (all existing 24 + new AutoMix tests green).

- [ ] **Step 5: Commit**
```bash
git add app/src/main/kotlin/com/mixdeck/dj/automix/AutoMixController.kt app/src/main/kotlin/com/mixdeck/dj/audio/DjEngineController.kt app/src/main/kotlin/com/mixdeck/dj/ui/DjViewModel.kt app/src/test/kotlin/com/mixdeck/dj/automix/AutoMixStateMachineTest.kt
git commit -m "feat(automix): wire AutoMixController, 37-channel telemetry sync, and manual override"
```

---

### Task 7: Phone UI (`AutoMixBar`), Waveform Mix-Zone Overlay & Live Pixel 10 Pro Verification

**Files:**
- Create: `app/src/main/kotlin/com/mixdeck/dj/ui/automix/AutoMixBar.kt`
- Modify: `app/src/main/kotlin/com/mixdeck/dj/ui/waveforms/ParallelWaveformView.kt`
- Modify: `app/src/main/kotlin/com/mixdeck/dj/ui/DjMainScreen.kt`

**Interfaces:**
- Consumes: `DjSessionState.autoMix`, `DeckState.pitchSemiTones`, `DjViewModel` AutoMix methods.
- Produces:
  - `@Composable fun AutoMixBar(state: AutoMixUiState, onMixNow: () -> Unit, onArm: () -> Unit, onCycleStyle: () -> Unit, onToggleStems: () -> Unit, onNudgeOutBars: (Int) -> Unit, onCancel: () -> Unit, compact: Boolean = false, modifier: Modifier = Modifier)`
  - `@Composable fun AutoMixTriggerPill(autoMix: AutoMixUiState, enabled: Boolean, onClick: () -> Unit, compact: Boolean = false)`

- [ ] **Step 1: Create `AutoMixBar.kt`**
- Row 1: Direction & summary text (`plan.summaryText`, or `"Analyzing track structure…"`, `"Splitting mix window… 42%"`, `"Mixing 65%"`, or `"Mix complete ✓"`), plus slim `LinearProgressIndicator` during `PREPARING_STEMS` or `RUNNING`.
- Row 2 (compact single-line controls fitting phone width cleanly):
  - `▶ MIX NOW` (primary accent pill, highlighted while preparing/running)
  - `⏱ ARM` (amber toggle pill, active when `ARMED`)
  - `Style: <Auto|Stem|EQ|Echo>` pill
  - `Stems: <ON|OFF>` pill
  - `-8b` / `+8b` nudge pills (visible in `PREVIEW` / `ARMED`)
  - `✕` cancel/close pill.

- [ ] **Step 2: Update `ParallelWaveformView.kt`**
- Pass optional `autoMixPlan: AutoMixPlan? = null` and `onResetPitchSemiTones: (DeckId) -> Unit = {}` into `ParallelWaveformStack`.
- In `OverviewSeekStrip` and `ZoomedDeckWaveform`: when `autoMixPlan != null`, highlight `[outStartFrame..outEndFrame]` on the outgoing deck (translucent amber `0x33FFAB00` + edge tick) and `[inStartFrame..inStartFrame + inSpanFrames]` on the incoming deck (translucent green `0x3300E676` + edge tick), strictly zero allocations per draw frame.
- In `DeckWaveHeader`: when `abs(deck.pitchSemiTones) >= 0.5f`, render a compact tappable badge (`"+1st"` or `"-1st"`) next to the Camelot key that calls `onResetPitchSemiTones(deck.id)`.

- [ ] **Step 3: Wire `AutoMixTriggerPill` and `AutoMixBar` into `DjMainScreen.kt`**
- Portrait: place `AutoMixTriggerPill` beside `PlayBothButton` inside `PlayBothStrip` (`Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)`). When `session.autoMix.visible`, render `AutoMixBar` directly below `PlayBothStrip`.
- Landscape: place compact `✦ AUTO` pill beside `PlayBothButton` in `LandscapeCenterMixer`'s `topSlot` (or inside `TopAppHeader` if width is tighter than `176.dp` — verify with Landscape screenshot that zero controls clip). When `session.autoMix.visible`, show compact `AutoMixBar` between `ParallelWaveformStack` and the deck row.

- [ ] **Step 4: Build & verify all unit tests**
Run:
```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
$env:ANDROID_HOME = "C:\Users\caleb\AppData\Local\Android\Sdk"
$env:Path = "$env:JAVA_HOME\bin;$env:ANDROID_HOME\platform-tools;$env:Path"
.\gradlew.bat testDebugUnitTest assembleDebug
```
Expected: `BUILD SUCCESSFUL`, all unit tests pass.

- [ ] **Step 5: Live verification on connected Pixel 10 Pro**
- Install debug APK in-place (`adb install -r app\build\outputs\apk\debug\app-debug.apk` — preserves the already-downloaded 158 MB HTDemucs model).
- Launch `com.mixdeck.dj/.MainActivity`, load two tracks, and verify:
  1. Tapping `✦ AUTO MIX` displays `AutoMixBar` summary & waveform `MIX OUT` / `MIX IN` overlays cleanly in Portrait & Landscape (capture screenshots and inspect).
  2. Running **Fast EQ (`Stems: OFF`) `MIX NOW`** animates crossfader/EQ/tempo-ramp live with zero crash/ANR in `logcat` and clean `COMPLETED` handoff to Deck B.
  3. Running **AI Stem (`Stems: ON`) `MIX NOW`** runs windowed HTDemucs prep (`MixDeckStems`) over only ~4 chunks (or reuses cached stems), hot-swaps clicklessly, and records a live WAV cleanly.
  4. Dragging the crossfader mid-transition triggers immediate cancellation & hands back full manual control.

- [ ] **Step 6: Commit**
```bash
git add app/src/main/kotlin/com/mixdeck/dj/ui/automix/AutoMixBar.kt app/src/main/kotlin/com/mixdeck/dj/ui/waveforms/ParallelWaveformView.kt app/src/main/kotlin/com/mixdeck/dj/ui/DjMainScreen.kt
git commit -m "feat(automix): add AutoMixBar UI, waveform mix zones, and pitch-nudge badge"
```
