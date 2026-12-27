package com.mixdeck.dj.stems

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import com.mixdeck.dj.audio.DjEngineController
import com.mixdeck.dj.data.StemCacheDao
import com.mixdeck.dj.di.AppScope
import com.mixdeck.dj.di.StemDispatcher
import com.mixdeck.dj.model.DeckId
import com.mixdeck.dj.model.StemSeparationState
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.nio.FloatBuffer
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.max

@Singleton
class OnnxStemSeparator @Inject constructor(
    @ApplicationContext private val context: Context,
    private val modelManager: StemModelManager,
    private val stemCacheDao: StemCacheDao,
    private val engine: DjEngineController,
    @StemDispatcher private val stemDispatcher: CoroutineDispatcher,
    @AppScope private val appScope: CoroutineScope,
) {
    private val cacheManager = StemCacheManager(File(context.filesDir, "stems"), stemCacheDao)
    private val activeJobs = arrayOfNulls<Job>(2)

    suspend fun tryLoadCachedStemsForDeck(deckId: DeckId, trackHash: String, totalFrames: Long): Boolean {
        val cached = cacheManager.getValidStemPaths(trackHash, totalFrames) ?: return false
        engine.hotSwapDeckStems(deckId, trackHash, cached)
        return true
    }

    /**
     * Returns false if no ONNX model is installed yet (caller should open StemModelSetupSheet).
     */
    fun startSeparation(deckId: DeckId): Boolean {
        val deck = engine.session.value.deck(deckId)
        val track = deck.track ?: return true
        val pcmPath = track.pcmCachePath ?: return true
        val modelPath = modelManager.getReadyModelPath() ?: return false

        // Cancel any previous separation on this deck slot
        activeJobs[deckId.index]?.cancel()

        val trackHash = track.trackHash
        val expectedFrames = deck.totalFrames
        engine.updateStemSeparationState(deckId, trackHash, StemSeparationState.Running(0f, 0, 1))
        engine.updateForegroundServiceState("Separating stems for ${track.title}…", dataSync = true)

        activeJobs[deckId.index] = appScope.launch(stemDispatcher) {
            try {
                // Fast check if valid cache already exists
                val cached = cacheManager.getValidStemPaths(trackHash, expectedFrames)
                if (cached != null) {
                    engine.hotSwapDeckStems(deckId, trackHash, cached)
                    return@launch
                }

                val pcmFile = File(pcmPath)
                val stemFiles = cacheManager.getStemFiles(trackHash)
                val env = OrtEnvironment.getEnvironment()
                val session = createOptimizedSession(env, modelPath)
                val outFlat = FloatArray(
                    OverlapAddProcessor.NUM_STEMS * OverlapAddProcessor.NUM_CHANNELS * OverlapAddProcessor.N_SAMPLES,
                )
                val inputShape = longArrayOf(1L, 2L, OverlapAddProcessor.N_SAMPLES.toLong())

                session.use { ort ->
                    val writtenFrames = OverlapAddProcessor.process(
                        pcmFile = pcmFile,
                        outputWavFiles = stemFiles,
                        shouldCancel = { !isActive },
                        onProgress = { progress, chunk, total ->
                            engine.updateStemSeparationState(
                                deckId,
                                trackHash,
                                StemSeparationState.Running(progress, chunk, total),
                            )
                            engine.updateForegroundServiceState(
                                "Splitting stems (${(progress * 100).toInt()}%) — ${track.title}",
                                dataSync = true,
                            )
                        },
                        inferChunk = { mixPlanar ->
                            OnnxTensor.createTensor(env, FloatBuffer.wrap(mixPlanar), inputShape).use { tensor ->
                                ort.run(mapOf("mix" to tensor)).use { result ->
                                    val outTensor = result[0] as OnnxTensor
                                    val fb = outTensor.floatBuffer
                                    fb.rewind()
                                    fb.get(outFlat)
                                    outFlat
                                }
                            }
                        },
                    )
                    if (writtenFrames != expectedFrames) {
                        throw IllegalStateException("Stem length mismatch ($writtenFrames vs $expectedFrames)")
                    }
                }

                val paths = cacheManager.markComplete(trackHash, expectedFrames)
                val pinned = setOfNotNull(
                    engine.session.value.deckA.track?.trackHash,
                    engine.session.value.deckB.track?.trackHash,
                )
                cacheManager.evictIfOverLimit(pinned)
                engine.hotSwapDeckStems(deckId, trackHash, paths)
            } catch (_: CancellationException) {
                cacheManager.getStemDir(trackHash).deleteRecursively()
                engine.updateStemSeparationState(deckId, trackHash, StemSeparationState.Idle)
            } catch (t: Throwable) {
                cacheManager.getStemDir(trackHash).deleteRecursively()
                engine.updateStemSeparationState(
                    deckId,
                    trackHash,
                    StemSeparationState.Failed(t.message ?: "Separation failed"),
                )
                engine.postStatus("Stem split failed: ${t.message ?: "error"}")
            } finally {
                engine.updateForegroundServiceState()
            }
        }
        return true
    }

    fun cancelSeparation(deckId: DeckId) {
        activeJobs[deckId.index]?.cancel()
        activeJobs[deckId.index] = null
        val hash = engine.session.value.deck(deckId).track?.trackHash ?: return
        engine.updateStemSeparationState(deckId, hash, StemSeparationState.Idle)
    }

    private fun createOptimizedSession(env: OrtEnvironment, modelPath: String): OrtSession {
        // Prefer NNAPI acceleration when supported, falling back cleanly to multi-threaded CPU/XNNPACK
        val threads = max(2, Runtime.getRuntime().availableProcessors() / 2)
        return try {
            OrtSession.SessionOptions().use { opts ->
                opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                opts.setIntraOpNumThreads(threads)
                opts.addNnapi()
                env.createSession(modelPath, opts)
            }
        } catch (_: Throwable) {
            OrtSession.SessionOptions().use { opts ->
                opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                opts.setIntraOpNumThreads(threads)
                env.createSession(modelPath, opts)
            }
        }
    }
}
