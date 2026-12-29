package com.mixdeck.dj.automix

import android.content.Context
import android.util.Log
import com.mixdeck.dj.analysis.TrackStructureAnalyzer
import com.mixdeck.dj.audio.DjEngineController
import com.mixdeck.dj.di.AnalysisDispatcher
import com.mixdeck.dj.di.AppScope
import com.mixdeck.dj.model.AudioConstants
import com.mixdeck.dj.model.AutoMixPhase
import com.mixdeck.dj.model.AutoMixPlan
import com.mixdeck.dj.model.AutoMixRecipe
import com.mixdeck.dj.model.AutoMixStylePreference
import com.mixdeck.dj.model.AutoMixUiState
import com.mixdeck.dj.model.BeatGrid
import com.mixdeck.dj.model.DeckId
import com.mixdeck.dj.model.DeckState
import com.mixdeck.dj.model.FxSlotState
import com.mixdeck.dj.model.FxType
import com.mixdeck.dj.model.LoopState
import com.mixdeck.dj.model.StemId
import com.mixdeck.dj.model.TrackStructureProfile
import com.mixdeck.dj.stems.OnnxStemSeparator
import com.mixdeck.dj.stems.StemModelManager
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.max
import kotlin.math.roundToLong

@Singleton
class AutoMixController @Inject constructor(
    @ApplicationContext private val context: Context,
    private val engine: DjEngineController,
    private val stemSeparator: OnnxStemSeparator,
    private val stemModelManager: StemModelManager,
    @AnalysisDispatcher private val analysisDispatcher: CoroutineDispatcher,
    @AppScope private val appScope: CoroutineScope,
) {
    private val structureDir = File(context.filesDir, "structure").apply { mkdirs() }
    private val cachedStructures = arrayOfNulls<TrackStructureProfile>(2)
    private val manualSnapshots = arrayOfNulls<ManualStemSnapshot>(2)

    private var planJob: Job? = null
    private var prepJob: Job? = null
    private var lastNativeState: Int = 0
    private var lastActivePlan: AutoMixPlan? = null
    private var wasPlayingBeforeMixNow: Boolean = false

    init {
        engine.setAutoMixListeners(
            onTelemetry = { nativeState, progress ->
                onNativeAutoMixStateChanged(nativeState, progress)
            },
            onManualOverride = { reason ->
                val phase = engine.session.value.autoMix.phase
                if (phase == AutoMixPhase.ARMED || phase == AutoMixPhase.RUNNING) {
                    cancelAutoMix(reason)
                }
            },
            onDeckTrackReplaced = { deckId ->
                cachedStructures[deckId.index] = null
                val am = engine.session.value.autoMix
                if (am.visible && (am.plan?.outDeckId == deckId || am.plan?.inDeckId == deckId)) {
                    dismissBar()
                }
            },
        )
    }

    fun openAndPlan() {
        val state = engine.session.value
        val aReady = state.deckA.track?.pcmCachePath != null && !state.deckA.isLoading
        val bReady = state.deckB.track?.pcmCachePath != null && !state.deckB.isLoading
        if (!aReady || !bReady) {
            engine.postStatus("Load tracks onto both Deck A & Deck B first")
            return
        }

        // If already visible and idle/preview, toggle off cleanly
        val curAm = state.autoMix
        if (curAm.visible && curAm.phase == AutoMixPhase.PREVIEW) {
            dismissBar()
            return
        }

        val outId = selectOutgoingDeck(state.deckA.isPlaying, state.deckB.isPlaying)
        val inId = outId.opposite()
        val hasModel = stemModelManager.getReadyModelPath() != null
        val stemsEnabled = if (curAm.phase == AutoMixPhase.IDLE) hasModel else (curAm.stemsEnabled && hasModel)

        planJob?.cancel()
        updateUi {
            it.copy(
                visible = true,
                phase = AutoMixPhase.PLANNING,
                stemsEnabled = stemsEnabled,
                mixOutBarOffset = 0,
                error = null,
            )
        }

        planJob = appScope.launch(analysisDispatcher) {
            try {
                val outStruct = loadOrAnalyzeStructure(engine.session.value.deck(outId))
                val inStruct = loadOrAnalyzeStructure(engine.session.value.deck(inId))
                cachedStructures[outId.index] = outStruct
                cachedStructures[inId.index] = inStruct

                val cur = engine.session.value
                val am = cur.autoMix
                val plan = AutoMixPlanner.plan(
                    outDeck = cur.deck(outId),
                    inDeck = cur.deck(inId),
                    outStructure = outStruct,
                    inStructure = inStruct,
                    stylePreference = am.stylePreference,
                    stemsEnabled = am.stemsEnabled,
                    mixOutBarOffset = am.mixOutBarOffset,
                )
                updateUi {
                    it.copy(
                        visible = true,
                        phase = AutoMixPhase.PREVIEW,
                        plan = plan,
                        error = null,
                    )
                }
            } catch (_: CancellationException) {
                // Ignored
            } catch (t: Throwable) {
                Log.e(TAG, "AutoMix planning failed", t)
                updateUi {
                    it.copy(
                        phase = AutoMixPhase.IDLE,
                        visible = false,
                        error = t.message ?: "Could not analyze tracks",
                    )
                }
                engine.postStatus("AutoMix error: ${t.message ?: "analysis failed"}")
            }
        }
    }

    fun cycleStylePreference() {
        val cur = engine.session.value.autoMix
        val values = AutoMixStylePreference.entries
        val next = values[(values.indexOf(cur.stylePreference) + 1) % values.size]
        updateUi { it.copy(stylePreference = next) }
        replanInPreview()
    }

    /**
     * Returns false if user tries to turn Stems ON without an installed HTDemucs model
     * (caller opens StemModelSetupSheet).
     */
    fun toggleStemsEnabled(): Boolean {
        val cur = engine.session.value.autoMix
        val next = !cur.stemsEnabled
        if (next && stemModelManager.getReadyModelPath() == null) {
            return false
        }
        updateUi { it.copy(stemsEnabled = next) }
        replanInPreview()
        return true
    }

    fun nudgeMixOutBars(deltaBars: Int) {
        val cur = engine.session.value.autoMix
        val outPlan = cur.plan ?: return
        val outBars = cachedStructures[outPlan.outDeckId.index]?.bars?.size ?: 64
        val nextOffset = (cur.mixOutBarOffset + deltaBars).coerceIn(-outBars, outBars)
        updateUi { it.copy(mixOutBarOffset = nextOffset) }
        replanInPreview()
    }

    private fun replanInPreview() {
        val cur = engine.session.value
        val am = cur.autoMix
        val prevPlan = am.plan ?: return
        if (am.phase != AutoMixPhase.PREVIEW && am.phase != AutoMixPhase.COMPLETED) return
        val outStruct = cachedStructures[prevPlan.outDeckId.index] ?: return
        val inStruct = cachedStructures[prevPlan.inDeckId.index] ?: return
        val updated = AutoMixPlanner.plan(
            outDeck = cur.deck(prevPlan.outDeckId),
            inDeck = cur.deck(prevPlan.inDeckId),
            outStructure = outStruct,
            inStructure = inStruct,
            stylePreference = am.stylePreference,
            stemsEnabled = am.stemsEnabled,
            mixOutBarOffset = am.mixOutBarOffset,
        )
        updateUi { it.copy(phase = AutoMixPhase.PREVIEW, plan = updated, error = null) }
    }

    /**
     * Returns false only if user explicitly requested STEM style without an installed model.
     */
    fun runMixNow(): Boolean {
        val session = engine.session.value
        val am = session.autoMix
        val plan = am.plan ?: return true
        val needsStemPrep = isStemRecipe(plan.recipe)
        if (needsStemPrep && stemModelManager.getReadyModelPath() == null) {
            if (am.stylePreference == AutoMixStylePreference.STEM) return false
            // Graceful DSP fallback when model absent in AUTO mode
            val outStruct = cachedStructures[plan.outDeckId.index]
            val inStruct = cachedStructures[plan.inDeckId.index]
            if (outStruct != null && inStruct != null) {
                val fallback = AutoMixPlanner.plan(
                    outDeck = session.deck(plan.outDeckId),
                    inDeck = session.deck(plan.inDeckId),
                    outStructure = outStruct,
                    inStructure = inStruct,
                    stylePreference = AutoMixStylePreference.EQ,
                    stemsEnabled = false,
                    mixOutBarOffset = am.mixOutBarOffset,
                )
                updateUi { it.copy(plan = fallback, stemsEnabled = false) }
                launchMixNowInternal(fallback, prepareStems = false)
                return true
            }
        }
        launchMixNowInternal(plan, prepareStems = needsStemPrep)
        return true
    }

    private fun launchMixNowInternal(plan: AutoMixPlan, prepareStems: Boolean) {
        prepJob?.cancel()
        val session = engine.session.value
        val outDeck = session.deck(plan.outDeckId)
        val inDeck = session.deck(plan.inDeckId)
        wasPlayingBeforeMixNow = outDeck.isPlaying

        prepJob = appScope.launch {
            try {
                var effectiveRecipe = plan.recipe
                var useStemsOut = false
                var useStemsIn = false

                if (prepareStems) {
                    updateUi {
                        it.copy(
                            phase = AutoMixPhase.PREPARING_STEMS,
                            prepProgress = 0f,
                            prepStatus = "Splitting ${plan.outDeckId.name} window…",
                            error = null,
                        )
                    }
                    val outPcm = File(outDeck.track?.pcmCachePath ?: error("Missing Deck ${plan.outDeckId.name} PCM"))
                    val inPcm = File(inDeck.track?.pcmCachePath ?: error("Missing Deck ${plan.inDeckId.name} PCM"))
                    val outWin = stemSeparator.prepareWindowedStems(
                        trackHash = outDeck.track.trackHash,
                        pcmFile = outPcm,
                        windowStartFrame = plan.outWindowStartFrame,
                        windowFrameCount = (plan.outWindowEndFrame - plan.outWindowStartFrame).coerceAtLeast(1L),
                        totalTrackFrames = outDeck.totalFrames,
                        onProgress = { p ->
                            updateUi { it.copy(prepProgress = p * 0.5f, prepStatus = "Splitting ${plan.outDeckId.name} (${(p * 100).toInt()}%)…") }
                        },
                    )
                    val inWin = stemSeparator.prepareWindowedStems(
                        trackHash = inDeck.track.trackHash,
                        pcmFile = inPcm,
                        windowStartFrame = plan.inWindowStartFrame,
                        windowFrameCount = (plan.inWindowEndFrame - plan.inWindowStartFrame).coerceAtLeast(1L),
                        totalTrackFrames = inDeck.totalFrames,
                        onProgress = { p ->
                            updateUi { it.copy(prepProgress = 0.5f + p * 0.5f, prepStatus = "Splitting ${plan.inDeckId.name} (${(p * 100).toInt()}%)…") }
                        },
                    )

                    val native = engine.getNativeEngine()
                    val outOk = if (outWin.isFullTrack) {
                        engine.hotSwapDeckStems(plan.outDeckId, outDeck.track.trackHash, outWin.wavPaths)
                    } else {
                        native.hotSwapWindowedStems(
                            plan.outDeckId.index,
                            outWin.wavPaths[0], outWin.wavPaths[1], outWin.wavPaths[2], outWin.wavPaths[3],
                            outWin.windowStartFrame,
                        )
                    }
                    val inOk = if (inWin.isFullTrack) {
                        engine.hotSwapDeckStems(plan.inDeckId, inDeck.track.trackHash, inWin.wavPaths)
                    } else {
                        native.hotSwapWindowedStems(
                            plan.inDeckId.index,
                            inWin.wavPaths[0], inWin.wavPaths[1], inWin.wavPaths[2], inWin.wavPaths[3],
                            inWin.windowStartFrame,
                        )
                    }

                    if (outOk && inOk) {
                        useStemsOut = true
                        useStemsIn = true
                    } else {
                        native.clearWindowedStemsIfInternal(plan.outDeckId.index)
                        native.clearWindowedStemsIfInternal(plan.inDeckId.index)
                        effectiveRecipe = AutoMixPlanner.resolveFallbackRecipe(plan)
                        engine.postStatus("Stem window swap failed — using ${effectiveRecipe.label}")
                    }
                }

                // Race-free seek-before-arm ordering: place outgoing deck 4 bars ahead of mix-out first
                val outBpm = plan.outStartBpm.takeIf { it > 20.0 } ?: 120.0
                val leadInFrames = ((60.0 / outBpm) * AudioConstants.SAMPLE_RATE * 16.0).roundToLong()
                val cueStart = max(0L, plan.outStartFrame - leadInFrames)

                snapshotManualStems(plan.outDeckId)
                snapshotManualStems(plan.inDeckId)
                lastActivePlan = plan.copy(recipe = effectiveRecipe)
                lastNativeState = AutoMixPhase.ARMED.engineId

                engine.seekFrameInternalForAutoMix(plan.outDeckId, cueStart)
                armNativeEngine(plan, effectiveRecipe, useStemsOut, useStemsIn)
                engine.playDeck(plan.outDeckId)

                updateUi {
                    it.copy(
                        phase = AutoMixPhase.ARMED,
                        plan = lastActivePlan,
                        prepProgress = 1f,
                        prepStatus = "",
                        mixProgress = 0f,
                        error = null,
                    )
                }
            } catch (_: CancellationException) {
                if (engine.session.value.autoMix.phase == AutoMixPhase.PREPARING_STEMS) {
                    updateUi { it.copy(phase = AutoMixPhase.PREVIEW, prepProgress = 0f, prepStatus = "") }
                }
            } catch (t: Throwable) {
                Log.e(TAG, "AutoMix MIX NOW failed", t)
                engine.postStatus("AutoMix prep failed: ${t.message ?: "unknown"}")
                updateUi {
                    it.copy(
                        phase = AutoMixPhase.PREVIEW,
                        prepProgress = 0f,
                        prepStatus = "",
                        error = t.message?.take(80),
                    )
                }
            }
        }
    }

    /**
     * Arms AutoMix immediately with the DSP-safe fallback while preparing windowed stems
     * concurrently in the background (auto-upgrading if ready before outStartFrame).
     */
    fun armAutoMix(): Boolean {
        val session = engine.session.value
        val am = session.autoMix
        var plan = am.plan ?: return true
        val outDeck = session.deck(plan.outDeckId)
        val inDeck = session.deck(plan.inDeckId)

        // Late ARM handling: snap forward to next 4-bar boundary with loop rescue if needed
        if (outDeck.playheadFrame >= plan.outStartFrame) {
            val outStruct = cachedStructures[plan.outDeckId.index]
            val inStruct = cachedStructures[plan.inDeckId.index]
            if (outStruct != null && inStruct != null) {
                plan = AutoMixPlanner.plan(
                    outDeck = outDeck,
                    inDeck = inDeck,
                    outStructure = outStruct,
                    inStructure = inStruct,
                    stylePreference = am.stylePreference,
                    stemsEnabled = am.stemsEnabled,
                    mixOutBarOffset = am.mixOutBarOffset,
                    forceStartFromFrame = outDeck.playheadFrame,
                )
            }
        }

        val wantsStems = isStemRecipe(plan.recipe) && stemModelManager.getReadyModelPath() != null
        val fallbackRecipe = AutoMixPlanner.resolveFallbackRecipe(plan)

        prepJob?.cancel()
        snapshotManualStems(plan.outDeckId)
        snapshotManualStems(plan.inDeckId)
        lastActivePlan = plan.copy(recipe = fallbackRecipe)
        lastNativeState = AutoMixPhase.ARMED.engineId

        armNativeEngine(plan, fallbackRecipe, useStemsOut = false, useStemsIn = false)
        if (!outDeck.isPlaying) {
            engine.playDeck(plan.outDeckId)
        }
        updateUi {
            it.copy(
                phase = AutoMixPhase.ARMED,
                plan = plan.copy(recipe = fallbackRecipe),
                prepProgress = 0f,
                prepStatus = if (wantsStems) "Armed (DSP ready) · prepping stems…" else "",
                mixProgress = 0f,
                error = null,
            )
        }

        if (wantsStems) {
            val plannedTarget = plan
            prepJob = appScope.launch {
                try {
                    val outPcm = File(outDeck.track?.pcmCachePath ?: return@launch)
                    val inPcm = File(inDeck.track?.pcmCachePath ?: return@launch)
                    val outWin = stemSeparator.prepareWindowedStems(
                        trackHash = outDeck.track.trackHash,
                        pcmFile = outPcm,
                        windowStartFrame = plannedTarget.outWindowStartFrame,
                        windowFrameCount = (plannedTarget.outWindowEndFrame - plannedTarget.outWindowStartFrame).coerceAtLeast(1L),
                        totalTrackFrames = outDeck.totalFrames,
                        onProgress = { p ->
                            if (engine.session.value.autoMix.phase == AutoMixPhase.ARMED) {
                                updateUi { it.copy(prepProgress = p * 0.5f, prepStatus = "Armed · splitting ${plannedTarget.outDeckId.name} (${(p * 100).toInt()}%)") }
                            }
                        },
                    )
                    if (engine.session.value.autoMix.phase != AutoMixPhase.ARMED) return@launch
                    val inWin = stemSeparator.prepareWindowedStems(
                        trackHash = inDeck.track.trackHash,
                        pcmFile = inPcm,
                        windowStartFrame = plannedTarget.inWindowStartFrame,
                        windowFrameCount = (plannedTarget.inWindowEndFrame - plannedTarget.inWindowStartFrame).coerceAtLeast(1L),
                        totalTrackFrames = inDeck.totalFrames,
                        onProgress = { p ->
                            if (engine.session.value.autoMix.phase == AutoMixPhase.ARMED) {
                                updateUi { it.copy(prepProgress = 0.5f + p * 0.5f, prepStatus = "Armed · splitting ${plannedTarget.inDeckId.name} (${(p * 100).toInt()}%)") }
                            }
                        },
                    )
                    if (engine.session.value.autoMix.phase != AutoMixPhase.ARMED) return@launch

                    val native = engine.getNativeEngine()
                    if (engine.session.value.autoMix.phase != AutoMixPhase.ARMED) return@launch
                    val outOk = if (outWin.isFullTrack) {
                        engine.hotSwapDeckStems(plannedTarget.outDeckId, outDeck.track.trackHash, outWin.wavPaths)
                    } else {
                        native.hotSwapWindowedStems(
                            plannedTarget.outDeckId.index,
                            outWin.wavPaths[0], outWin.wavPaths[1], outWin.wavPaths[2], outWin.wavPaths[3],
                            outWin.windowStartFrame,
                        )
                    }
                    val inOk = if (inWin.isFullTrack) {
                        engine.hotSwapDeckStems(plannedTarget.inDeckId, inDeck.track.trackHash, inWin.wavPaths)
                    } else {
                        native.hotSwapWindowedStems(
                            plannedTarget.inDeckId.index,
                            inWin.wavPaths[0], inWin.wavPaths[1], inWin.wavPaths[2], inWin.wavPaths[3],
                            inWin.windowStartFrame,
                        )
                    }
                    if (outOk && inOk && native.upgradeAutoMixStems(plannedTarget.recipe.id, true, true)) {
                        lastActivePlan = plannedTarget
                        updateUi { it.copy(plan = plannedTarget, prepProgress = 1f, prepStatus = "Stems armed ✓") }
                    } else {
                        native.clearWindowedStemsIfInternal(plannedTarget.outDeckId.index)
                        native.clearWindowedStemsIfInternal(plannedTarget.inDeckId.index)
                    }
                } catch (_: CancellationException) {
                    // Clean cancellation when mix started early
                } catch (t: Throwable) {
                    Log.w(TAG, "Background ARM stem prep failed, keeping DSP fallback", t)
                    if (engine.session.value.autoMix.phase == AutoMixPhase.ARMED) {
                        updateUi { it.copy(prepStatus = "DSP fallback armed") }
                    }
                }
            }
        }
        return true
    }

    fun onNativeAutoMixStateChanged(engineState: Int, progress: Float) {
        if (engineState == lastNativeState) {
            if (engineState == AutoMixPhase.RUNNING.engineId) {
                updateUi { it.copy(mixProgress = progress) }
            }
            return
        }
        val prev = lastNativeState
        lastNativeState = engineState
        val plan = lastActivePlan ?: engine.session.value.autoMix.plan

        when (engineState) {
            AutoMixPhase.RUNNING.engineId -> {
                if (prepJob?.isActive == true) {
                    prepJob?.cancel()
                    prepJob = null
                    engine.postStatus("Mix started before stems finished — running DSP fallback")
                }
                if (plan != null) {
                    engine.updateDeck(plan.inDeckId) {
                        it.copy(
                            pitchSemiTones = effectiveInPitchSemiTones(plan),
                            autoGainTrim = plan.inGainTrimLinear,
                        )
                    }
                }
                updateUi { it.copy(phase = AutoMixPhase.RUNNING, mixProgress = progress, prepStatus = "") }
            }
            AutoMixPhase.COMPLETED.engineId -> {
                if (prev == AutoMixPhase.RUNNING.engineId && plan != null) {
                    prepJob?.cancel()
                    prepJob = null
                    manualSnapshots[0] = null
                    manualSnapshots[1] = null
                    applyCompletedStateToKotlin(plan)
                    updateUi {
                        it.copy(
                            phase = AutoMixPhase.COMPLETED,
                            mixProgress = 1f,
                            prepStatus = "",
                        )
                    }
                    engine.postStatus("AutoMix complete — Deck ${plan.inDeckId.name} is live")
                }
            }
            else -> Unit
        }
    }

    fun cancelAutoMix(reason: String? = null) {
        prepJob?.cancel()
        prepJob = null
        val prevPhase = engine.session.value.autoMix.phase
        val plan = lastActivePlan ?: engine.session.value.autoMix.plan
        engine.getNativeEngine().cancelAutoMix()
        lastNativeState = AutoMixPhase.IDLE.engineId

        // Restore pre-existing manual full-track stem gains/mutes/solos
        restoreManualStemSnapshot(DeckId.A)
        restoreManualStemSnapshot(DeckId.B)

        if (plan != null && (prevPhase == AutoMixPhase.ARMED || prevPhase == AutoMixPhase.RUNNING)) {
            if (plan.outLoopRescue) {
                engine.updateDeck(plan.outDeckId) { it.copy(loop = LoopState()) }
            }
            if (plan.recipe == AutoMixRecipe.ECHO_OUT || plan.recipe == AutoMixRecipe.STEM_DRUM_BRIDGE) {
                engine.updateDeck(plan.outDeckId) {
                    it.copy(fx = DjEngineController.applyAutoMixEchoTelemetry(it.fx, 0f))
                }
            }
            if (prevPhase == AutoMixPhase.ARMED) {
                engine.updateDeck(plan.inDeckId) { it.copy(pitchSemiTones = 0f) }
            }
        }

        val nextPhase = if (engine.session.value.autoMix.visible) AutoMixPhase.PREVIEW else AutoMixPhase.IDLE
        updateUi { it.copy(phase = nextPhase, prepProgress = 0f, prepStatus = "", mixProgress = 0f) }
        if (reason != null) {
            engine.postStatus("AutoMix cancelled ($reason)")
        }
    }

    fun dismissBar() {
        planJob?.cancel()
        prepJob?.cancel()
        val phase = engine.session.value.autoMix.phase
        if (phase == AutoMixPhase.ARMED || phase == AutoMixPhase.RUNNING) {
            cancelAutoMix(reason = null)
        }
        lastNativeState = AutoMixPhase.IDLE.engineId
        lastActivePlan = null
        updateUi {
            it.copy(
                visible = false,
                phase = AutoMixPhase.IDLE,
                plan = null,
                prepProgress = 0f,
                prepStatus = "",
                mixProgress = 0f,
                error = null,
            )
        }
    }

    private fun armNativeEngine(
        plan: AutoMixPlan,
        recipe: AutoMixRecipe,
        useStemsOut: Boolean,
        useStemsIn: Boolean,
    ) {
        val outDeck = engine.session.value.deck(plan.outDeckId)
        val outStartRatio = outDeck.effectiveRatio.takeIf { it in 0.5f..1.5f } ?: 1.0f
        val inBaseBpm = engine.session.value.deck(plan.inDeckId).beatGrid?.bpm ?: plan.targetEndBpm
        val outBaseBpm = outDeck.beatGrid?.bpm ?: plan.outStartBpm
        val targetOutRatio = AutoMixPlanner.computeTargetOutRatio(
            outBaseBpm = outBaseBpm,
            inBaseBpm = inBaseBpm,
            outStartRatio = outStartRatio,
            recipe = recipe,
        )

        engine.getNativeEngine().armAutoMix(
            outDeck = plan.outDeckId.index,
            recipe = recipe.id,
            outStartFrame = plan.outStartFrame,
            outEndFrame = plan.outEndFrame,
            inStartFrame = plan.inStartFrame,
            transitionBeats = (plan.transitionBars * 4).toFloat(),
            outStartRatio = outStartRatio,
            outEndRatio = targetOutRatio,
            inPitchSemiTones = if (recipe == AutoMixRecipe.ECHO_OUT) 0f else plan.inPitchSemiTones,
            inGainTrim = plan.inGainTrimLinear,
            useStemsOut = useStemsOut,
            useStemsIn = useStemsIn,
            useOutLoopRescue = plan.outLoopRescue,
            outLoopStartFrame = plan.outLoopStartFrame,
            outLoopEndFrame = plan.outLoopEndFrame,
        )
    }

    private fun applyCompletedStateToKotlin(plan: AutoMixPlan) {
        val neutralGains = listOf(1f, 1f, 1f, 1f)
        val allFalse = listOf(false, false, false, false)
        engine.updateSession { s ->
            val outReset = s.deck(plan.outDeckId).copy(
                isPlaying = false,
                isMaster = false,
                isSynced = false,
                eqLow = 0.5f, eqMid = 0.5f, eqHigh = 0.5f,
                eqLowKill = false, eqMidKill = false, eqHighKill = false,
                filterValue = 0.5f,
                loop = LoopState(),
                fx = FxSlotState(type = FxType.NONE, enabled = false),
                stems = s.deck(plan.outDeckId).stems.copy(gains = neutralGains, muted = allFalse, soloed = allFalse),
            )
            val inFinal = s.deck(plan.inDeckId).copy(
                isPlaying = true,
                isMaster = true,
                isSynced = false,
                tempoSlider = 0f,
                eqLow = 0.5f, eqMid = 0.5f, eqHigh = 0.5f,
                eqLowKill = false, eqMidKill = false, eqHighKill = false,
                filterValue = 0.5f,
                pitchSemiTones = if (plan.recipe == AutoMixRecipe.ECHO_OUT) 0f else plan.inPitchSemiTones,
                autoGainTrim = plan.inGainTrimLinear,
                stems = s.deck(plan.inDeckId).stems.copy(gains = neutralGains, muted = allFalse, soloed = allFalse),
            )
            s.copy(
                deckA = if (plan.outDeckId == DeckId.A) outReset else inFinal,
                deckB = if (plan.outDeckId == DeckId.B) outReset else inFinal,
                mixer = s.mixer.copy(crossfader = if (plan.inDeckId == DeckId.A) 0f else 1f),
            )
        }
    }

    private fun snapshotManualStems(deckId: DeckId) {
        val st = engine.session.value.deck(deckId).stems
        manualSnapshots[deckId.index] = ManualStemSnapshot(
            deckId = deckId,
            hadManualStems = st.active,
            gains = st.gains,
            muted = st.muted,
            soloed = st.soloed,
        )
    }

    private fun restoreManualStemSnapshot(deckId: DeckId) {
        val snap = manualSnapshots[deckId.index]
        manualSnapshots[deckId.index] = null
        if (snap == null || !snap.shouldRestoreOnCancel) return
        val native = engine.getNativeEngine()
        StemId.entries.forEach { stem ->
            native.setStemGain(deckId.index, stem.index, snap.gains[stem.index])
            native.setStemMuted(deckId.index, stem.index, snap.muted[stem.index])
            native.setStemSolo(deckId.index, stem.index, snap.soloed[stem.index])
        }
        engine.updateDeck(deckId) { d ->
            d.copy(stems = d.stems.copy(gains = snap.gains, muted = snap.muted, soloed = snap.soloed))
        }
    }

    private suspend fun loadOrAnalyzeStructure(deck: DeckState): TrackStructureProfile = withContext(analysisDispatcher) {
        val track = deck.track ?: error("Deck ${deck.id.name} has no track")
        val pcmFile = File(track.pcmCachePath ?: error("Deck ${deck.id.name} PCM missing"))
        val grid = deck.beatGrid ?: BeatGrid(bpm = track.bpm ?: 120.0, downbeatFrame = track.downbeatFrame)
        val totalFrames = (pcmFile.length() / AudioConstants.BYTES_PER_FRAME).coerceAtLeast(0L)
        val sig = TrackStructureAnalyzer.gridSignature(grid, totalFrames)
        val cacheFile = File(structureDir, "${track.trackHash}.struct")
        TrackStructureAnalyzer.loadFromFile(track.trackHash, sig, cacheFile)
            ?: TrackStructureAnalyzer.analyzeFile(track.trackHash, pcmFile, grid).also {
                TrackStructureAnalyzer.saveToFile(it, cacheFile)
            }
    }

    private fun updateUi(transform: (AutoMixUiState) -> AutoMixUiState) {
        engine.updateSession { it.copy(autoMix = transform(it.autoMix)) }
    }

    private fun isStemRecipe(recipe: AutoMixRecipe): Boolean =
        recipe == AutoMixRecipe.STEM_BLEND || recipe == AutoMixRecipe.STEM_DRUM_BRIDGE

    data class ManualStemSnapshot(
        val deckId: DeckId,
        val hadManualStems: Boolean,
        val gains: List<Float>,
        val muted: List<Boolean>,
        val soloed: List<Boolean>,
    ) {
        val shouldRestoreOnCancel: Boolean get() = hadManualStems
    }

    companion object {
        private const val TAG = "MixDeckAutoMix"

        fun selectOutgoingDeck(aPlaying: Boolean, bPlaying: Boolean): DeckId =
            if (bPlaying && !aPlaying) DeckId.B else DeckId.A

        fun effectiveInPitchSemiTones(plan: AutoMixPlan): Float =
            if (plan.recipe == AutoMixRecipe.ECHO_OUT) 0f else plan.inPitchSemiTones
    }
}
