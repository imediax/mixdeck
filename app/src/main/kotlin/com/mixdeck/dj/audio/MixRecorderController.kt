package com.mixdeck.dj.audio

import android.content.ContentValues
import android.content.Context
import android.os.Environment
import android.provider.MediaStore
import com.mixdeck.dj.di.AppScope
import com.mixdeck.dj.di.IoDispatcher
import com.mixdeck.dj.model.RecordingFormat
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class MixRecorderController @Inject constructor(
    @ApplicationContext private val context: Context,
    private val engine: DjEngineController,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    @AppScope private val appScope: CoroutineScope,
) {
    private var drainJob: Job? = null
    private var activeTempFile: File? = null
    private var activeFormat: RecordingFormat = RecordingFormat.WAV
    private var activeDisplayName: String = ""

    fun setFormat(format: RecordingFormat) {
        if (engine.session.value.recording.isRecording) return
        engine.updateSession { it.copy(recording = it.recording.copy(format = format)) }
    }

    fun toggleRecording() {
        if (engine.session.value.recording.isRecording) {
            stopRecording()
        } else {
            startRecording()
        }
    }

    fun startRecording() {
        if (engine.session.value.recording.isRecording) return
        val format = engine.session.value.recording.format
        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val fileName = "MixDeck_$timestamp.${format.extension}"
        val tempFile = File(context.cacheDir, "rec_$fileName")

        activeTempFile = tempFile
        activeFormat = format
        activeDisplayName = fileName

        engine.updateSession {
            it.copy(
                recording = it.recording.copy(
                    isRecording = true,
                    elapsedMs = 0L,
                    error = null,
                ),
            )
        }
        engine.updateForegroundServiceState("Recording live mix ($fileName)…")
        engine.getNativeEngine().startRecording()

        drainJob = appScope.launch(ioDispatcher) {
            var writer: Closeable? = null
            try {
                val pcmBuf = ShortArray(8192)
                writer = when (format) {
                    RecordingFormat.WAV -> WavFileWriter(tempFile)
                    RecordingFormat.AAC -> AacFileWriter(tempFile)
                }
                while (isActive) {
                    val read = engine.getNativeEngine().drainRecordingPcm(pcmBuf)
                    if (read > 0) {
                        when (writer) {
                            is WavFileWriter -> writer.writePcm16(pcmBuf, read)
                            is AacFileWriter -> writer.writePcm16(pcmBuf, read)
                        }
                    } else {
                        delay(10L)
                    }
                }
                // Final tail drain on stop
                while (true) {
                    val tail = engine.getNativeEngine().drainRecordingPcm(pcmBuf)
                    if (tail <= 0) break
                    when (writer) {
                        is WavFileWriter -> writer.writePcm16(pcmBuf, tail)
                        is AacFileWriter -> writer.writePcm16(pcmBuf, tail)
                    }
                }
            } catch (t: Throwable) {
                engine.updateSession {
                    it.copy(recording = it.recording.copy(isRecording = false, error = t.message))
                }
                engine.postStatus("Recording error: ${t.message ?: "failed"}")
            } finally {
                try { writer?.close() } catch (_: Exception) {}
            }
        }
    }

    fun stopRecording() {
        val job = drainJob
        drainJob = null
        val tempFile = activeTempFile
        val format = activeFormat
        val displayName = activeDisplayName
        activeTempFile = null

        engine.getNativeEngine().stopRecording()
        engine.updateSession { it.copy(recording = it.recording.copy(isRecording = false)) }
        engine.updateForegroundServiceState()

        if (tempFile == null) return

        appScope.launch(ioDispatcher) {
            job?.cancel()
            job?.join()
            try {
                val savedLocation = exportToMediaStore(tempFile, displayName, format)
                tempFile.delete()
                engine.updateSession {
                    it.copy(recording = it.recording.copy(lastSavedPath = savedLocation, error = null))
                }
                engine.postStatus("Saved recording: $savedLocation")
            } catch (t: Throwable) {
                engine.updateSession {
                    it.copy(recording = it.recording.copy(error = t.message ?: "Export failed"))
                }
                engine.postStatus("Export failed: ${t.message ?: "error"}")
            }
        }
    }

    private suspend fun exportToMediaStore(src: File, displayName: String, format: RecordingFormat): String =
        withContext(ioDispatcher) {
            if (!src.exists() || src.length() < 44L) {
                throw IllegalStateException("Recorded file is empty")
            }
            val resolver = context.contentResolver
            val relativePath = "${Environment.DIRECTORY_MUSIC}/MixDeck"
            val values = ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, displayName)
                put(MediaStore.Audio.Media.MIME_TYPE, format.mimeType)
                put(MediaStore.Audio.Media.RELATIVE_PATH, relativePath)
                put(MediaStore.Audio.Media.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("MediaStore rejected recording")

            try {
                resolver.openOutputStream(uri)?.use { out ->
                    FileInputStream(src).use { input ->
                        input.copyTo(out, bufferSize = 65536)
                    }
                    out.flush()
                } ?: throw IllegalStateException("Cannot write to MediaStore URI")

                val done = ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }
                resolver.update(uri, done, null, null)
            } catch (t: Throwable) {
                resolver.delete(uri, null, null)
                throw t
            }
            "$relativePath/$displayName"
        }
}
