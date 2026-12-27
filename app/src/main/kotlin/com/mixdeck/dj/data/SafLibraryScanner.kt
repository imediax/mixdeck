package com.mixdeck.dj.data

import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.DocumentsContract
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
    private val childProjection = arrayOf(
        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        DocumentsContract.Document.COLUMN_MIME_TYPE,
        DocumentsContract.Document.COLUMN_SIZE,
        DocumentsContract.Document.COLUMN_LAST_MODIFIED,
    )

    fun persistTreePermission(treeUri: Uri): String {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION
        context.contentResolver.takePersistableUriPermission(treeUri, flags)
        val doc = DocumentFile.fromTreeUri(context, treeUri)
        return doc?.name ?: treeUri.lastPathSegment?.substringAfterLast(':') ?: "Music Folder"
    }

    fun scanFolder(folderUriString: String, recursive: Boolean = false): FolderScanResult {
        val uri = Uri.parse(folderUriString)
        val parentDocId = resolveDocumentId(uri)
            ?: throw SecurityException("Invalid folder URI. Please re-select folder.")

        val subfolders = mutableListOf<BrowserFolderItem>()
        val tracks = mutableListOf<TrackMetadata>()

        queryChildren(uri, parentDocId, folderUriString, recursive, subfolders, tracks)
        subfolders.sortBy { it.name.lowercase(Locale.US) }
        tracks.sortBy { it.title.lowercase(Locale.US) }
        return FolderScanResult(subfolders, tracks)
    }

    fun scanAllAudioRecursive(folderUriString: String): List<TrackMetadata> {
        val uri = Uri.parse(folderUriString)
        val parentDocId = resolveDocumentId(uri) ?: return emptyList()
        val tracks = mutableListOf<TrackMetadata>()
        queryChildren(uri, parentDocId, folderUriString, recursive = true, subfolders = null, tracks = tracks)
        return tracks
    }

    private fun resolveDocumentId(uri: Uri): String? = try {
        if (DocumentsContract.isDocumentUri(context, uri)) {
            DocumentsContract.getDocumentId(uri)
        } else {
            DocumentsContract.getTreeDocumentId(uri)
        }
    } catch (_: Exception) {
        null
    }

    private fun queryChildren(
        treeUri: Uri,
        parentDocId: String,
        rootFolderUri: String,
        recursive: Boolean,
        subfolders: MutableList<BrowserFolderItem>?,
        tracks: MutableList<TrackMetadata>,
    ) {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val cursor = try {
            context.contentResolver.query(childrenUri, childProjection, null, null, null)
        } catch (se: SecurityException) {
            throw SecurityException("Folder access expired or denied. Please re-select folder.", se)
        } ?: return

        cursor.use { c ->
            val idIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val mimeIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
            val sizeIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
            val modIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)

            while (c.moveToNext()) {
                if (idIdx < 0) continue
                val childDocId = c.getString(idIdx) ?: continue
                val name = if (nameIdx >= 0) c.getString(nameIdx) ?: continue else continue
                val mime = if (mimeIdx >= 0) c.getString(mimeIdx) ?: "" else ""
                val size = if (sizeIdx >= 0 && !c.isNull(sizeIdx)) c.getLong(sizeIdx) else 0L
                val modified = if (modIdx >= 0 && !c.isNull(modIdx)) c.getLong(modIdx) else 0L

                val childUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childDocId)
                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                    subfolders?.add(BrowserFolderItem(uriString = childUri.toString(), name = name))
                    if (recursive) {
                        queryChildren(treeUri, childDocId, rootFolderUri, true, subfolders = null, tracks = tracks)
                    }
                } else if (isSupportedAudio(name, mime)) {
                    tracks += buildTrackMetadata(childUri, name, size, modified, rootFolderUri)
                }
            }
        }
    }

    private fun isSupportedAudio(name: String, mime: String): Boolean {
        val lowerName = name.lowercase(Locale.US)
        val lowerMime = mime.lowercase(Locale.US)
        return lowerName.endsWith(".mp3") || lowerName.endsWith(".wav") ||
            lowerMime == "audio/mpeg" || lowerMime == "audio/wav" || lowerMime == "audio/x-wav"
    }

    private fun buildTrackMetadata(
        uri: Uri,
        displayName: String,
        size: Long,
        modified: Long,
        folderUri: String,
    ): TrackMetadata {
        val uriStr = uri.toString()
        val hash = computeTrackHash(uriStr, size, modified)

        var title = displayName.substringBeforeLast('.')
        var artist = ""
        var durationMs = 0L

        val mmr = MediaMetadataRetriever()
        try {
            mmr.setDataSource(context, uri)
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
