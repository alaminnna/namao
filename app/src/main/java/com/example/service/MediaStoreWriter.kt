package com.example.service

import android.app.DownloadManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.example.domain.logic.UrlExtractor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

data class SavedFileResult(
    val uriString: String,
    val finalFileName: String,
    val bytesWritten: Long,
)

class MediaStoreWriter(private val context: Context) {

    fun tempDirectory(): File {
        // Use fast internal ext4/f2fs storage (filesDir) instead of FUSE external storage
        // to prevent severe random-write throttling across multi-connection workers.
        return File(context.filesDir, "temp_downloads").apply { mkdirs() }
    }

    fun createTempFile(downloadId: String, ext: String): File {
        return File(tempDirectory(), "dl_${downloadId}.${ext.ifBlank { "bin" }}")
    }

    fun hasEnoughFreeSpace(requiredBytes: Long): Boolean {
        if (requiredBytes <= 0L) return true
        return try {
            val stat = StatFs(context.filesDir.absolutePath)
            val available = stat.availableBytes
            available > requiredBytes + (16L * 1024L * 1024L)
        } catch (_: Exception) {
            true
        }
    }

    fun availableSpaceBytes(): Long {
        return try {
            StatFs(context.filesDir.absolutePath).availableBytes
        } catch (_: Exception) {
            0L
        }
    }

    suspend fun saveToPublicDownloads(
        tempFile: File,
        desiredFileName: String,
        mimeType: String,
        folderName: String,
    ): SavedFileResult = withContext(Dispatchers.IO) {
        val cleanFolder = UrlExtractor.sanitizeFileName(folderName, "Namao")
            .replace(".", "_")
            .ifBlank { "Namao" }
        val safeName = UrlExtractor.sanitizeFileName(desiredFileName)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            saveViaMediaStore(tempFile, safeName, mimeType, cleanFolder)
        } else {
            saveLegacyDownloads(tempFile, safeName, mimeType, cleanFolder)
        }
    }

    private fun saveViaMediaStore(
        tempFile: File,
        safeName: String,
        mimeType: String,
        folderName: String,
    ): SavedFileResult {
        val resolver = context.contentResolver
        val relativePath = "${Environment.DIRECTORY_DOWNLOADS}/$folderName"
        val uniqueName = resolveUniqueMediaStoreName(safeName, relativePath)

        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, uniqueName)
            put(MediaStore.Downloads.MIME_TYPE, mimeType)
            put(MediaStore.Downloads.RELATIVE_PATH, relativePath)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }

        val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val itemUri = resolver.insert(collection, values)
            ?: throw IllegalStateException("Could not create Downloads entry in MediaStore")

        var totalWritten = 0L
        try {
            resolver.openOutputStream(itemUri, "w")?.use { output ->
                FileInputStream(tempFile).use { input ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE * 4)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                        totalWritten += read
                    }
                    output.flush()
                }
            } ?: throw IllegalStateException("Failed to open MediaStore output stream")

            val publishValues = ContentValues().apply {
                put(MediaStore.Downloads.IS_PENDING, 0)
            }
            resolver.update(itemUri, publishValues, null, null)
            tempFile.delete()
            return SavedFileResult(
                uriString = itemUri.toString(),
                finalFileName = uniqueName,
                bytesWritten = totalWritten,
            )
        } catch (t: Throwable) {
            runCatching { resolver.delete(itemUri, null, null) }
            throw t
        }
    }

    private fun resolveUniqueMediaStoreName(desiredName: String, relativePath: String): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return desiredName
        val resolver = context.contentResolver
        val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val dotIndex = desiredName.lastIndexOf('.')
        val base = if (dotIndex > 0) desiredName.substring(0, dotIndex) else desiredName
        val ext = if (dotIndex > 0) desiredName.substring(dotIndex) else ""

        var candidate = desiredName
        var counter = 1
        while (counter < 100) {
            val exists = resolver.query(
                collection,
                arrayOf(MediaStore.Downloads._ID),
                "${MediaStore.Downloads.DISPLAY_NAME} = ? AND ${MediaStore.Downloads.RELATIVE_PATH} LIKE ?",
                arrayOf(candidate, "$relativePath%"),
                null,
            )?.use { it.count > 0 } ?: false

            if (!exists) return candidate
            candidate = "$base ($counter)$ext"
            counter++
        }
        return "${base}_${System.currentTimeMillis()}$ext"
    }

    @Suppress("DEPRECATION")
    private fun saveLegacyDownloads(
        tempFile: File,
        safeName: String,
        mimeType: String,
        folderName: String,
    ): SavedFileResult {
        val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val targetDir = File(downloadsDir, folderName).apply { mkdirs() }
        val targetFile = resolveUniqueFile(targetDir, safeName)

        var totalWritten = 0L
        FileInputStream(tempFile).use { input ->
            FileOutputStream(targetFile).use { output ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE * 4)
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    output.write(buffer, 0, read)
                    totalWritten += read
                }
                output.flush()
            }
        }
        tempFile.delete()
        MediaScannerConnection.scanFile(context, arrayOf(targetFile.absolutePath), arrayOf(mimeType), null)
        val providerUri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            targetFile,
        )
        return SavedFileResult(
            uriString = providerUri.toString(),
            finalFileName = targetFile.name,
            bytesWritten = totalWritten,
        )
    }

    private fun resolveUniqueFile(dir: File, desiredName: String): File {
        var candidate = File(dir, desiredName)
        if (!candidate.exists()) return candidate
        val dotIndex = desiredName.lastIndexOf('.')
        val base = if (dotIndex > 0) desiredName.substring(0, dotIndex) else desiredName
        val ext = if (dotIndex > 0) desiredName.substring(dotIndex) else ""
        var counter = 1
        while (candidate.exists() && counter < 100) {
            candidate = File(dir, "$base ($counter)$ext")
            counter++
        }
        return candidate
    }

    fun openFile(uriString: String, mimeType: String): Boolean {
        return try {
            val uri = Uri.parse(uriString)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mimeType.ifBlank { "*/*" })
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(intent, "Open with").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (_: Exception) {
            false
        }
    }

    fun shareFile(uriString: String, mimeType: String, title: String): Boolean {
        return try {
            val uri = Uri.parse(uriString)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = mimeType.ifBlank { "*/*" }
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, title)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(intent, "Share $title").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (_: Exception) {
            false
        }
    }

    fun openDownloadsFolder(): Boolean {
        return try {
            val intent = Intent(DownloadManager.ACTION_VIEW_DOWNLOADS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun deleteSavedFile(uriString: String?) {
        if (uriString.isNullOrBlank()) return
        runCatching {
            val uri = Uri.parse(uriString)
            context.contentResolver.delete(uri, null, null)
        }
    }

    fun clearTempFiles(): Long {
        var cleared = 0L
        tempDirectory().listFiles()?.forEach { file ->
            cleared += file.length()
            file.delete()
        }
        return cleared
    }

    fun tempCacheSizeBytes(): Long {
        return tempDirectory().listFiles()?.sumOf { it.length() } ?: 0L
    }
}
