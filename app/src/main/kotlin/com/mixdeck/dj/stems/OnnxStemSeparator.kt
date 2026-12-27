package com.mixdeck.dj.stems

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.content.Context
import android.os.Build
import android.util.Log
import com.mixdeck.dj.analysis.WavHeaderParser
import com.mixdeck.dj.audio.DjEngineController
import com.mixdeck.dj.data.StemCacheDao
import com.mixdeck.dj.di.AppScope
import com.mixdeck.dj.di.StemDispatcher
import com.mixdeck.dj.model.AudioConstants
import com.mixdeck.dj.model.DeckId
import com.mixdeck.dj.model.StemId
import com.mixdeck.dj.model.StemSeparationState
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.coroutineContext
import kotlin.math.max
import kotlin.math.min

data class PreparedStemWindow(
    val wavPaths: List<String>,
    val windowStartFrame: Long,
    val windowFrameCount: Long,
    val isFullTrack: Boolean,
)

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
    private val windowCacheRoot = File(context.filesDir, "stems_window").apply { mkdirs() }
    private val activeJobs = arrayOfNulls<Job>(2)

    /**
     * Reuses full-track stems if cached (instant), else reuses or generates a padded
     * HTDemucs window slice under filesDir/stems_window/ (LRU capped at 4 windows).
     */
    suspend fun prepareWindowedStems(
        trackHash: String,
        pcmFile: File,
        windowStartFrame: Long,
        windowFrameCount: Long,
        totalTrackFrames: Long,
        onProgress: (Float) -> Unit,
    ): PreparedStemWindow = withContext(stemDispatcher) {
        val fullCached = cacheManager.getValidStemPaths(trackHash, totalTrackFrames)
        if (fullCached != null) {
            onProgress(1f)
            return@withContext PreparedStemWindow(fullCached, 0L, totalTrackFrames, isFullTrack = true)
        }

        val modelPath = modelManager.getReadyModelPath()
            ?: throw IllegalStateException("HTDemucs model not installed")

        val fileFrames = pcmFile.length() / AudioConstants.BYTES_PER_FRAME
        val safeStart = windowStartFrame.coerceIn(0L, max(0L, fileFrames - 1L))
        val safeCount = min(windowFrameCount, fileFrames - safeStart).coerceAtLeast(1L)

        val winDir = File(windowCacheRoot, "${trackHash}_${safeStart}_${safeCount}")
        val stemFiles = StemId.entries.map { File(winDir, "${it.name.lowercase()}.wav") }
        val completeMarker = File(winDir, StemCacheManager.COMPLETE_MARKER)

        if (isValidWindowCache(winDir, completeMarker, stemFiles, safeCount)) {
            winDir.setLastModified(System.currentTimeMillis())
            onProgress(1f)
            return@withContext PreparedStemWindow(stemFiles.map { it.absolutePath }, safeStart, safeCount, isFullTrack = false)
        }

        winDir.deleteRecursively()
        winDir.mkdirs()

        val env = OrtEnvironment.getEnvironment()
        val outFlat = FloatArray(
            OverlapAddProcessor.NUM_STEMS * OverlapAddProcessor.NUM_CHANNELS * OverlapAddProcessor.N_SAMPLES,
        )
        val inputShape = longArrayOf(1L, 2L, OverlapAddProcessor.N_SAMPLES.toLong())
        val directInputFb = ByteBuffer
            .allocateDirect(OverlapAddProcessor.NUM_CHANNELS * OverlapAddProcessor.N_SAMPLES * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
        val currentJob = coroutineContext[Job]

        try {
            Log.i(TAG, "Preparing windowed stems track=$trackHash start=$safeStart count=$safeCount")
            val writtenFrames = try {
                runSeparationWithProvider(
                    env = env,
                    modelPath = modelPath,
                    pcmFile = pcmFile,
                    stemFiles = stemFiles,
                    outFlat = outFlat,
                    inputShape = inputShape,
                    directInputFb = directInputFb,
                    providerMode = preferredProviderMode(),
                    startFrame = safeStart,
                    frameCount = safeCount,
                    shouldCancel = { currentJob?.isCancelled == true || !appScope.isActive },
                    onChunkProgress = { p, c, total ->
                        Log.i(TAG, "Window chunk $c/$total (${(p * 100).toInt()}%) complete")
                        onProgress(p)
                    },
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.w(TAG, "Windowed accelerated provider failed (${t.message}), retrying on plain CPU", t)
                stemFiles.forEach { if (it.exists()) it.delete() }
                runSeparationWithProvider(
                    env = env,
                    modelPath = modelPath,
                    pcmFile = pcmFile,
                    stemFiles = stemFiles,
                    outFlat = outFlat,
                    inputShape = inputShape,
                    directInputFb = directInputFb,
                    providerMode = ProviderMode.CPU_ONLY,
                    startFrame = safeStart,
                    frameCount = safeCount,
                    shouldCancel = { currentJob?.isCancelled == true || !appScope.isActive },
                    onChunkProgress = { p, c, total ->
                        Log.i(TAG, "Window chunk $c/$total (${(p * 100).toInt()}%) complete on CPU")
                        onProgress(p)
                    },
                )
            }

            if (writtenFrames != safeCount) {
                throw IllegalStateException("Window stem length mismatch ($writtenFrames vs $safeCount)")
            }
            completeMarker.writeText(safeCount.toString())
            winDir.setLastModified(System.currentTimeMillis())
            evictWindowCacheIfNeeded(keepDir = winDir)
            PreparedStemWindow(stemFiles.map { it.absolutePath }, safeStart, safeCount, isFullTrack = false)
        } catch (t: Throwable) {
            winDir.deleteRecursively()
            throw t
        }
    }

    private fun isValidWindowCache(
        winDir: File,
        marker: File,
        stemFiles: List<File>,
        expectedFrames: Long,
    ): Boolean {
        if (!winDir.exists() || !marker.exists() || stemFiles.any { !it.exists() || it.length() < 48L }) {
            return false
        }
        return stemFiles.all { f ->
            try {
                FileInputStream(f).use { inp ->
                    val info = WavHeaderParser.parse(inp) ?: return@all false
                    info.sampleRate == 44100 && info.channels == 2 && info.bitsPerSample == 16 &&
                        (info.dataSize / 4L) == expectedFrames
                }
            } catch (_: Exception) {
                false
            }
        }
    }

    private fun evictWindowCacheIfNeeded(keepDir: File, maxWindows: Int = 4) {
        val dirs = windowCacheRoot.listFiles()?.filter { it.isDirectory } ?: return
        if (dirs.size <= maxWindows) return
        val sortedOldest = dirs.filter { it != keepDir }.sortedBy { it.lastModified() }
        var toDelete = dirs.size - maxWindows
        for (d in sortedOldest) {
            if (toDelete <= 0) break
            d.deleteRecursively()
            toDelete--
        }
    }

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

        activeJobs[deckId.index]?.cancel()

        val trackHash = track.trackHash
        val pcmFile = File(pcmPath)
        val fileFrames = pcmFile.length() / AudioConstants.BYTES_PER_FRAME
        val expectedFrames = if (deck.totalFrames > 0L) deck.totalFrames else fileFrames
        if (fileFrames != expectedFrames) {
            Log.w(TAG, "Frame count mismatch before split: deck=$expectedFrames file=$fileFrames")
        }

        engine.updateStemSeparationState(deckId, trackHash, StemSeparationState.Running(0f, 0, 1))
        engine.updateForegroundServiceState("Separating stems for ${track.title}…", dataSync = true)

        activeJobs[deckId.index] = appScope.launch(stemDispatcher) {
            try {
                val cached = cacheManager.getValidStemPaths(trackHash, expectedFrames)
                if (cached != null) {
                    engine.hotSwapDeckStems(deckId, trackHash, cached)
                    return@launch
                }

                Log.i(TAG, "Starting stem split deck=${deckId.name} track='${track.title}' frames=$fileFrames model=$modelPath (API ${Build.VERSION.SDK_INT})")
                val stemFiles = cacheManager.getStemFiles(trackHash)
                val env = OrtEnvironment.getEnvironment()
                val outFlat = FloatArray(
                    OverlapAddProcessor.NUM_STEMS * OverlapAddProcessor.NUM_CHANNELS * OverlapAddProcessor.N_SAMPLES,
                )
                val inputShape = longArrayOf(1L, 2L, OverlapAddProcessor.N_SAMPLES.toLong())
                val directInputFb = ByteBuffer
                    .allocateDirect(OverlapAddProcessor.NUM_CHANNELS * OverlapAddProcessor.N_SAMPLES * 4)
                    .order(ByteOrder.nativeOrder())
                    .asFloatBuffer()

                // Try accelerated provider first, with guaranteed runtime fallback to plain multi-threaded CPU
                val writtenFrames = try {
                    runSeparationWithProvider(
                        env = env,
                        modelPath = modelPath,
                        pcmFile = pcmFile,
                        stemFiles = stemFiles,
                        outFlat = outFlat,
                        inputShape = inputShape,
                        directInputFb = directInputFb,
                        providerMode = preferredProviderMode(),
                        startFrame = 0L,
                        frameCount = -1L,
                        shouldCancel = { !appScope.isActive || activeJobs[deckId.index]?.isCancelled == true },
                        onChunkProgress = { progress, chunk, total ->
                            Log.i(TAG, "Chunk $chunk/$total (${(progress * 100).toInt()}%) complete on ${preferredProviderMode()}")
                            engine.updateStemSeparationState(deckId, trackHash, StemSeparationState.Running(progress, chunk, total))
                            engine.updateForegroundServiceState("Splitting stems (${(progress * 100).toInt()}%) — ${track.title}", dataSync = true)
                        },
                    )
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    Log.w(TAG, "Accelerated provider failed (${t.javaClass.simpleName}: ${t.message}), retrying on plain CPU", t)
                    stemFiles.forEach { if (it.exists()) it.delete() }
                    runSeparationWithProvider(
                        env = env,
                        modelPath = modelPath,
                        pcmFile = pcmFile,
                        stemFiles = stemFiles,
                        outFlat = outFlat,
                        inputShape = inputShape,
                        directInputFb = directInputFb,
                        providerMode = ProviderMode.CPU_ONLY,
                        startFrame = 0L,
                        frameCount = -1L,
                        shouldCancel = { !appScope.isActive || activeJobs[deckId.index]?.isCancelled == true },
                        onChunkProgress = { progress, chunk, total ->
                            Log.i(TAG, "Chunk $chunk/$total (${(progress * 100).toInt()}%) complete on CPU_ONLY")
                            engine.updateStemSeparationState(deckId, trackHash, StemSeparationState.Running(progress, chunk, total))
                            engine.updateForegroundServiceState("Splitting stems (${(progress * 100).toInt()}%) — ${track.title}", dataSync = true)
                        },
                    )
                }

                if (writtenFrames != fileFrames) {
                    throw IllegalStateException("Stem length mismatch ($writtenFrames vs $fileFrames)")
                }

                val paths = cacheManager.markComplete(trackHash, fileFrames)
                val pinned = setOfNotNull(
                    engine.session.value.deckA.track?.trackHash,
                    engine.session.value.deckB.track?.trackHash,
                )
                cacheManager.evictIfOverLimit(pinned)
                Log.i(TAG, "Stem split complete deck=${deckId.name} frames=$fileFrames — hot-swapping")
                engine.hotSwapDeckStems(deckId, trackHash, paths)
            } catch (_: CancellationException) {
                Log.i(TAG, "Stem split cancelled deck=${deckId.name}")
                cacheManager.getStemDir(trackHash).deleteRecursively()
                engine.updateStemSeparationState(deckId, trackHash, StemSeparationState.Idle)
            } catch (t: Throwable) {
                Log.e(TAG, "Stem separation failed on deck=${deckId.name}", t)
                cacheManager.getStemDir(trackHash).deleteRecursively()
                val shortMsg = (t.message ?: t.javaClass.simpleName).take(120)
                engine.updateStemSeparationState(
                    deckId,
                    trackHash,
                    StemSeparationState.Failed(shortMsg),
                )
                engine.postStatus("Stem split failed: $shortMsg")
            } finally {
                engine.updateForegroundServiceState()
            }
        }
        return true
    }

    private enum class ProviderMode { XNNPACK, NNAPI, CPU_ONLY }

    private fun preferredProviderMode(): ProviderMode =
        // NNAPI is deprecated on Android 15+ (API 35+) and frequently breaks FP16 HTDemucs subgraphs on Tensor SoCs
        if (Build.VERSION.SDK_INT >= 35) ProviderMode.XNNPACK else ProviderMode.NNAPI

    private fun runSeparationWithProvider(
        env: OrtEnvironment,
        modelPath: String,
        pcmFile: File,
        stemFiles: List<File>,
        outFlat: FloatArray,
        inputShape: LongArray,
        directInputFb: java.nio.FloatBuffer,
        providerMode: ProviderMode,
        startFrame: Long,
        frameCount: Long,
        shouldCancel: () -> Boolean,
        onChunkProgress: (progress: Float, chunk: Int, total: Int) -> Unit,
    ): Long {
        val threads = max(2, Runtime.getRuntime().availableProcessors() / 2)
        val session = createSession(env, modelPath, providerMode, threads)
        session.use { ort ->
            val inputName = if ("mix" in ort.inputNames) "mix" else ort.inputNames.first()
            val outInfo = ort.outputInfo.entries.firstOrNull()
            val inInfo = ort.inputInfo[inputName]?.info as? TensorInfo
            Log.i(
                TAG,
                "ORT session ready mode=$providerMode threads=$threads in='$inputName':${inInfo?.shape?.contentToString()} out='${outInfo?.key}':${(outInfo?.value?.info as? TensorInfo)?.shape?.contentToString()}",
            )

            return OverlapAddProcessor.process(
                pcmFile = pcmFile,
                outputWavFiles = stemFiles,
                startFrame = startFrame,
                frameCount = frameCount,
                shouldCancel = shouldCancel,
                onProgress = onChunkProgress,
                inferChunk = { mixPlanar ->
                    val t0 = System.currentTimeMillis()
                    directInputFb.clear()
                    directInputFb.put(mixPlanar)
                    directInputFb.rewind()
                    OnnxTensor.createTensor(env, directInputFb, inputShape).use { tensor ->
                        ort.run(mapOf(inputName to tensor)).use { result ->
                            val outTensor = result[0] as OnnxTensor
                            val fb = outTensor.floatBuffer
                            fb.rewind()
                            val remaining = fb.remaining()
                            if (remaining != outFlat.size) {
                                throw IllegalStateException("Unexpected stems output length: $remaining (expected ${outFlat.size})")
                            }
                            fb.get(outFlat)
                            Log.d(TAG, "Chunk inferred in ${System.currentTimeMillis() - t0} ms")
                            outFlat
                        }
                    }
                },
            )
        }
    }

    private fun createSession(
        env: OrtEnvironment,
        modelPath: String,
        mode: ProviderMode,
        threads: Int,
    ): OrtSession = try {
        OrtSession.SessionOptions().use { opts ->
            opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            opts.setIntraOpNumThreads(threads)
            when (mode) {
                ProviderMode.XNNPACK -> {
                    opts.addXnnpack(mapOf("intra_op_num_threads" to threads.toString()))
                }
                ProviderMode.NNAPI -> {
                    opts.addNnapi()
                }
                ProviderMode.CPU_ONLY -> Unit
            }
            env.createSession(modelPath, opts)
        }
    } catch (t: Throwable) {
        if (mode == ProviderMode.CPU_ONLY) throw t
        Log.w(TAG, "Failed creating session with $mode (${t.message}), falling back to CPU_ONLY")
        OrtSession.SessionOptions().use { opts ->
            opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            opts.setIntraOpNumThreads(threads)
            env.createSession(modelPath, opts)
        }
    }

    fun cancelSeparation(deckId: DeckId) {
        activeJobs[deckId.index]?.cancel()
        activeJobs[deckId.index] = null
        val hash = engine.session.value.deck(deckId).track?.trackHash ?: return
        engine.updateStemSeparationState(deckId, hash, StemSeparationState.Idle)
    }

    companion object {
        private const val TAG = "MixDeckStems"
    }
}
