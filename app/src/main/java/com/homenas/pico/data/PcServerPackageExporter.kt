package com.homenas.pico.data

import android.content.ContentValues
import android.content.Context
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

data class PcServerExportResult(
    val displayPath: String,
    val bytesWritten: Long,
    val viaPublicDownloads: Boolean,
)

/**
 * Exports the bundled zero-dependency PC Server one-click package (`HomeNAS-PC-Server.zip`)
 * directly into the headset's public `Download/` directory via `MediaStore.Downloads`
 * (requires ZERO extra runtime storage permissions on Android 10+/PICO OS 6!).
 */
object PcServerPackageExporter {
    const val ASSET_PATH = "pc_server/HomeNAS-PC-Server.zip"
    const val EXPORT_FILE_NAME = "HomeNAS-PC-Server.zip"
    const val MIME_ZIP = "application/zip"

    suspend fun exportToDownloads(context: Context): Result<PcServerExportResult> = withContext(Dispatchers.IO) {
        runCatching {
            val payload = context.assets.open(ASSET_PATH).use { it.readBytes() }
            require(payload.isNotEmpty()) { "内置电脑端安装包为空" }

            // Preferred: public Download/ folder via MediaStore.Downloads (visible in PICO File Manager, USB MTP, QQ, WeChat)
            val publicResult = runCatching {
                val resolver = context.contentResolver
                val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
                // Replace any previous copy we own so we never accumulate "(1)", "(2)" clutter
                runCatching {
                    resolver.delete(
                        collection,
                        "${MediaStore.Downloads.DISPLAY_NAME} = ? AND ${MediaStore.Downloads.RELATIVE_PATH} = ?",
                        arrayOf(EXPORT_FILE_NAME, "${Environment.DIRECTORY_DOWNLOADS}/"),
                    )
                }
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, EXPORT_FILE_NAME)
                    put(MediaStore.Downloads.MIME_TYPE, MIME_ZIP)
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val uri = resolver.insert(collection, values)
                    ?: error("MediaStore.Downloads insert returned null")
                try {
                    resolver.openOutputStream(uri, "w")?.use { os ->
                        os.write(payload)
                        os.flush()
                    } ?: error("Cannot open output stream for $uri")
                    val doneValues = ContentValues().apply {
                        put(MediaStore.Downloads.IS_PENDING, 0)
                    }
                    resolver.update(uri, doneValues, null, null)
                } catch (t: Throwable) {
                    runCatching { resolver.delete(uri, null, null) }
                    throw t
                }
                PcServerExportResult(
                    displayPath = "Download/$EXPORT_FILE_NAME",
                    bytesWritten = payload.size.toLong(),
                    viaPublicDownloads = true,
                )
            }.getOrNull()

            if (publicResult != null) return@runCatching publicResult

            // Fallback: app external Downloads directory
            val fallbackDir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
                ?: File(context.filesDir, "downloads")
            if (!fallbackDir.exists()) fallbackDir.mkdirs()
            val outFile = File(fallbackDir, EXPORT_FILE_NAME)
            outFile.writeBytes(payload)
            PcServerExportResult(
                displayPath = outFile.absolutePath,
                bytesWritten = payload.size.toLong(),
                viaPublicDownloads = false,
            )
        }
    }
}
