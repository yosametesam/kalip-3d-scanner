package com.kalip3d.scanner.export

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File

data class SavedExportResult(
    val ok: Boolean,
    val displayPath: String,
    val contentUri: Uri?,
    val bytes: Int,
    val mimeType: String,
    val error: String? = null
)

/**
 * Exports 3D scans (.glb, .ply, .obj, .stl) into user-visible public Downloads/Kalip3D/
 * and 360° turntable videos (.webm / .mp4) into public Movies/Kalip3D/ via Android MediaStore
 * (no Android/data hiding, no legacy storage permissions needed on Android 10–16).
 */
object MediaStoreExportManager {

    private const val SUBFOLDER = "Kalip3D"

    fun saveModelToDownloads(
        context: Context,
        filename: String,
        bytes: ByteArray,
        mimeType: String
    ): SavedExportResult {
        val safeName = sanitizeFilename(filename)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return try {
                val resolver = context.contentResolver
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, safeName)
                    put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$SUBFOLDER")
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: return SavedExportResult(false, "", null, 0, mimeType, "MediaStore.Downloads insert failed")

                resolver.openOutputStream(uri)?.use { out ->
                    out.write(bytes)
                    out.flush()
                } ?: return SavedExportResult(false, "", null, 0, mimeType, "Cannot open output stream")

                val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                resolver.update(uri, done, null, null)

                SavedExportResult(
                    ok = true,
                    displayPath = "Downloads/$SUBFOLDER/$safeName",
                    contentUri = uri,
                    bytes = bytes.size,
                    mimeType = mimeType
                )
            } catch (t: Throwable) {
                SavedExportResult(false, "", null, 0, mimeType, t.message ?: "Export failed")
            }
        }
        return saveLegacyPublicFile(Environment.DIRECTORY_DOWNLOADS, safeName, bytes, mimeType)
    }

    fun saveVideoToMovies(
        context: Context,
        filename: String,
        bytes: ByteArray,
        mimeType: String
    ): SavedExportResult {
        val safeName = sanitizeFilename(filename)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return try {
                val resolver = context.contentResolver
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, safeName)
                    put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/$SUBFOLDER")
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                    ?: return SavedExportResult(false, "", null, 0, mimeType, "MediaStore.Video insert failed")

                resolver.openOutputStream(uri)?.use { out ->
                    out.write(bytes)
                    out.flush()
                } ?: return SavedExportResult(false, "", null, 0, mimeType, "Cannot open video output stream")

                val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                resolver.update(uri, done, null, null)

                SavedExportResult(
                    ok = true,
                    displayPath = "Movies/$SUBFOLDER/$safeName",
                    contentUri = uri,
                    bytes = bytes.size,
                    mimeType = mimeType
                )
            } catch (t: Throwable) {
                SavedExportResult(false, "", null, 0, mimeType, t.message ?: "Video export failed")
            }
        }
        return saveLegacyPublicFile(Environment.DIRECTORY_MOVIES, safeName, bytes, mimeType)
    }

    fun createShareIntent(uri: Uri, mimeType: String, title: String): Intent {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, title)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(send, title).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    @Suppress("DEPRECATION")
    private fun saveLegacyPublicFile(
        dirType: String,
        safeName: String,
        bytes: ByteArray,
        mimeType: String
    ): SavedExportResult {
        return try {
            val base = Environment.getExternalStoragePublicDirectory(dirType)
            val dir = File(base, SUBFOLDER).apply { mkdirs() }
            val file = File(dir, safeName)
            file.writeBytes(bytes)
            SavedExportResult(true, "$dirType/$SUBFOLDER/$safeName", Uri.fromFile(file), bytes.size, mimeType)
        } catch (t: Throwable) {
            SavedExportResult(false, "", null, 0, mimeType, t.message ?: "Legacy save failed")
        }
    }

    fun sanitizeFilename(raw: String): String {
        return raw.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "kalip3d_export.bin" }
    }
}
