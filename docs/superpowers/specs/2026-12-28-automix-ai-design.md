# MixDeck AutoMix AI Design Spec (Option A)

**Date:** 2026-12-28  
**Project:** MixDeck (`com.mixdeck.dj`)  
**Scope:** One-button on-device two-deck (`A → B` / `B → A`) AI AutoMix with hybrid bar-by-bar phrase analysis, windowed HTDemucs 4-stem separation, and real-time C++ automation.

---

## 1. Intent & Why

MixDeck already ships a low-latency C++20 dual-deck audio engine (Google Oboe + SoundTouch WSOLA), Room-cached beat-grid & Camelot key analysis, 3-band full-kill EQ, resonant LPF/HPF filters, post-fader Echo/FX, beat-synced loops, and an on-device HTDemucs FP16 ONNX 4-stem model (`htdemucs_fp16weights.onnx`).

The user wants to load two local MP3/WAV tracks onto Deck A and Deck B on their Android phone (Pixel 10 Pro), tap one button, and hear (or record) a clean, beat-matched, harmonically compatible DJ transition — **100% locally** with zero cloud calls, zero subscriptions, and zero extra model downloads.

### Agreed User Flow
1. Load tracks onto Deck A and Deck B.
2. Tap **`AUTO MIX`** (auto-detects direction from whichever deck is currently playing, defaulting to **`A → B`** when both are paused; supports **`B → A`** seamlessly).
3. MixDeck analyzes both tracks' phrasing, loudness, vocal density, BPM, and Camelot key (~0.5s), highlights the **MIX OUT** / **MIX IN** zones right on the waveforms, and reveals a compact `AutoMixBar` preview strip.
4. User chooses:
   - **`MIX NOW`**: preps windowed AI stems if enabled (~15–20s; instant if cached or Stems OFF), jumps the outgoing deck to `4 bars` before mix-out, starts playback, and performs the transition live.
   - **`ARM`**: keeps the outgoing deck playing from its current position and triggers the transition automatically upon reaching the planned mix-out bar.
5. User can optionally tweak `Style` (`Auto` / `Stem` / `EQ` / `Echo`), toggle `Stems ON/OFF`, or nudge the mix-out phrase (`-8b` / `+8b`) before running.
6. Manual override works anytime: touching the crossfader, pausing or seeking the active deck, or tapping `✕` cancels automation cleanly and returns full manual control.

---

## 2. Goals, Non-Goals & Anti-Goals

### Goals
- Two-deck `A → B` and `B → A` transitions with automatic direction detection.
- Fast (~0.5s) local bar-by-bar phrase, loudness (RMS dBFS), 3-band energy, and center-channel vocal-presence analysis directly from MixDeck's canonical `44,100 Hz` stereo `int16` PCM cache.
- Windowed HTDemucs 4-stem separation (~25–30s around transition windows, ~15–20s total on Pixel 10 Pro XNNPACK) reusing the already-installed `htdemucs_fp16weights.onnx` model, instant reuse when full-track stems are already cached, and instant (~0.5s) EQ/FX fallback when Stems are OFF or no model is installed.
- Harmonic & tempo intelligence: Camelot wheel compatibility, optional `±1` semitone pitch nudge via SoundTouch (`setPitchSemiTones`) when it resolves a key clash, smooth synchronized BPM tempo ramp for medium BPM gaps (`4%..14%`), and loudness gain matching (`±6 dB` / `0.5x..1.5x` clamp).
- Four DJ transition recipes: `STEM_BLEND`, `STEM_DRUM_BRIDGE`, `EQ_BASS_SWAP`, and `ECHO_OUT`, plus automatic 4-bar beat-synced **Auto-Loop Rescue** when the outgoing track's outro is too short.
- Zero-alloc, zero-lock real-time C++ automation execution inside `AudioEngine::onAudioReady` and `DeckEngine`, mirroring live parameter moves back to the Compose UI at 60Hz and recording cleanly via the existing WAV/AAC master recorder.
- Clean, clickless manual override when touching crossfader, pausing/seeking the active deck, or cancelling.

