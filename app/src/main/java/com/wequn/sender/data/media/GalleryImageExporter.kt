package com.wequn.sender.data.media

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Exports template images into the public Pictures/WeChatAdSender album with fresh,
 * strictly ordered timestamps so they appear at the very top of WeChat's gallery picker.
 */
object GalleryImageExporter {

    private const val ALBUM_SUBDIR = "WeChatAdSender"

    data class ExportedBatch(
        val uris: List<Uri>,
        val count: Int
    )

    suspend fun exportForWeChatPicker(
        context: Context,
        imagePaths: List<String>
    ): ExportedBatch = withContext(Dispatchers.IO) {
        val existingFiles = imagePaths
            .map { File(it) }
            .filter { it.exists() && it.length() > 0L }

        if (existingFiles.isEmpty()) {
            return@withContext ExportedBatch(emptyList(), 0)
        }

        // Remove any previously exported temporary images from this app first
        cleanupPreviousExports(context)

        val resolver = context.contentResolver
        val exportedUris = mutableListOf<Uri>()

        // WeChat sorts gallery newest-first (left to right in top row).
        // Insert image2 first, wait 1.1s so filesystem mtime & MediaStore DATE_MODIFIED strictly increase,
        // then insert image1 so image1 appears #1 and image2 appears #2 reliably on Android 10-15.
        val orderedForInsertion = existingFiles.reversed()
        orderedForInsertion.forEachIndexed { index, file ->
            if (index > 0) {
                delay(1100L)
            }
            val timestampMs = System.currentTimeMillis()
            val timestampSec = timestampMs / 1000L
            val mimeType = detectMimeType(file)
            val extension = when (mimeType) {
                "image/png" -> "png"
                "image/webp" -> "webp"
                else -> "jpg"
            }
            val displayName = "wequn_ad_${timestampMs}_${index + 1}.$extension"

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
                    put(MediaStore.Images.Media.MIME_TYPE, mimeType)
                    put(
                        MediaStore.Images.Media.RELATIVE_PATH,
                        "${Environment.DIRECTORY_PICTURES}/$ALBUM_SUBDIR"
                    )
                    put(MediaStore.Images.Media.DATE_ADDED, timestampSec)
                    put(MediaStore.Images.Media.DATE_MODIFIED, timestampSec)
                    put(MediaStore.Images.Media.DATE_TAKEN, timestampMs)
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }

                val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                if (uri != null) {
                    val copied = runCatching {
                        resolver.openOutputStream(uri)?.use { out ->
                            file.inputStream().use { input -> input.copyTo(out) }
                        }
                        val publishValues = ContentValues().apply {
                            put(MediaStore.Images.Media.IS_PENDING, 0)
                            put(MediaStore.Images.Media.DATE_MODIFIED, timestampSec)
                        }
                        resolver.update(uri, publishValues, null, null)
                        true
                    }.getOrDefault(false)

                    if (copied) {
                        exportedUris.add(uri)
                    } else {
                        runCatching { resolver.delete(uri, null, null) }
                    }
                }
            } else {
                @Suppress("DEPRECATION")
                val picturesDir = Environment.getExternalStoragePublicDirectory(
                    Environment.DIRECTORY_PICTURES
                )
                val targetDir = File(picturesDir, ALBUM_SUBDIR).apply { mkdirs() }
                val dest = File(targetDir, displayName)
                val copied = runCatching {
                    file.copyTo(dest, overwrite = true)
                    dest.setLastModified(timestampMs)
                    true
                }.getOrDefault(false)

                if (copied) {
                    MediaScannerConnection.scanFile(
                        context,
                        arrayOf(dest.absolutePath),
                        arrayOf(mimeType),
                        null
                    )
                    exportedUris.add(Uri.fromFile(dest))
                }
            }
        }

        ExportedBatch(uris = exportedUris, count = exportedUris.size)
    }

    fun cleanupPreviousExports(context: Context, specificUris: List<Uri> = emptyList()) {
        val resolver = context.contentResolver
        specificUris.forEach { uri ->
            runCatching {
                if (uri.scheme == "content") {
                    resolver.delete(uri, null, null)
                } else if (uri.scheme == "file" && uri.path != null) {
                    File(uri.path!!).delete()
                }
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching {
                val selection = "${MediaStore.Images.Media.DISPLAY_NAME} LIKE ?"
                val selectionArgs = arrayOf("wequn_ad_%")
                resolver.delete(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    selection,
                    selectionArgs
                )
            }
        } else {
            runCatching {
                @Suppress("DEPRECATION")
                val picturesDir = Environment.getExternalStoragePublicDirectory(
                    Environment.DIRECTORY_PICTURES
                )
                val targetDir = File(picturesDir, ALBUM_SUBDIR)
                targetDir.listFiles()
                    ?.filter { it.name.startsWith("wequn_ad_") }
                    ?.forEach { it.delete() }
            }
        }
    }

    private fun detectMimeType(file: File): String = when (file.extension.lowercase()) {
        "png" -> "image/png"
        "webp" -> "image/webp"
        else -> "image/jpeg"
    }
}
