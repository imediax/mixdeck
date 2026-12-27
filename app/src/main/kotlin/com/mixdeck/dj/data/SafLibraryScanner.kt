package com.mixdeck.dj.data

import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.mixdeck.dj.model.BrowserFolderItem
import com.mixdeck.dj.model.TrackMetadata
import dagger.hilt.android.qualifiers.ApplicationContext
import java.security.MessageDigest
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

data class FolderScanResult(
    val subfolders: List<BrowserFolderItem>,
    val tracks: List<TrackMetadata>,
)

@Singleton
class SafLibraryScanner @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    fun persistTreePermission(treeUri: Uri): String {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION
        context.contentResolver.takePersistableUriPermission(treeUri, flags)
        val doc = DocumentFile.fromTreeUri(context, treeUri)
        return doc?.name ?: treeUri.lastPathSegment?.substringAfterLast(':') ?: "Music Folder"
    }

    fun scanFolder(folderUriString: String, recursive: Boolean = false): FolderScanResult {
        val uri = Uri.parse(folderUriString)
        val root = DocumentFile.fromTreeUri(context, uri)
            ?: return FolderScanResult(emptyList(), emptyList())
        if (!root.canRead()) {
            throw SecurityException("Folder access expired or denied. Please re-select folder.")
        }

        val subfolders = mutableListOf<BrowserFolderItem>()
        val tracks = mutableListOf<TrackMetadata>()

        val children = root.listFiles().sortedBy { it.name?.lowercase(Locale.US) ?: "" }
        for (child in children) {
            if (child.isDirectory) {
                subfolders += BrowserFolderItem(
                    uriString = child.uri.toString(),
                    name = child.name ?: "Subfolder",
                )
                if (recursive) {
                    val nested = scanFolderRecursive(child, folderUriString)
                    tracks += nested
                }
            } else if (child.isFile && isSupportedAudio(child)) {
                buildTrackMetadata(child, folderUriString)?.let { tracks += it }
            }
        }
        return FolderScanResult(subfolders, tracks)
    }

    fun scanAllAudioRecursive(folderUriString: String): List<TrackMetadata> {
        val uri = Uri.parse(folderUriString)
        val root = DocumentFile.fromTreeUri(context, uri) ?: return emptyList()
        if (!root.canRead()) return emptyList()
        return scanFolderRecursive(root, folderUriString)
    }

    private fun scanFolderRecursive(dir: DocumentFile, rootFolderUri: String): List<TrackMetadata> {
        val results = mutableListOf<TrackMetadata>()
        for (child in dir.listFiles()) {
            if (child.isDirectory) {
                results += scanFolderRecursive(child, rootFolderUri)
            } else if (child.isFile && isSupportedAudio(child)) {
                buildTrackMetadata(child, rootFolderUri)?.let { results += it }
            }
        }
        return results
    }

    private fun isSupportedAudio(file: DocumentFile): Boolean {
        val name = file.name?.lowercase(Locale.US) ?: return false
        val mime = file.type?.lowercase(Locale.US) ?: ""
        return name.endsWith(".mp3") || name.endsWith(".wav") ||
            mime == "audio/mpeg" || mime == "audio/wav" || mime == "audio/x-wav"
    }

    private fun buildTrackMetadata(file: DocumentFile, folderUri: String): TrackMetadata? {
        val uriStr = file.uri.toString()
        val displayName = file.name ?: return null
        val size = file.length()
        val modified = file.lastModified()
        val hash = computeTrackHash(uriStr, size, modified)

        var title = displayName.substringBeforeLast('.')
        var artist = ""
        var durationMs = 0L
        var id3Bpm: Double? = null

        val mmr = MediaMetadataRetriever()
        try {
            mmr.setDataSource(context, file.uri)
            mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                ?.takeIf { it.isNotBlank() }?.let { title = it.trim() }
            mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                ?.takeIf { it.isNotBlank() }?.let { artist = it.trim() }
            mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()?.let { durationMs = it }
        } catch (_: Exception) {
            // Keep filename-based metadata even if tag container is unusual
        } finally {
            try { mmr.release() } catch (_: Exception) {}
        }

        return TrackMetadata(
            uriString = uriStr,
            trackHash = hash,
            title = title,
            artist = artist,
            durationMs = durationMs,
            fileSizeBytes = size,
            lastModifiedMs = modified,
            folderUri = folderUri,
            bpm = id3Bpm,
        )
    }

    companion object {
        fun computeTrackHash(uriString: String, fileSize: Long, lastModifiedMs: Long): String {
            val md = MessageDigest.getInstance("SHA-256")
            md.update("$uriString|$fileSize|$lastModifiedMs".toByteArray(Charsets.UTF_8))
            return md.digest().take(12).joinToString("") { "%02x".format(it) }
        }
    }
}
