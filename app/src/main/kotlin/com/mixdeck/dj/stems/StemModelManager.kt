package com.mixdeck.dj.stems

import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.content.Context
import android.net.Uri
import com.mixdeck.dj.di.AppScope
import com.mixdeck.dj.di.IoDispatcher
import com.mixdeck.dj.model.StemModelState
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class StemModelManager @Inject constructor(
    @ApplicationContext private val context: Context,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    @AppScope private val appScope: CoroutineScope,
) {
    private val modelsDir = File(context.filesDir, "models").apply { mkdirs() }
    private val officialModelFile = File(modelsDir, MODEL_FILENAME)
    private val importedModelFile = File(modelsDir, IMPORTED_FILENAME)

    private val _modelState = MutableStateFlow<StemModelState>(resolveInitialState())
    val modelState: StateFlow<StemModelState> = _modelState.asStateFlow()

    private var downloadJob: Job? = null

    private fun resolveInitialState(): StemModelState = when {
        officialModelFile.exists() && officialModelFile.length() > 1_000_000L ->
            StemModelState.Ready(officialModelFile.absolutePath, officialModelFile.length(), isCustomImport = false)
        importedModelFile.exists() && importedModelFile.length() > 1_000_000L ->
            StemModelState.Ready(importedModelFile.absolutePath, importedModelFile.length(), isCustomImport = true)
        else -> StemModelState.Missing
    }

    fun getReadyModelPath(): String? = when (val s = _modelState.value) {
        is StemModelState.Ready -> s.path.takeIf { File(it).exists() }
        else -> null
    }

    fun downloadModel() {
        if (downloadJob?.isActive == true) return
        downloadJob = appScope.launch(ioDispatcher) {
            val partFile = File(modelsDir, "$MODEL_FILENAME.part")
            try {
                if (partFile.exists()) partFile.delete()
                _modelState.value = StemModelState.Downloading(0L, EXPECTED_BYTES, 0f)

                var conn = openFollowingRedirects(MODEL_URL)
                try {
                    val code = conn.responseCode
                    if (code !in 200..299) {
                        throw IllegalStateException("Server returned HTTP $code")
                    }
                    val total = conn.contentLengthLong.takeIf { it > 0L } ?: EXPECTED_BYTES
                    val digest = MessageDigest.getInstance("SHA-256")
                    var bytesRead = 0L
                    val buf = ByteArray(65536)

                    conn.inputStream.use { input ->
                        FileOutputStream(partFile).use { output ->
                            while (isActive) {
                                val n = input.read(buf)
                                if (n < 0) break
                                output.write(buf, 0, n)
                                digest.update(buf, 0, n)
                                bytesRead += n
                                _modelState.value = StemModelState.Downloading(
                                    bytesRead = bytesRead,
                                    totalBytes = total,
                                    progress = (bytesRead.toFloat() / total.toFloat()).coerceIn(0f, 1f),
                                )
                            }
                            output.flush()
                        }
                    }

                    if (!isActive) {
                        partFile.delete()
                        _modelState.value = resolveInitialState()
                        return@launch
                    }

                    _modelState.value = StemModelState.Verifying
                    val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
                    if (!isValidSha256(actualSha, EXPECTED_SHA256)) {
                        partFile.delete()
                        throw IllegalStateException("Model SHA-256 mismatch (corrupted download)")
                    }

                    if (officialModelFile.exists()) officialModelFile.delete()
                    if (!partFile.renameTo(officialModelFile)) {
                        partFile.copyTo(officialModelFile, overwrite = true)
                        partFile.delete()
                    }
                    _modelState.value = StemModelState.Ready(
                        path = officialModelFile.absolutePath,
                        sizeBytes = officialModelFile.length(),
                        isCustomImport = false,
                    )
                } finally {
                    conn.disconnect()
                }
            } catch (t: Throwable) {
                if (partFile.exists()) partFile.delete()
                _modelState.value = StemModelState.Error(t.message ?: "Download failed")
            }
        }
    }

    fun cancelDownload() {
        downloadJob?.cancel()
        downloadJob = null
        _modelState.value = resolveInitialState()
    }

    fun importLocalModel(uri: Uri) {
        appScope.launch(ioDispatcher) {
            val partFile = File(modelsDir, "$IMPORTED_FILENAME.part")
            try {
                if (partFile.exists()) partFile.delete()
                _modelState.value = StemModelState.Verifying
                context.contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(partFile).use { output ->
                        input.copyTo(output, bufferSize = 65536)
                        output.flush()
                    }
                } ?: throw IllegalStateException("Cannot read selected .onnx file")

                // Validate HTDemucs ONNX tensor signature (accepts FP16 or FP32 HTDemucs exports!)
                validateOnnxTensorSignature(partFile)

                if (importedModelFile.exists()) importedModelFile.delete()
                if (!partFile.renameTo(importedModelFile)) {
                    partFile.copyTo(importedModelFile, overwrite = true)
                    partFile.delete()
                }
                _modelState.value = StemModelState.Ready(
                    path = importedModelFile.absolutePath,
                    sizeBytes = importedModelFile.length(),
                    isCustomImport = true,
                )
            } catch (t: Throwable) {
                if (partFile.exists()) partFile.delete()
                _modelState.value = StemModelState.Error("Invalid model: ${t.message ?: "check HTDemucs ONNX file"}")
            }
        }
    }

    suspend fun removeModels() = withContext(ioDispatcher) {
        officialModelFile.delete()
        importedModelFile.delete()
        _modelState.value = StemModelState.Missing
    }

    private fun validateOnnxTensorSignature(file: File) {
        val env = OrtEnvironment.getEnvironment()
        val opts = OrtSession.SessionOptions()
        try {
            opts.use {
                env.createSession(file.absolutePath, it).use { session ->
                    val mixInfo = session.inputInfo["mix"]?.info as? TensorInfo
                        ?: throw IllegalStateException("Missing input tensor 'mix'")
                    val expectedIn = longArrayOf(1, 2, OverlapAddProcessor.N_SAMPLES.toLong())
                    if (!mixInfo.shape.contentEquals(expectedIn)) {
                        throw IllegalStateException("Expected input shape [1, 2, 343980], got ${mixInfo.shape.contentToString()}")
                    }
                    val stemsInfo = session.outputInfo["stems"]?.info as? TensorInfo
                        ?: throw IllegalStateException("Missing output tensor 'stems'")
                    val expectedOut = longArrayOf(1, 4, 2, OverlapAddProcessor.N_SAMPLES.toLong())
                    if (!stemsInfo.shape.contentEquals(expectedOut)) {
                        throw IllegalStateException("Expected output shape [1, 4, 2, 343980], got ${stemsInfo.shape.contentToString()}")
                    }
                }
            }
        } catch (t: Throwable) {
            throw t
        }
    }

    private fun openFollowingRedirects(startUrl: String, maxRedirects: Int = 6): HttpURLConnection {
        var urlStr = startUrl
        repeat(maxRedirects) {
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 20_000
                readTimeout = 30_000
                requestMethod = "GET"
            }
            val code = conn.responseCode
            if (code in listOf(301, 302, 303, 307, 308)) {
                val next = conn.getHeaderField("Location") ?: throw IllegalStateException("Redirect missing Location header")
                conn.disconnect()
                urlStr = URL(URL(urlStr), next).toString()
            } else {
                return conn
            }
        }
        throw IllegalStateException("Too many redirects downloading model")
    }

    companion object {
        const val MODEL_URL = "https://huggingface.co/StemSplitio/htdemucs-onnx/resolve/main/htdemucs_fp16weights.onnx"
        const val MODEL_FILENAME = "htdemucs_fp16weights.onnx"
        const val IMPORTED_FILENAME = "imported_htdemucs.onnx"
        const val EXPECTED_BYTES = 165_612_636L
        const val EXPECTED_SHA256 = "d05c269d0178d2a72ad484b10b11dd370193fc923201c3b27a99f848745db70a"

        fun sha256Hex(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(65536)
            FileInputStream(file).use { input ->
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    digest.update(buf, 0, n)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }

        fun isValidSha256(actual: String, expected: String): Boolean =
            actual.equals(expected, ignoreCase = true)
    }
}
