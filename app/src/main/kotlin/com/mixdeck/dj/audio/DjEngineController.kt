package com.mixdeck.dj.audio

import android.content.Context
import android.net.Uri
import android.util.Log
import com.mixdeck.dj.analysis.MediaCodecAudioDecoder
import com.mixdeck.dj.data.TrackRepository
import com.mixdeck.dj.di.AppScope
import com.mixdeck.dj.di.IoDispatcher
import com.mixdeck.dj.model.AudioConstants
import com.mixdeck.dj.model.AutoMixPhase
import com.mixdeck.dj.model.BeatGrid
import com.mixdeck.dj.model.CrossfaderCurve
import com.mixdeck.dj.model.DeckId
import com.mixdeck.dj.model.DeckState
import com.mixdeck.dj.model.DjSessionState
import com.mixdeck.dj.model.FxSlotState
import com.mixdeck.dj.model.FxType
import com.mixdeck.dj.model.PitchRange
import com.mixdeck.dj.model.StemId
import com.mixdeck.dj.model.StemSeparationState
import com.mixdeck.dj.model.SyncMode
import com.mixdeck.dj.model.TrackMetadata
import com.mixdeck.dj.model.WaveformPeaks
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DjEngineController @Inject constructor(
    @ApplicationContext private val context: Context,
    private val nativeEngine: NativeAudioEngine,
    private val decoder: MediaCodecAudioDecoder,
    private val repository: TrackRepository,
    private val audioFocusHandler: AudioFocusHandler,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    @AppScope private val appScope: CoroutineScope,
) {
    private val _session = MutableStateFlow(DjSessionState())
    val session: StateFlow<DjSessionState> = _session.asStateFlow()

    private var telemetryJob: Job? = null
    private var engineInitialized = false
    private val telemetryBuf = DoubleArray(NativeAudioEngine.TELEMETRY_SIZE)

    private var onAutoMixTelemetry: ((Int, Float) -> Unit)? = null
    private var onAutoMixManualOverride: ((String) -> Unit)? = null
    private var onDeckTrackReplaced: ((DeckId) -> Unit)? = null

    fun setAutoMixListeners(
        onTelemetry: (Int, Float) -> Unit,
        onManualOverride: (String) -> Unit,
        onDeckTrackReplaced: (DeckId) -> Unit,
    ) {
        onAutoMixTelemetry = onTelemetry
        onAutoMixManualOverride = onManualOverride
        this.onDeckTrackReplaced = onDeckTrackReplaced
    }

    fun startEngine() {
        if (engineInitialized) {
            nativeEngine.startStream()
            return
        }
        audioFocusHandler.start {
            pauseDeck(DeckId.A)
            pauseDeck(DeckId.B)
        }
        engineInitialized = nativeEngine.init()
        nativeEngine.setMasterDeck(0)
        nativeEngine.setSyncMode(_session.value.mixer.syncMode.id)
        nativeEngine.setCrossfader(_session.value.mixer.crossfader)
        nativeEngine.setCrossfaderCurve(_session.value.mixer.crossfaderCurve.id)
        nativeEngine.setChannelVolume(0, _session.value.deckA.channelVolume)
        nativeEngine.setChannelVolume(1, _session.value.deckB.channelVolume)
        nativeEngine.setKeyLock(0, true)
        nativeEngine.setKeyLock(1, true)
        startTelemetryLoop()
    }

    fun shutdownEngine() {
        telemetryJob?.cancel()
        telemetryJob = null
        audioFocusHandler.release()
        PlaybackForegroundService.stop(context)
        if (engineInitialized) {
            nativeEngine.release()
            engineInitialized = false
        }
    }

    private fun startTelemetryLoop() {
        telemetryJob?.cancel()
        telemetryJob = appScope.launch {
            while (isActive) {
                nativeEngine.readTelemetry(telemetryBuf)
                val recordingFrames = telemetryBuf[28].toLong()
                val recElapsedMs = (recordingFrames * 1000L) / AudioConstants.SAMPLE_RATE
                val amState = telemetryBuf[29].toInt()
                val amProgress = telemetryBuf[30].toFloat()
                val amCrossfader = telemetryBuf[31].toFloat()
                val amOutEqLow = telemetryBuf[32].toFloat()
                val amInEqLow = telemetryBuf[33].toFloat()
                val amOutFilter = telemetryBuf[34].toFloat()
                val amInFilter = telemetryBuf[35].toFloat()
                val amOutEchoWet = telemetryBuf[36].toFloat()

                _session.update { state ->
                    var nextA = applyTelemetry(state.deckA, 0, telemetryBuf[26].toFloat())
                    var nextB = applyTelemetry(state.deckB, 12, telemetryBuf[27].toFloat())
                    var nextMixer = state.mixer.copy(
                        masterVuLeft = telemetryBuf[24].toFloat(),
                        masterVuRight = telemetryBuf[25].toFloat(),
                    )
                    val plan = state.autoMix.plan
                    if (amState == AutoMixPhase.RUNNING.engineId && plan != null) {
                        nextMixer = nextMixer.copy(crossfader = amCrossfader)
                        val echoOn = amOutEchoWet > 0.005f
                        if (plan.outDeckId == DeckId.A) {
                            nextA = nextA.copy(
                                eqLow = amOutEqLow,
                                filterValue = amOutFilter,
                                fx = applyAutoMixEchoTelemetry(nextA.fx, amOutEchoWet),
                            )
                            nextB = nextB.copy(eqLow = amInEqLow, filterValue = amInFilter)
                        } else {
                            nextB = nextB.copy(
                                eqLow = amOutEqLow,
                                filterValue = amOutFilter,
                                fx = applyAutoMixEchoTelemetry(nextB.fx, amOutEchoWet),
                            )
                            nextA = nextA.copy(eqLow = amInEqLow, filterValue = amInFilter)
                        }
                    }
                    state.copy(
                        deckA = nextA,
                        deckB = nextB,
                        mixer = nextMixer,
                        recording = if (state.recording.isRecording) {
                            state.recording.copy(elapsedMs = recElapsedMs)
                        } else state.recording,
                    )
                }
                onAutoMixTelemetry?.invoke(amState, amProgress)
                delay(16L) // ~60Hz UI state updates
            }
        }
    }

    private fun applyTelemetry(deck: DeckState, base: Int, peak: Float): DeckState {
        val playhead = telemetryBuf[base + 0].toLong()
        val total = telemetryBuf[base + 1].toLong()
        val cue = telemetryBuf[base + 2].toLong()
        val playing = telemetryBuf[base + 3] > 0.5
        val stemsActive = telemetryBuf[base + 4] > 0.5
        val loopActive = telemetryBuf[base + 5] > 0.5
        val loopStart = telemetryBuf[base + 6].toLong()
        val loopEnd = telemetryBuf[base + 7].toLong()
        val effRatio = telemetryBuf[base + 8].toFloat()
        val effBpm = telemetryBuf[base + 9]
        val beatPhase = telemetryBuf[base + 10].toFloat()
        val barBeat = telemetryBuf[base + 11].toInt()
        return deck.copy(
            playheadFrame = playhead,
            totalFrames = if (total > 0L) total else deck.totalFrames,
            cueFrame = cue,
            isPlaying = playing,
            effectiveRatio = effRatio,
            effectiveBpm = effBpm,
            beatPhase = beatPhase,
            barBeatIndex = barBeat,
            vuLeft = peak,
            vuRight = peak,
            stems = deck.stems.copy(active = stemsActive),
            loop = deck.loop.copy(
                active = loopActive,
                startFrame = loopStart,
                endFrame = loopEnd,
            ),
        )
    }

    fun loadTrack(deckId: DeckId, track: TrackMetadata, onLoaded: ((TrackMetadata, File, Long) -> Unit)? = null) {
        if (!engineInitialized) startEngine()
        updateDeck(deckId) {
            it.copy(
                track = track,
                isLoading = true,
                loadError = null,
                isPlaying = false,
                isSynced = false,
                pitchSemiTones = 0f,
                autoGainTrim = 1f,
                stems = it.stems.copy(
                    stemsAvailable = false,
                    active = false,
                    separationState = StemSeparationState.Idle,
                ),
            )
        }
        nativeEngine.setDeckSync(deckId.index, false)
        nativeEngine.setPitchSemiTones(deckId.index, 0f)
        nativeEngine.setAutoGainTrim(deckId.index, 1f)
        onDeckTrackReplaced?.invoke(deckId)

        appScope.launch {
            try {
                val otherHash = _session.value.deck(deckId.opposite()).track?.trackHash
                decoder.pinHashes(setOfNotNull(track.trackHash, otherHash))

                val decoded = withContext(ioDispatcher) {
                    decoder.decodeToCanonicalPcm(
                        uri = Uri.parse(track.uriString),
                        trackHash = track.trackHash,
                        displayName = track.title,
                    )
                }

                val ok = withContext(ioDispatcher) {
                    nativeEngine.loadTrackPcm(deckId.index, decoded.pcmFile.absolutePath)
                }
                if (!ok) {
                    throw IllegalStateException("Native audio engine could not open decoded track")
                }

                // Restore slider/pitch/keyLock/grid settings onto native engine
                val cur = _session.value.deck(deckId)
                nativeEngine.setPitchRange(deckId.index, cur.pitchRange.percent)
                nativeEngine.setTempoSlider(deckId.index, cur.tempoSlider)
                nativeEngine.setKeyLock(deckId.index, cur.keyLock)

                val cachedAnalysis = repository.getAnalysis(track.trackHash)
                val bpm = cachedAnalysis?.bpm ?: track.bpm ?: 0.0
                val downbeat = cachedAnalysis?.downbeatFrame ?: track.downbeatFrame
                val grid = if (bpm > 0.0) BeatGrid(bpm, downbeat, cachedAnalysis?.isUserEditedGrid ?: false) else null
                nativeEngine.setBeatGrid(deckId.index, bpm, downbeat)

                val hotCues = repository.getHotCues(track.trackHash)
                val enrichedTrack = track.copy(
                    pcmCachePath = decoded.pcmFile.absolutePath,
                    durationMs = (decoded.totalFrames * 1000L) / AudioConstants.SAMPLE_RATE,
                    bpm = if (bpm > 0.0) bpm else null,
                    downbeatFrame = downbeat,
                    isUserEditedGrid = cachedAnalysis?.isUserEditedGrid ?: false,
                    camelotKey = cachedAnalysis?.camelotKey ?: track.camelotKey,
                    musicalKey = cachedAnalysis?.musicalKey ?: track.musicalKey,
                    peaksFilePath = cachedAnalysis?.peaksFilePath,
                )

                updateDeck(deckId) {
                    it.copy(
                        track = enrichedTrack,
                        isLoading = false,
                        loadError = null,
                        totalFrames = decoded.totalFrames,
                        playheadFrame = 0L,
                        cueFrame = 0L,
                        beatGrid = grid,
                        effectiveBpm = bpm,
                        hotCues = hotCues,
                        waveform = null,
                    )
                }
                onLoaded?.invoke(enrichedTrack, decoded.pcmFile, decoded.totalFrames)
            } catch (t: Throwable) {
                Log.e("MixDeckEngine", "Failed to load '${track.title}' on Deck ${deckId.name}", t)
                val friendlyMsg = if (isOutOfSpace(t)) {
                    "Storage full — free up space on device"
                } else {
                    t.message ?: "Failed to load track"
                }
                updateDeck(deckId) {
                    it.copy(
                        isLoading = false,
                        loadError = friendlyMsg,
                    )
                }
                postStatus("Load failed: $friendlyMsg")
            }
        }
    }

    fun togglePlayBoth() {
        if (!engineInitialized) startEngine()
        val state = _session.value
        val aLoaded = state.deckA.track != null && !state.deckA.isLoading
        val bLoaded = state.deckB.track != null && !state.deckB.isLoading
        if (!aLoaded && !bLoaded) {
            postStatus("Load tracks onto Deck A & B first")
            return
        }
        val bothPlaying = (!aLoaded || state.deckA.isPlaying) && (!bLoaded || state.deckB.isPlaying) &&
            (state.deckA.isPlaying || state.deckB.isPlaying)
        if (bothPlaying) {
            val am = state.autoMix
            if (am.phase == AutoMixPhase.ARMED || am.phase == AutoMixPhase.RUNNING) {
                onAutoMixManualOverride?.invoke("Paused both decks")
            }
            nativeEngine.pauseBoth()
            _session.update { s ->
                s.copy(
                    deckA = s.deckA.copy(isPlaying = false),
                    deckB = s.deckB.copy(isPlaying = false),
                )
            }
            updateForegroundServiceState()
        } else {
            // If synced in GRID mode and starting from paused, align slave to master bar downbeat first
            if (state.mixer.syncMode == SyncMode.GRID && aLoaded && bLoaded) {
                if (state.deckB.isSynced && !state.deckB.isPlaying) {
                    alignSlaveToMaster(DeckId.B, alignToBar = true)
                } else if (state.deckA.isSynced && !state.deckA.isPlaying) {
                    alignSlaveToMaster(DeckId.A, alignToBar = true)
                }
            }
            nativeEngine.playBoth()
            _session.update { s ->
                s.copy(
                    deckA = if (aLoaded) s.deckA.copy(isPlaying = true) else s.deckA,
                    deckB = if (bLoaded) s.deckB.copy(isPlaying = true) else s.deckB,
                )
            }
            updateForegroundServiceState()
        }
    }

    fun togglePlayPause(deckId: DeckId) {
        if (!engineInitialized) startEngine()
        val deck = _session.value.deck(deckId)
        if (deck.track == null || deck.isLoading) return
        if (deck.isPlaying) {
            pauseDeck(deckId)
        } else {
            // If syncing in GRID mode and starting from pause/cue, align to master bar downbeat
            if (deck.isSynced && _session.value.mixer.syncMode == SyncMode.GRID) {
                alignSlaveToMaster(deckId, alignToBar = true)
            }
            nativeEngine.play(deckId.index)
            updateDeck(deckId) { it.copy(isPlaying = true) }
            updateForegroundServiceState()
        }
    }

    fun playDeck(deckId: DeckId) {
        if (!engineInitialized) startEngine()
        val deck = _session.value.deck(deckId)
        if (deck.track == null || deck.isLoading) return
        nativeEngine.play(deckId.index)
        updateDeck(deckId) { it.copy(isPlaying = true) }
        updateForegroundServiceState()
    }

    fun resetPitchSemiTones(deckId: DeckId) {
        nativeEngine.setPitchSemiTones(deckId.index, 0f)
        updateDeck(deckId) { it.copy(pitchSemiTones = 0f) }
        postStatus("Deck ${deckId.name} pitch reset to 0st")
    }

    fun pauseDeck(deckId: DeckId) {
        val am = _session.value.autoMix
        if ((am.phase == AutoMixPhase.ARMED || am.phase == AutoMixPhase.RUNNING) &&
            (deckId == am.plan?.outDeckId || (am.phase == AutoMixPhase.RUNNING && deckId == am.plan?.inDeckId))
        ) {
            onAutoMixManualOverride?.invoke("Deck ${deckId.name} paused")
        }
        nativeEngine.pause(deckId.index)
        updateDeck(deckId) { it.copy(isPlaying = false) }
        // Auto-handoff Master if paused deck was Master and opposite deck is playing
        val state = _session.value
        val opposite = deckId.opposite()
        if (state.deck(deckId).isMaster && state.deck(opposite).isPlaying) {
            setMasterDeck(opposite)
        }
        updateForegroundServiceState()
    }

    private val cuePreviewActive = booleanArrayOf(false, false)

    fun onCueDown(deckId: DeckId) {
        val deck = _session.value.deck(deckId)
        if (deck.track == null || deck.isLoading) return
        if (deck.isPlaying) {
            val am = _session.value.autoMix
            if ((am.phase == AutoMixPhase.ARMED && deckId == am.plan?.outDeckId) ||
                (am.phase == AutoMixPhase.RUNNING && (deckId == am.plan?.outDeckId || deckId == am.plan?.inDeckId))
            ) {
                onAutoMixManualOverride?.invoke("CUE pressed on Deck ${deckId.name}")
            }
            // Standard DJ CUE: tap while playing returns to cue point and pauses
            nativeEngine.setCuePreview(deckId.index, false)
            cuePreviewActive[deckId.index] = false
            updateDeck(deckId) { it.copy(isPlaying = false, playheadFrame = it.cueFrame) }
            updateForegroundServiceState()
        } else {
            val nearCue = kotlin.math.abs(deck.playheadFrame - deck.cueFrame) <= (AudioConstants.SAMPLE_RATE / 20)
            if (nearCue) {
                // Hold to preview from cue point
                cuePreviewActive[deckId.index] = true
                nativeEngine.setCuePreview(deckId.index, true)
                updateDeck(deckId) { it.copy(isPlaying = true) }
            } else {
                // Set new cue point at current paused position
                nativeEngine.setCueFrame(deckId.index, deck.playheadFrame)
                updateDeck(deckId) { it.copy(cueFrame = it.playheadFrame) }
            }
        }
    }

    fun onCueUp(deckId: DeckId) {
        if (cuePreviewActive[deckId.index]) {
            cuePreviewActive[deckId.index] = false
            nativeEngine.setCuePreview(deckId.index, false)
            updateDeck(deckId) { it.copy(isPlaying = false, playheadFrame = it.cueFrame) }
            updateForegroundServiceState()
        }
    }

    fun setScratchState(deckId: DeckId, touching: Boolean, velocityRatio: Float) {
        nativeEngine.setScratchState(deckId.index, touching, velocityRatio)
    }

    fun setPitchBend(deckId: DeckId, nudgeRatio: Float) {
        nativeEngine.setPitchBend(deckId.index, nudgeRatio)
    }

    fun updateBeatGridLive(deckId: DeckId, newBpm: Double, newDownbeatFrame: Long, saveToDb: Boolean) {
        val deck = _session.value.deck(deckId)
        val clampedBpm = newBpm.coerceIn(40.0, 260.0)
        val clampedDownbeat = newDownbeatFrame.coerceAtLeast(0L)
        val grid = BeatGrid(bpm = clampedBpm, downbeatFrame = clampedDownbeat, isUserEdited = true)
        nativeEngine.setBeatGrid(deckId.index, clampedBpm, clampedDownbeat)
        updateDeck(deckId) {
            it.copy(
                beatGrid = grid,
                effectiveBpm = clampedBpm * it.effectiveRatio.toDouble(),
                track = it.track?.copy(bpm = clampedBpm, downbeatFrame = clampedDownbeat, isUserEditedGrid = true),
            )
        }
        if (saveToDb) {
            val track = deck.track ?: return
            appScope.launch {
                repository.updateBeatGrid(track.trackHash, clampedBpm, clampedDownbeat, isUserEdited = true, fallbackTrack = track)
                postStatus("Deck ${deckId.name} grid saved (${"%.2f".format(clampedBpm)} BPM)")
            }
        }
    }

    fun seekFrame(deckId: DeckId, frame: Long) {
        val am = _session.value.autoMix
        if ((am.phase == AutoMixPhase.ARMED || am.phase == AutoMixPhase.RUNNING) &&
            (deckId == am.plan?.outDeckId || (am.phase == AutoMixPhase.RUNNING && deckId == am.plan?.inDeckId))
        ) {
            onAutoMixManualOverride?.invoke("Deck ${deckId.name} sought")
        }
        seekFrameInternalForAutoMix(deckId, frame)
    }

    fun seekFrameInternalForAutoMix(deckId: DeckId, frame: Long) {
        val deck = _session.value.deck(deckId)
        val clamped = frame.coerceIn(0L, (deck.totalFrames - 1L).coerceAtLeast(0L))
        nativeEngine.seekFrame(deckId.index, clamped)
        updateDeck(deckId) { it.copy(playheadFrame = clamped) }
    }

    fun setTempoSlider(deckId: DeckId, value: Float) {
        val clamped = value.coerceIn(-1f, 1f)
        val deck = _session.value.deck(deckId)
        // Moving slave pitch slider manually disengages sync
        if (deck.isSynced) {
            nativeEngine.setDeckSync(deckId.index, false)
        }
        nativeEngine.setTempoSlider(deckId.index, clamped)
        updateDeck(deckId) {
            it.copy(
                tempoSlider = clamped,
                isSynced = false,
                effectiveRatio = TempoSyncMath.sliderToRatio(clamped, it.pitchRange).toFloat(),
            )
        }
    }

    fun setPitchRange(deckId: DeckId, range: PitchRange) {
        nativeEngine.setPitchRange(deckId.index, range.percent)
        updateDeck(deckId) { it.copy(pitchRange = range) }
    }

    fun toggleKeyLock(deckId: DeckId) {
        val next = !_session.value.deck(deckId).keyLock
        nativeEngine.setKeyLock(deckId.index, next)
        updateDeck(deckId) { it.copy(keyLock = next) }
    }

    fun setChannelVolume(deckId: DeckId, volume: Float) {
        val v = volume.coerceIn(0f, 1.5f)
        nativeEngine.setChannelVolume(deckId.index, v)
        updateDeck(deckId) { it.copy(channelVolume = v) }
    }

    fun setEq(deckId: DeckId, low: Float, mid: Float, high: Float) {
        val l = low.coerceIn(0f, 1f)
        val m = mid.coerceIn(0f, 1f)
        val h = high.coerceIn(0f, 1f)
        nativeEngine.setEq(deckId.index, l, m, h)
        updateDeck(deckId) { it.copy(eqLow = l, eqMid = m, eqHigh = h) }
    }

    fun toggleEqKill(deckId: DeckId, band: Int) {
        val d = _session.value.deck(deckId)
        val lk = if (band == 0) !d.eqLowKill else d.eqLowKill
        val mk = if (band == 1) !d.eqMidKill else d.eqMidKill
        val hk = if (band == 2) !d.eqHighKill else d.eqHighKill
        nativeEngine.setEqKill(deckId.index, lk, mk, hk)
        updateDeck(deckId) { it.copy(eqLowKill = lk, eqMidKill = mk, eqHighKill = hk) }
    }

    fun setFilter(deckId: DeckId, value: Float) {
        val f = value.coerceIn(0f, 1f)
        nativeEngine.setFilter(deckId.index, f)
        updateDeck(deckId) { it.copy(filterValue = f) }
    }

    fun updateFx(deckId: DeckId, fx: com.mixdeck.dj.model.FxSlotState) {
        nativeEngine.setFxParams(deckId.index, fx.type.id, fx.enabled, fx.xParam, fx.yWetDry, fx.beatDivision, fx.targetMaster)
        updateDeck(deckId) { it.copy(fx = fx) }
    }

    fun onHotCueTap(deckId: DeckId, slot: Int) {
        if (slot !in 0..3) return
        val deck = _session.value.deck(deckId)
        val track = deck.track ?: return
        val existing = deck.hotCues.getOrNull(slot)
        if (existing != null) {
            val target = if (_session.value.mixer.syncMode == SyncMode.GRID && deck.isPlaying && deck.beatGrid != null) {
                TempoSyncMath.computeQuantizedFrame(existing.framePosition, deck.beatGrid.bpm, deck.beatGrid.downbeatFrame, deck.totalFrames)
            } else existing.framePosition
            seekFrame(deckId, target)
            if (!deck.isPlaying) {
                nativeEngine.play(deckId.index)
                updateDeck(deckId) { it.copy(isPlaying = true) }
                updateForegroundServiceState()
            }
        } else {
            val pos = if (_session.value.mixer.syncMode == SyncMode.GRID && deck.beatGrid != null) {
                TempoSyncMath.computeQuantizedFrame(deck.playheadFrame, deck.beatGrid.bpm, deck.beatGrid.downbeatFrame, deck.totalFrames)
            } else deck.playheadFrame
            val cue = com.mixdeck.dj.model.HotCue(slot, pos, com.mixdeck.dj.model.HotCue.SLOT_COLORS[slot])
            updateDeck(deckId) { d ->
                val list = d.hotCues.toMutableList()
                list[slot] = cue
                d.copy(hotCues = list)
            }
            appScope.launch { repository.saveHotCue(track.trackHash, cue) }
        }
    }

    fun clearHotCue(deckId: DeckId, slot: Int) {
        if (slot !in 0..3) return
        val track = _session.value.deck(deckId).track ?: return
        updateDeck(deckId) { d ->
            val list = d.hotCues.toMutableList()
            list[slot] = null
            d.copy(hotCues = list)
        }
        appScope.launch { repository.deleteHotCue(track.trackHash, slot) }
    }

    fun toggleAutoLoop(deckId: DeckId, bars: Float) {
        val deck = _session.value.deck(deckId)
        if (deck.loop.active && kotlin.math.abs(deck.loop.bars - bars) < 0.01f) {
            clearLoop(deckId)
            return
        }
        val grid = deck.beatGrid
        val startFrame = if (_session.value.mixer.syncMode == SyncMode.GRID && grid != null) {
            TempoSyncMath.computeQuantizedFrame(deck.playheadFrame, grid.bpm, grid.downbeatFrame, deck.totalFrames)
        } else deck.playheadFrame
        val endFrame = TempoSyncMath.computeLoopEndFrame(startFrame, grid?.bpm ?: 120.0, bars)
            .coerceAtMost(deck.totalFrames.coerceAtLeast(startFrame + 1024L))
        nativeEngine.setLoop(deckId.index, startFrame, endFrame, bars)
        updateDeck(deckId) { it.copy(loop = com.mixdeck.dj.model.LoopState(true, bars, startFrame, endFrame)) }
    }

    fun clearLoop(deckId: DeckId) {
        nativeEngine.clearLoop(deckId.index)
        updateDeck(deckId) { it.copy(loop = com.mixdeck.dj.model.LoopState()) }
    }

    fun setCrossfader(position: Float) {
        val am = _session.value.autoMix
        if (am.phase == AutoMixPhase.ARMED || am.phase == AutoMixPhase.RUNNING) {
            onAutoMixManualOverride?.invoke("Crossfader moved")
        }
        val xf = position.coerceIn(0f, 1f)
        nativeEngine.setCrossfader(xf)
        _session.update { it.copy(mixer = it.mixer.copy(crossfader = xf)) }
    }

    fun setCrossfaderCurve(curve: CrossfaderCurve) {
        nativeEngine.setCrossfaderCurve(curve.id)
        _session.update { it.copy(mixer = it.mixer.copy(crossfaderCurve = curve)) }
    }

    fun setMasterDeck(deckId: DeckId) {
        nativeEngine.setMasterDeck(deckId.index)
        // Master cannot simultaneously be a synced slave
        nativeEngine.setDeckSync(deckId.index, false)
        _session.update { s ->
            s.copy(
                deckA = s.deckA.copy(
                    isMaster = deckId == DeckId.A,
                    isSynced = if (deckId == DeckId.A) false else s.deckA.isSynced,
                ),
                deckB = s.deckB.copy(
                    isMaster = deckId == DeckId.B,
                    isSynced = if (deckId == DeckId.B) false else s.deckB.isSynced,
                ),
            )
        }
    }

    fun setSyncMode(mode: SyncMode) {
        nativeEngine.setSyncMode(mode.id)
        _session.update { it.copy(mixer = it.mixer.copy(syncMode = mode)) }
    }

    fun toggleSync(deckId: DeckId) {
        val state = _session.value
        val deck = state.deck(deckId)
        val masterDeck = state.deck(deckId.opposite())

        if (deck.isSynced) {
            nativeEngine.setDeckSync(deckId.index, false)
            // Keep slider aligned near current tempo so tempo doesn't jump wildly
            val newSlider = TempoSyncMath.ratioToSlider(deck.effectiveRatio.toDouble(), deck.pitchRange)
            nativeEngine.setTempoSlider(deckId.index, newSlider)
            updateDeck(deckId) { it.copy(isSynced = false, tempoSlider = newSlider) }
            return
        }

        val mBpm = masterDeck.beatGrid?.bpm ?: 0.0
        val sBpm = deck.beatGrid?.bpm ?: 0.0
        if (mBpm <= 0.0 || sBpm <= 0.0) {
            postStatus("Sync needs analyzed BPM on both decks")
            return
        }

        setMasterDeck(masterDeck.id)
        val ratio = TempoSyncMath.computeSyncRatio(
            masterEffectiveBpm = masterDeck.effectiveBpm.takeIf { it > 0.0 } ?: mBpm,
            slaveBaseBpm = sBpm,
        ) ?: return

        if (state.mixer.syncMode == SyncMode.GRID) {
            alignSlaveToMaster(deckId, alignToBar = !deck.isPlaying)
        }
        nativeEngine.setDeckSync(deckId.index, true)
        val sliderPos = TempoSyncMath.ratioToSlider(ratio, deck.pitchRange)
        updateDeck(deckId) {
            it.copy(
                isSynced = true,
                isMaster = false,
                tempoSlider = sliderPos,
                effectiveRatio = ratio.toFloat(),
                effectiveBpm = sBpm * ratio,
            )
        }
    }

    private fun alignSlaveToMaster(slaveId: DeckId, alignToBar: Boolean) {
        val state = _session.value
        val master = state.deck(slaveId.opposite())
        val slave = state.deck(slaveId)
        val mGrid = master.beatGrid ?: return
        val sGrid = slave.beatGrid ?: return
        val targetFrame = TempoSyncMath.computePhaseAlignedFrame(
            masterFrame = master.playheadFrame,
            masterBaseBpm = mGrid.bpm,
            masterDownbeatFrame = mGrid.downbeatFrame,
            slaveFrame = slave.playheadFrame,
            slaveBaseBpm = sGrid.bpm,
            slaveDownbeatFrame = sGrid.downbeatFrame,
            slaveTotalFrames = slave.totalFrames,
            alignToBar = alignToBar,
        )
        nativeEngine.seekFrame(slaveId.index, targetFrame)
        updateDeck(slaveId) { it.copy(playheadFrame = targetFrame) }
    }

    fun applyAnalysisResult(deckId: DeckId, trackHash: String, grid: BeatGrid, camelotKey: String, musicalKey: String, peaks: WaveformPeaks) {
        val deck = _session.value.deck(deckId)
        if (deck.track?.trackHash != trackHash) return
        nativeEngine.setBeatGrid(deckId.index, grid.bpm, grid.downbeatFrame)
        updateDeck(deckId) {
            it.copy(
                isAnalyzing = false,
                beatGrid = grid,
                effectiveBpm = grid.bpm * it.effectiveRatio.toDouble(),
                waveform = peaks,
                track = it.track?.copy(
                    bpm = grid.bpm,
                    downbeatFrame = grid.downbeatFrame,
                    isUserEditedGrid = grid.isUserEdited,
                    camelotKey = camelotKey,
                    musicalKey = musicalKey,
                ),
            )
        }
    }

    fun setAnalyzing(deckId: DeckId, analyzing: Boolean) {
        updateDeck(deckId) { it.copy(isAnalyzing = analyzing) }
    }

    fun setStemGain(deckId: DeckId, stem: StemId, gain: Float) {
        val clamped = gain.coerceIn(0f, 1.5f)
        nativeEngine.setStemGain(deckId.index, stem.index, clamped)
        updateDeck(deckId) { d ->
            val next = d.stems.gains.toMutableList().apply { this[stem.index] = clamped }
            d.copy(stems = d.stems.copy(gains = next))
        }
    }

    fun toggleStemMute(deckId: DeckId, stem: StemId) {
        val cur = _session.value.deck(deckId).stems.muted[stem.index]
        val nextMute = !cur
        nativeEngine.setStemMuted(deckId.index, stem.index, nextMute)
        updateDeck(deckId) { d ->
            val next = d.stems.muted.toMutableList().apply { this[stem.index] = nextMute }
            d.copy(stems = d.stems.copy(muted = next))
        }
    }

    fun toggleStemSolo(deckId: DeckId, stem: StemId) {
        val cur = _session.value.deck(deckId).stems.soloed[stem.index]
        val nextSolo = !cur
        nativeEngine.setStemSolo(deckId.index, stem.index, nextSolo)
        updateDeck(deckId) { d ->
            val next = d.stems.soloed.toMutableList().apply { this[stem.index] = nextSolo }
            d.copy(stems = d.stems.copy(soloed = next))
        }
    }

    fun setDeckStemPresetAcapella(deckId: DeckId) {
        val d = _session.value.deck(deckId)
        val alreadyAcapella = d.stems.soloed[StemId.VOCALS.index] && !d.stems.soloed[StemId.DRUMS.index]
        val nextSolo = if (alreadyAcapella) {
            listOf(false, false, false, false)
        } else {
            listOf(false, false, false, true)
        }
        val nextMute = listOf(false, false, false, false)
        StemId.entries.forEach { s ->
            nativeEngine.setStemMuted(deckId.index, s.index, nextMute[s.index])
            nativeEngine.setStemSolo(deckId.index, s.index, nextSolo[s.index])
        }
        updateDeck(deckId) { it.copy(stems = it.stems.copy(muted = nextMute, soloed = nextSolo)) }
    }

    fun setDeckStemPresetInstrumental(deckId: DeckId) {
        val d = _session.value.deck(deckId)
        val alreadyInst = d.stems.muted[StemId.VOCALS.index] && !d.stems.muted[StemId.DRUMS.index] && d.stems.soloed.none { it }
        val nextMute = if (alreadyInst) {
            listOf(false, false, false, false)
        } else {
            listOf(false, false, false, true)
        }
        val nextSolo = listOf(false, false, false, false)
        StemId.entries.forEach { s ->
            nativeEngine.setStemMuted(deckId.index, s.index, nextMute[s.index])
            nativeEngine.setStemSolo(deckId.index, s.index, nextSolo[s.index])
        }
        updateDeck(deckId) { it.copy(stems = it.stems.copy(muted = nextMute, soloed = nextSolo)) }
    }

    fun hotSwapDeckStems(deckId: DeckId, trackHash: String, wavPaths: List<String>): Boolean {
        if (wavPaths.size != 4) return false
        val deck = _session.value.deck(deckId)
        if (deck.track?.trackHash != trackHash) return false
        val ok = nativeEngine.hotSwapStems(deckId.index, wavPaths[0], wavPaths[1], wavPaths[2], wavPaths[3])
        if (ok) {
            updateDeck(deckId) {
                it.copy(
                    track = it.track?.copy(hasStemsCached = true),
                    stems = it.stems.copy(
                        stemsAvailable = true,
                        active = true,
                        separationState = StemSeparationState.Ready,
                    ),
                )
            }
            postStatus("Deck ${deckId.name}: 4 stems active (in phase)")
        }
        return ok
    }

    fun updateStemSeparationState(deckId: DeckId, trackHash: String, state: StemSeparationState) {
        val deck = _session.value.deck(deckId)
        if (deck.track?.trackHash != trackHash) return
        updateDeck(deckId) { it.copy(stems = it.stems.copy(separationState = state)) }
    }

    fun updateForegroundServiceState(extraTask: String? = null, dataSync: Boolean = false) {
        val s = _session.value
        val playing = s.deckA.isPlaying || s.deckB.isPlaying
        val recording = s.recording.isRecording
        if (playing || recording || extraTask != null) {
            val text = extraTask ?: when {
                recording -> "Recording live mix…"
                s.deckA.isPlaying && s.deckB.isPlaying -> "Mixing Deck A & Deck B"
                s.deckA.isPlaying -> "Playing ${s.deckA.track?.title ?: "Deck A"}"
                else -> "Playing ${s.deckB.track?.title ?: "Deck B"}"
            }
            PlaybackForegroundService.startOrUpdate(context, text, includeDataSync = dataSync)
        } else {
            PlaybackForegroundService.stop(context)
        }
    }

    fun postStatus(message: String?) {
        _session.update { it.copy(statusMessage = message) }
    }

    fun updateDeck(deckId: DeckId, transform: (DeckState) -> DeckState) {
        _session.update { s ->
            if (deckId == DeckId.A) s.copy(deckA = transform(s.deckA))
            else s.copy(deckB = transform(s.deckB))
        }
    }

    fun updateSession(transform: (DjSessionState) -> DjSessionState) {
        _session.update(transform)
    }

    fun getNativeEngine(): NativeAudioEngine = nativeEngine

    private fun isOutOfSpace(t: Throwable): Boolean {
        var cur: Throwable? = t
        while (cur != null) {
            val msg = cur.message ?: ""
            if (msg.contains("ENOSPC", ignoreCase = true) || msg.contains("No space", ignoreCase = true)) {
                return true
            }
            cur = cur.cause
        }
        return false
    }

    companion object {
        fun applyAutoMixEchoTelemetry(prev: FxSlotState, echoWet: Float): FxSlotState = when {
            echoWet > 0.005f -> prev.copy(type = FxType.ECHO, enabled = true, yWetDry = echoWet)
            prev.type == FxType.ECHO -> prev.copy(enabled = false, yWetDry = 0f)
            else -> prev
        }
    }
}
