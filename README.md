# MixDeck

An ad-free, subscription-free Android two-deck DJ mixing app built with Kotlin, Jetpack Compose, and a native C++20 low-latency audio engine (Google Oboe + SoundTouch WSOLA), featuring on-device AI 4-stem separation via ONNX Runtime.

## Direct APK Download

- **Latest release:** [github.com/imediax/mixdeck/releases/latest](https://github.com/imediax/mixdeck/releases/latest)
- **v1.0.1 (`arm64-v8a`):** [MixDeck-v1.0.1-arm64.apk](https://github.com/imediax/mixdeck/releases/download/v1.0.1/MixDeck-v1.0.1-arm64.apk)

Requires Android 10 (API 29) or newer on an `arm64-v8a` device.

## Features

- **Pitch-Locked Dual-Deck Playback:** Real-time SoundTouch WSOLA time-stretching per deck (Key Lock ON by default, toggleable for vinyl pitch-shift) over a lock-free Google Oboe (AAudio / OpenSL ES) stream, plus a dedicated **`PLAY A+B` / `PAUSE A+B`** dual-deck launch button.
- **Beat-Grid & Camelot Key Analyzer:** Decimal-accurate BPM detection, downbeat estimation, Camelot harmonic key detection, and 3-band waveform peaks cached locally in Room.
- **60/120fps Parallel Waveforms:** Vertically stacked frequency-colored scrolling waveforms (bass, mids, highs) with beat-grid lines, bar numbers, hot cue flags, loop regions, pinch-to-zoom, and slim full-track overview seek strips above Deck A and below Deck B.
- **Tactile Jog Wheels & Sync:** Concentric vinyl platters (scratch on inner wheel, pitch-bend nudge on outer rim), adjustable tempo range (`±8%`, `±16%`, `±50%`), BPM Sync, phase-aligned Beat-Grid Sync, and a manual Beat-Grid Edit Drawer (tap tempo, `±5ms` / `±25ms` nudge, `SET 1`, `÷2` / `×2` BPM).
- **Mixer, Pads, FX & Recording:**
  - 3-band full-kill EQ (Linkwitz-Riley 4th-order at 250 / 2500 Hz) + bipolar resonant LPF/HPF filter per deck
  - 3 selectable crossfader curves and soft-knee master limiter
  - 4 hot cues per track and beat-synced auto-loops (`1/4` to `8` bars)
  - 4 live FX (**Echo**, **Flanger**, **Reverb**, slip-mode **Beat Roll**) with XY touch pad and Latch mode
  - Lock-free master **WAV / AAC** mix recorder exporting directly to `Music/MixDeck/`
- **On-Device AI Stem Separation:** Split local MP3/WAV tracks into **Vocals**, **Drums**, **Bass**, and **Other** stems using ONNX Runtime Mobile (`htdemucs_fp16weights.onnx`, XNNPACK acceleration on Android 15+ with automatic CPU fallback), cached locally and hot-swapped live into the active C++ deck in phase with playback. Includes simultaneous dual-deck stem controls in Portrait mode.
- **Local Folder Browser:** Storage Access Framework (`ACTION_OPEN_DOCUMENT_TREE`) picker with instant large-folder listing (zero per-file blocking metadata reads), recursive subfolder navigation, search, and sorting by BPM, Key, Title, or Date Added. Supports **MP3, WAV, M4A/AAC, FLAC, and OGG/Opus** (including fragmented DASH MP4 / HE-AAC files saved with `.mp3` extensions).

## AI Stem Model Setup

The ~158 MB HTDemucs ONNX model is downloaded separately so the APK stays lightweight. Open the **Stems** setup sheet in the app to choose either option:

1. **One-tap in-app download** (automatically verified with SHA-256).
2. **Manual local import** via Android's file picker if you already downloaded the `.onnx` file.

Model details:
- **File:** `htdemucs_fp16weights.onnx` (`165,612,636` bytes)
- **URL:** `https://huggingface.co/StemSplitio/htdemucs-onnx/resolve/main/htdemucs_fp16weights.onnx`
- **SHA-256:** `d05c269d0178d2a72ad484b10b11dd370193fc923201c3b27a99f848745db70a`

## Building Locally

### Prerequisites
- JDK 17+
- Android SDK Platform 36 (`compileSdk = 36`, `targetSdk = 35`, `minSdk = 29`)
- Android NDK `28.2.13676358`
- CMake `3.22.1`

Google Oboe (`1.11.2`) and SoundTouch (`2.4.1`) are vendored directly under `app/src/main/cpp/third_party/`, so the native engine builds out of the box.

### Debug Build
```bash
./gradlew assembleDebug testDebugUnitTest
```

### Signed Release Build (`arm64-v8a`, R8 minified)
Create an untracked `keystore.properties` in the repository root (or export `MIXDECK_KEYSTORE_PATH`, `MIXDECK_KEYSTORE_PASSWORD`, `MIXDECK_KEY_ALIAS`, and `MIXDECK_KEY_PASSWORD`):

```properties
storeFile=/path/to/your-release.jks
storePassword=your-store-password
keyAlias=your-key-alias
keyPassword=your-key-password
```

Then run:
```bash
./gradlew assembleRelease
```

The signed APK is written to `app/build/outputs/apk/release/app-release.apk`. Without signing credentials, Gradle produces an unsigned release APK.

## Architecture Overview

- `app/src/main/cpp/` — Native C++20 DSP engine (`audio_engine`, `deck_engine`, `pcm_mmap_source`, `spsc_ring_buffer`, `dsp_filters`, `dsp_fx`, `jni_bridge`) with zero allocations or mutex locks inside Oboe's `onAudioReady` callback.
- `app/src/main/kotlin/com/mixdeck/dj/audio/` — JNI bridge, tempo/sync math, audio focus, foreground service, and WAV/AAC recording writers.
- `app/src/main/kotlin/com/mixdeck/dj/analysis/` — `MediaCodec` PCM decoder + resampler, FFT, waveform peak extractor, beat-grid analyzer, and Camelot key analyzer.
- `app/src/main/kotlin/com/mixdeck/dj/stems/` — Model manager, stem cache, overlap-add processor, and ONNX Runtime HTDemucs runner.
- `app/src/main/kotlin/com/mixdeck/dj/data/` — Room database, DAOs, SAF folder scanner, and track repository.
- `app/src/main/kotlin/com/mixdeck/dj/ui/` — Jetpack Compose Portrait & Landscape screens, parallel waveforms, jog wheels, beat-grid editor, mixer, hot cues/loops, live FX pad, stem mixer strip, and folder browser.