### Non-Goals
- Multi-track folder playlist / endless Auto-DJ queue (explicitly deferred).
- Downloading a second neural music-structure/beat-tracking model (e.g., *All-In-One* or *Beat This!*) or a local LLM (e.g., *Gemma* / *LiteRT*).
- Elastic/variable-tempo beat-grid warping for drifting live-drummer recordings (relies on MixDeck's constant-BPM `BeatGrid` and manual Beat-Grid Editor).

### Anti-Goals
- Vocal clashes (two vocalists overlapping at full volume).
- Double-bass mud (two full basslines colliding simultaneously).
- Audio clicks or pops at windowed-stem boundaries, tempo ramps, completion, or cancellation.
- Multi-minute full-song stem separation waits just to perform an 8–16 bar transition.
- Visual clutter on the phone DJ interface when AutoMix is idle.

---

## 3. Constraints
- `AudioEngine::onAudioReady` must remain strictly zero-alloc, zero-lock, zero-IO, and zero-JNI.
- Preserve existing full-track stem caching (`filesDir/stems/<trackHash>/`).
- Preserve existing Room v1 schema with no destructive migration; store lightweight structure cache files in `filesDir/structure/<trackHash>.struct`.
- Preserve existing Portrait and Landscape phone layouts and ergonomics.
- Must operate cleanly whether or not `htdemucs_fp16weights.onnx` is installed.
- Windowed stem playback must work clicklessly alongside full-track `PcmMmapSource` playback and must not break manual full-track stem mixing.

---

## 4. Approaches Considered

| Approach | Summary | Trade-offs | Decision |
|---|---|---|---|
| **Option A: Hybrid Phrase Analyzer + Windowed AI Stems + C++ Automation** | Fast local bar-by-bar phrase/loudness/vocal analysis + Camelot/BPM planner + windowed HTDemucs separation (~15–20s; instant if full stems cached or Stems OFF) + sample-accurate C++ automation engine. | Best mix quality (real vocal/drum separation), zero extra model downloads, instant EQ/FX option when desired. Slightly more engineering for windowed stem hot-swap. | **Selected by user** |
| **Option B: Instant DSP-Only AutoMix (No AI Stems)** | Same analyzer, planner, and C++ automation, using only 3-band EQ bass swaps, filters, echo-out, and looping. | Starts in ~1s with minimal CPU/battery, simpler code. Cannot separate vocals from drums/bass during vocal-heavy overlaps. | Rejected |
| **Option C: Full Neural Structure Model + On-Device LLM Planner** | Adds a second ~50–100 MB ONNX music-structure model and/or 1–2 GB local LLM to score sections and script transitions. | Stronger phrasing on drifting/unusual live tracks. Heavy storage, RAM, battery, and extra model sourcing/failure modes for a 2-track phone mixer. | Rejected |

---

## 5. Detailed Design

### 5.1 Bar-by-Bar Track Structure & Loudness Analyzer (`analysis/TrackStructureAnalyzer.kt`)
- **Inputs:** canonical `44,100 Hz` stereo `int16` PCM file, `BeatGrid`, `totalFrames`.
- **Single buffered sequential pass** aligned to `BeatGrid.downbeatFrame`, computing a `BarProfile` for each 4-beat bar:
  - `barIndex: Int`, `startFrame: Long`, `endFrame: Long`
  - `rmsDb: Float` (integrated RMS loudness in dBFS)
  - `bassEnergy: Float` (`20..180 Hz`)
  - `midEnergy: Float` (`180..2800 Hz`)
  - `highEnergy: Float` (`2800..12000 Hz`)
  - `vocalScore: Float` (`0..1`) combining `[300..3000 Hz]` energy ratio, stereo center-channel dominance `|L+R| / (|L+R| + |L-R|)`, and spectral peakiness (distinguishing center-panned vocals from wide synth pads or broadband percussion)
  - `novelty: Float` (spectral/band change versus the preceding 4-bar window to detect 8/16-bar phrase boundaries)
  - `section: TrackSection` (`INTRO`, `BUILD`, `MAIN`, `BREAKDOWN`, `OUTRO`)
- **Output (`TrackStructureProfile`):**
  - `trackHash: String`
  - `gridSignature: String` (encodes BPM + `downbeatFrame` so cached profiles auto-invalidate whenever the user edits the beat-grid)
  - `bodyRmsDb: Float` (median RMS dBFS across upper-half energy bars)
  - `suggestedMixInBar: Int` (best 4-bar-aligned rhythmic, low-vocal entry in the first 35% of the track)
  - `suggestedMixOutBar: Int` (best 4-bar-aligned low-vocal outro/breakdown exit in the final 40% of the track)
  - `bars: List<BarProfile>`
- **Caching (our call):** Compact binary file at `context.filesDir/structure/<trackHash>.struct`, avoiding any Room schema migration. Computed on-demand when `AUTO MIX` is tapped (or opportunistically after deck analysis) in ~300–600 ms on `AnalysisDispatcher`.

### 5.2 Camelot Harmonic Compatibility & Transition Planner (`automix/CamelotWheel.kt`, `automix/AutoMixPlanner.kt`)
Pure Kotlin with zero Android framework dependencies for exhaustive JVM unit testing.

- **Camelot Compatibility (`CamelotWheel`):**
  - Uses each deck's **effective sounding Camelot key** (shifted by any retained `inPitchSemiTones` from a prior AutoMix) so chained `A → B` then `B → A` mixes always match against what is actually playing.
  - `PERFECT`: identical key, `±1` wheel step (same mode `A` or `B`), or relative major/minor (`A ↔ B` with same number).
  - `GOOD`: energy boost (`+2` same mode) or diagonal (`±1` opposite mode).
  - `PITCH_FIXABLE`: shifting the incoming deck by `+1` or `-1` semitone (`±7` mod 12 on the Camelot wheel) achieves a `PERFECT` match; recommends `inPitchSemiTones = ±1f` (applied only when Key Lock is enabled; never exceeds `±1` semitone).
  - `CLASH`: all other pairs.
- **BPM & Tempo Ramp:**
  - Uses `TempoSyncMath.computeSyncRatio(outEffBpm, inBaseBpm)` (preserving `{0.5, 1.0, 2.0}` octave folding).
  - **Gap `<= 4%`:** Match incoming deck to outgoing BPM on entry, then glide smoothly back to incoming natural BPM over the final 4 bars of the transition.
  - **Gap `4%..14%`:** Smooth linear synchronized **Tempo Ramp** from `outStartBpm → inNaturalBpm` across the full transition (`outDeck` master ratio ramps smoothly while `inDeck` slave stays GRID-synced).
  - **Gap `> 14%`:** Recommends `ECHO_OUT` (4-bar beat-synced echo tail + clean drop into incoming track at its natural BPM) to avoid extreme `> 14%` time-stretch distortion.
- **Vocal-Clash & Phrase Refinement:**
  - Default length: `16 bars` for `STEM_BLEND` / `EQ_BASS_SWAP` (clamped to `8 bars` if either track is `< 90s` or has `< 32 bars`), `8 bars` for `STEM_DRUM_BRIDGE`, `4 bars` for `ECHO_OUT`.
  - Evaluates candidate 4-bar-aligned `(outStartBar, inStartBar)` pairs within `±8 bars` of the suggested mix points (shifted by the user's `mixOutBarOffset`) to minimize `sum(outVocal * inVocal)` across the blend.
  - **Auto-Loop Rescue:** If remaining bars on the outgoing deck after `outStartBar` are fewer than `transitionBars` (and recipe != `ECHO_OUT`), enables a 4-bar (or 2-bar on very short tracks) beat-synced loop at the last clean instrumental phrase inside the transition window.
- **Loudness Trim:**
  - `inGainTrimLinear = 10^((outBodyRmsDb - inBodyRmsDb) / 20.0)` clamped to `[0.50f, 1.50f]`.
- **Recipe Auto-Selection (`styleOverride == AUTO`):**
  - BPM gap `> 14%` → `ECHO_OUT`
  - Else if `stemsEnabled`:
    - `PERFECT` / `GOOD` / `PITCH_FIXABLE` → `STEM_BLEND`
    - `CLASH` → `STEM_DRUM_BRIDGE`
  - Else (`stemsEnabled == false`):
    - `PERFECT` / `GOOD` / `PITCH_FIXABLE` → `EQ_BASS_SWAP`
    - `CLASH` → `ECHO_OUT`
- **Plan Output (`AutoMixPlan`):**
  - `outDeckId`, `inDeckId`
  - `outStartFrame`, `outEndFrame`, `inStartFrame`
  - `outWindowStartFrame`, `outWindowEndFrame`, `inWindowStartFrame`, `inWindowEndFrame`
  - `transitionBars`, `recipe`
  - `outStartBpm`, `targetEndBpm`, `inPitchSemiTones`, `inGainTrimLinear`
  - `outLoopRescue`, `outLoopStartFrame`, `outLoopEndFrame`
  - `harmonicStatus`, `summaryText`

### 5.3 Windowed HTDemucs Stem Slicing & Clickless C++ Windowed Playback
- **`OverlapAddProcessor.process(...)`:**
  - Add optional parameters `startFrame: Long = 0L` and `frameCount: Long = -1L` (defaults preserve 100% existing full-file behavior).
  - Reads only `[startFrame, startFrame + frameCount)` from canonical PCM and writes 4 exact-length WAV files containing `frameCount` frames.
- **`OnnxStemSeparator.prepareWindowedStems(...)`:**
  - If a deck already has valid full-track stems loaded or cached in `StemCacheManager`, reuse them immediately (0s wait).
  - Otherwise compute a padded slice `[start - 2 bars, end + 2 bars]` clamped to `[0, totalFrames]` (~25–30s, typically 4–5 HTDemucs chunks).
  - Cache slices under `filesDir/stems_window/<trackHash>_<start>_<len>/` with a `.complete` marker and automatic LRU cleanup keeping at most 4 recent windows.
  - Report unified progress (`0..1`, progressing Deck Out window then Deck In window) into `AutoMixUiState.PreparingStems`.
- **C++ `StemMmapSet` & `DeckEngine`:**
  - Add `int64_t windowStartFrame = 0;` and `int64_t windowFrameCount = 0;` to `StemMmapSet` (full-track stems set `windowStartFrame = 0, windowFrameCount = totalFrames`).
  - Add `bool isWindowed = false;` ownership flag so windowed AutoMix stems remain **strictly internal** (our call): they do **not** update `DeckState.stems.active` / `stemsAvailable` / `StemSeparationState.Ready` and do **not** disable the `SPLIT STEMS` button for full-track splitting in `StemMixerStrip`.
  - Add `DeckEngine::hotSwapWindowedStems(const std::array<std::string, 4>& wavPaths, int64_t windowStartFrame)` plus JNI binding `nativeHotSwapWindowedStems(...)`.
  - Add `DeckEngine::clearWindowedStemsIfInternal()` so `COMPLETED` and cancel cleanly crossfade out (64 frames) and unload internal windowed stems back to full `activeSource_` without disturbing user-loaded full-track stems.
  - When a deck already has manual full-track stems loaded, AutoMix reuses them in place, snapshots the user's pre-existing stem gains/mutes/solos before `RUNNING`, and restores them on cancel (at `COMPLETED`, `outDeck` resets to neutral and `inDeck` ends at unity all-stems-on so the new solo track plays cleanly).
  - In `DeckEngine::readSourceStereoFrame`: when `stemsActive_` and `activeStems_` is non-null and `frameIdx` is inside `[windowStartFrame, windowStartFrame + windowFrameCount)`, read from `activeStems_` at `frameIdx - windowStartFrame`, applying a 64-frame linear crossfade at both window edges so entering or leaving the stem slice is completely clickless. Outside the window, read `activeSource_` seamlessly.

#### 5.3.1 Stem Prep Timing & Late-Playhead Behavior (our call)
- **`MIX NOW`:** If `outDeck` is paused, wait silently while showing live `%` progress in `AutoMixBar`, then jump `outDeck` to `max(0, outStartFrame - 4 bars)`, start playback, and arm the transition. If `outDeck` is already playing, keep audio running continuously during prep, then jump cleanly to `max(0, outStartFrame - 4 bars)` once stems are ready and arm.
- **`ARM`:** Keep `outDeck` playing normally and run windowed stem prep concurrently in the background. Arm the C++ engine immediately with the DSP-safe fallback (`EQ_BASS_SWAP`, or `ECHO_OUT` on key clash / BPM gap `> 14%`). If stem prep finishes **before** `outDeck` reaches `outStartFrame`, hot-swap the windowed stems and atomically upgrade the armed spec to `STEM_BLEND` / `STEM_DRUM_BRIDGE`. If `outDeck` reaches `outStartFrame` **before** stem prep finishes, execute the fallback recipe cleanly on time without pausing or stalling (and cancel the still-running stem prep).
- **Late `ARM` (`outDeck.playheadFrame() >= outStartFrame`):** Snap `outStartFrame` forward to the next upcoming 4-bar downbeat boundary; if remaining bars are fewer than `transitionBars`, enable `outLoopRescue` automatically so `ARM` always produces a clean mix instead of silently failing.

### 5.4 Real-Time Native C++ Automation Engine (`cpp/automix_engine.h`, `cpp/audio_engine.*`, `cpp/deck_engine.*`, `cpp/jni_bridge.cpp`)
- **Zero-alloc, zero-lock state handoff:** Double-buffered `AutoMixSpec` struct inside `AudioEngine` (write inactive buffer on JNI control thread, atomically flip/arm for `onAudioReady`).
- **Internal equal-power crossfader curve override (our call):** While `AutoMixEngineState == RUNNING`, `AudioEngine` internally evaluates crossfader gains using `CrossfaderCurve::SMOOTH` (equal-power) without modifying the user's saved `crossfaderCurve_` preference or UI pill — preventing `SHARP_CUT` from slamming both decks to `1.0` (`+3 dB`) across `xf ∈ [0.10, 0.90]`. Once `COMPLETED` (crossfader at `0.0` or `1.0`, where all curves match) or cancelled, normal `crossfaderCurve_` evaluation resumes seamlessly.
- **Additional `DeckEngine` / `AudioEngine` real-time controls:**
  - `DeckEngine::setPitchSemiTones(float semiTones)` — applied in `applySoundTouchParams` via `soundTouch_.setPitchSemiTones(...)` when Key Lock is enabled (`0.0f` otherwise).
  - `DeckEngine::setAutoTempoOverride(bool active, float ratio)` — overrides master deck ratio smoothly during BPM tempo ramps while the slave deck stays phase-locked through `updateSyncCoordinator()`.
  - `AudioEngine::autoGainTrim_[2]` — defaults to `1.0f`, applied multiplicatively alongside user `channelVol_`, eased smoothly (~20 ms) to prevent clicks.
- **State Machine (`AutoMixEngineState`):** `IDLE(0)`, `ARMED(1)`, `RUNNING(2)`, `COMPLETED(3)`.
  - **`ARMED`:** Monitors `outDeck.playheadFrame()`. When `outDeck.isPlaying() && playhead >= outStartFrame`, seeks `inDeck` to `inStartFrame` and starts `inDeck`, sets `outDeck` as Master and `inDeck` as GRID-synced Slave (except `ECHO_OUT`, where `inDeck` starts at `p = 0.75` unsynced at its natural BPM), engages `outLoopRescue` if configured, and enters `RUNNING`.
  - **`RUNNING`:** Advances normalized progress `p ∈ [0.0, 1.0]` each audio callback using beat-normalized progress (accumulating outgoing musical beats when `outLoopRescue` is active so looping never freezes `p`). Evaluates smooth curves for crossfader, per-deck EQ, filter, post-fader Echo send, stem gains (for `STEM_BLEND` / `STEM_DRUM_BRIDGE`), tempo ramp ratio, and pitch offset.
  - **`COMPLETED`:** At `p >= 1.0`:
    - Pauses `outDeck`, clears `outDeck` loop & FX, resets `outDeck` EQ/filter/stems/tempo-override to neutral, and calls `clearWindowedStemsIfInternal()` on both decks.
    - Transfers Master role to `inDeck`.
    - Disengages sync on `inDeck` and sets its tempo ratio cleanly to `1.0f` (`tempoSlider = 0`).
    - Leaves crossfader fully on `inDeck`'s side (`0.0` or `1.0`).
    - Retains `inGainTrim` and `inPitchSemiTones` until the next track load on that deck (our call: prevents an abrupt loudness jump or 1-semitone pitch snap right after the transition finishes). When `inPitchSemiTones != 0`, the deck header shows a compact tappable `±1st` badge that resets pitch back to `0st` on demand, and `AutoMixPlanner` uses the shifted effective Camelot key for any follow-up `B → A` mix.
    - Sets state to `COMPLETED`.
- **Exact Automation Curves (evaluated in `automix_engine.h`):**
  - **`STEM_BLEND`:**
    - `p 0.00..0.25` (Bars 1–4): fade crossfader to `0.5`, incoming Drums `0 → 0.85`.
    - `p 0.25..0.50` (Bars 5–8): outgoing Vocals `1 → 0`, outgoing Drums `1 → 0.35`, incoming Drums `0.85 → 1.0`, incoming Other `0 → 0.65`.
    - `p 0.48..0.52` (Bar 9 midpoint): crisp Bass Swap (outgoing Bass `1 → 0`, incoming Bass `0 → 1`).
    - `p 0.50..0.85` (Bars 9–14): incoming Vocals `0 → 1`, incoming Other `0.65 → 1.0`, outgoing Drums/Other `→ 0`, gentle outgoing HPF `0.50 → 0.72`.
    - `p 0.85..1.00` (Bars 15–16): finish crossfader to incoming side.
  - **`STEM_DRUM_BRIDGE`:**
    - `p 0.00..0.35`: fade outgoing Vocals+Other `1 → 0` with light Echo (`0.35`), bring incoming Drums `0 → 1`.
    - `p 0.35..0.55`: Bass Swap on midpoint bar.
    - `p 0.55..1.00`: fade outgoing Drums `1 → 0`, bloom incoming Other+Vocals `0 → 1`.
  - **`EQ_BASS_SWAP`:**
    - Smooth crossfader `out → in`.
    - `p 0.00..0.48`: incoming Low killed (`0.0`), Mid `0.25 → 0.50`, High `0.30 → 0.50`.
    - `p 0.48..0.52`: crisp Bass Swap (outgoing Low `0.50 → 0.0`, incoming Low `0.0 → 0.50`).
    - `p 0.52..1.00`: outgoing Mid/High `0.50 → 0.15` + gentle HPF `0.50 → 0.72`.
  - **`ECHO_OUT`:**
    - `p 0.00..0.75`: outgoing 1/2-beat Echo wet `0 → 0.65` (feedback `0.58`) + HPF `0.50 → 0.78`.
    - At `p = 0.75`: start incoming deck cleanly at `inStartFrame` (natural BPM) and cut outgoing channel into incoming while outgoing post-fader Echo tail rings out through `p 0.75..1.00`.
- **Expanded Telemetry (`TELEMETRY_SIZE = 37`):** Reports `autoMixState`, `autoMixProgress`, live `crossfader`, `outEqLow`, `inEqLow`, `outFilter`, `inFilter`, and `outEchoWet` so the 60Hz Compose UI mirrors every automated move smoothly.
- **Manual Override (`nativeCancelAutoMix()`):** Immediately transitions to `IDLE`, stops modifying parameters, clears `autoTempoOverride`, clears `outLoopRescue` if AutoMix enabled it, calls `clearWindowedStemsIfInternal()` on both decks (restoring any pre-existing manual full-track stem gains/mutes/solos), resets `inPitchSemiTones` to `0.0f` if cancelled while still `ARMED` (retains it if cancelled mid-`RUNNING` to avoid a sudden audible snap), smoothly clears any active AutoMix FX send, and leaves both decks playing under full user control.

### 5.5 Phone UI & Waveform Integration
- **Idle footprint:** Single compact **`✦ AUTO MIX`** pill beside `PLAY A+B` in Portrait `PlayBothStrip` (and **`✦ AUTO`** beside `PLAY A+B` in Landscape center mixer `topSlot`).
- **Active `AutoMixBar`** (rendered only while previewing, preparing stems, armed, or running):
  - **Row 1:** Direction + recipe summary (e.g., `A → B · 16-bar Stem Blend · 118→126 BPM · 8A→9A · +1.2 dB`) + slim live progress bar when preparing stem windows or executing the mix.
  - **Row 2:** `▶ MIX NOW` (jumps outgoing deck to `max(0, outStartFrame - 4 bars)`, starts playback, arms transition), `⏱ ARM` (keeps current playhead, triggers at `outStartFrame`), `Style` cycle (`Auto` / `Stem` / `EQ` / `Echo`), `Stems` toggle (`ON` / `OFF`, opens `StemModelSetupSheet` if model missing), `-8b` / `+8b` mix-out phrase nudge buttons, and `✕` cancel/close button.
- **Waveform Overlay (`ParallelWaveformView.kt`):** Translucent transition zone highlights (`[outStartFrame..outEndFrame]` and `[inStartFrame..inEndFrame]`) on both slim `OverviewSeekStrip`s and zoomed `ZoomedDeckWaveform`s with subtle `OUT` / `IN` markers.

---

## 6. Decisions Left to the Builder
- Exact binary serialization format for `filesDir/structure/<trackHash>.struct`.
- Exact Compose spacing/styling tokens inside `AutoMixBar` within the existing `MixDeckColors` dark club palette.
- Exact C++ per-sample smoothing coefficient for `autoGainTrim_` and crossfader/EQ ramps (must be click-free and zero-alloc).
- Exact unit test fixtures and synthetic audio waveforms for `TrackStructureAnalyzer` and `AutoMixPlanner`.

---

## 7. Verification Strategy
- JVM unit tests covering `CamelotWheel`, `TrackStructureAnalyzer`, `AutoMixPlanner`, and windowed `OverlapAddProcessor`.
- Full `.\gradlew.bat testDebugUnitTest assembleDebug` build check.
- Live device verification on connected Pixel 10 Pro:
  - Fast EQ transition (`A → B`).
  - Windowed AI Stem transition (`STEM_BLEND`).
  - Manual override mid-transition.
  - Live WAV recording spanning an AutoMix transition.
  - Portrait and Landscape visual inspection screenshots.
