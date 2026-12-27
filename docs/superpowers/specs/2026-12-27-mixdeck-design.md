# MixDeck — Android Two-Deck DJ Mixing App Design Specification

**Date:** 2026-12-27  
**Status:** Approved by User  
**Target Project Path:** `C:\Users\caleb\.gemini\antigravity\scratch\mixdeck`  
**Package / App ID:** `com.mixdeck.dj`

## 1. Intent & Why

Build a personal, ad-free, subscription-free Android phone two-deck DJ mixing application sideloaded onto the user's Android phone so they can pick two local MP3 or WAV tracks and mix them smoothly without paywalls, ads, accounts, or cloud lock-in.

Combines:
- Local folder workflow of *djay* (Storage Access Framework directory picking and recursive subfolder browsing)
- Decimal-accurate beat-grid sync of *Cross DJ* (`126.04 BPM`, downbeat alignment, manual grid nudging/halving/doubling)
- Live performance pads and FX of *edjing Mix* (hot cues, beat-synced auto-loops, live FX XY pad, live mix recording)
- Pitch-preserving time-stretching (Key Lock ON by default) so vocals never sound chipmunked or sluggish when syncing different BPMs
- On-device AI 4-stem separation (Vocals, Drums, Bass, Other) with phase-locked clickless hot-swap

## 2. Goals, Non-Goals & Anti-Goals

- **Goals:** Simultaneous dual-deck MP3/WAV playback via Google Oboe + SoundTouch 2.4.1; Key Lock ON by default (`±8%`, `±16%`, `±50%`); Room-cached BPM, downbeat, Camelot key, and 3-band waveform peaks; 60/120fps stacked parallel waveforms with slim overview seek strips in phone portrait & landscape; 3-band full-kill EQ, resonant LPF/HPF filter, 3-curve crossfader, 4 hot cues, beat-synced auto-loops (`1/4..8` bars), 4 live FX (Echo, Flanger, Reverb, Slip-mode Beat Roll), lock-free WAV/AAC master recorder; real ONNX Runtime HTDemucs 4-stem separation with one-tap download + SAF `.onnx` import.
- **Non-Goals:** Streaming services, MIDI/DVS hardware, split-mono/multi-channel USB headphone cueing, cloud accounts, ads, tablet-specific layouts.
- **Anti-Goals:** Zero stubbed/fake audio or EQ-faked stems; zero heap allocations, locks, file I/O, or JNI calls inside `AudioEngine::onAudioReady`; no chipmunked vocals under Key Lock; no OOM crashes on long tracks with stems.

## 3. Verified Toolchain & Model Spec

- `minSdk = 29`, `targetSdk = 35`, `compileSdk = 36`, ABIs `arm64-v8a` & `x86_64`.
- Gradle `9.1.0`, AGP `9.0.1` (built-in Kotlin, no `kotlin-kapt`), KSP `2.3.16`, Hilt `2.61`, Room `2.8.5`, NDK `28.2.13676358`, CMake `3.22.1`, `ANDROID_STL=c++_shared`, `prefab = true`.
- Google Oboe `1.11.2`, SoundTouch `2.4.1` (vendored from Codeberg), ONNX Runtime Android `1.32.0`.
- Model (`StemSplitio/htdemucs-onnx`): `htdemucs_fp16weights.onnx` (`165,612,636` bytes, SHA-256 `d05c269d0178d2a72ad484b10b11dd370193fc923201c3b27a99f848745db70a`), URL `https://huggingface.co/StemSplitio/htdemucs-onnx/resolve/main/htdemucs_fp16weights.onnx`, input `"mix"` `[1, 2, 343980]` float32 44.1 kHz, output `"stems"` `[1, 4, 2, 343980]` float32 in order `[drums, bass, other, vocals]`.

## 4. Architecture (Option A — Memory-Mapped PCM Cache + Feeder Thread + HTDemucs FP16 ONNX)

Single `:app` Gradle module with strict package boundaries (`model`, `audio`, `analysis`, `stems`, `data`, `ui`) + native C++20 engine (`app/src/main/cpp/`).

### User-Confirmed Phone Ergonomics (Option 1)
- **Portrait `STEMS` tab:** Both decks shown simultaneously as two compact rows (Deck A over Deck B) for live two-finger stem mixing (`Vocals / Drums / Bass / Other`, `ACA`, `INST`, `Split Stems` progress ring). `PADS`, `FX`, and `GRID` use an `A | B` toggle.
- **Full-Track Overview Seek Strips:** Slim ~14dp full-track overview bars directly above Deck A and below Deck B's zoomed stacked waveforms in both portrait and landscape.
- **Live FX:** Independent FX slot per deck (or Master target), post-fader wet return for Echo & Reverb, XY touch pad with Latch, Slip-mode Beat Roll.
- **Sync:** Selectable `BPM` vs `GRID` (default `GRID`) + tappable `MASTER` badge with auto-handoff; nearest-beat snap when playing / downbeat snap when starting paused; `±0.5%` continuous micro-nudge; overrides slider range up to `±50%` with octave folding.
- **Cue/Hot Cues/Loops:** Standard DJ hold-to-preview `CUE`, 4 Room-persisted hot cues (long-press to clear), beat-quantized when `GRID` sync active.
- **Background & Audio Focus:** ForegroundService (`mediaPlayback|dataSync`); pauses on permanent focus loss, calls, or `ACTION_AUDIO_BECOMING_NOISY`; ignores transient notification ducking.
- **Model Validation:** Exact SHA-256 on in-app download; tensor-signature validation on manual SAF `.onnx` import.
