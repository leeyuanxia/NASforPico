package com.homenas.pico.data

import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * Memory-bounded LRU thumbnail cache with concurrent fetch limiting so scrolling
 * large photo folders remains smooth at 90 fps without saturating the NAS server.
 */
object ThumbnailCache {
    private const val MAX_CACHE_KB = 40 * 1024 // 40 MB
    private val fetchSemaphore = Semaphore(permits = 4)

    private val cache = object : LruCache<String, ImageBitmap>(MAX_CACHE_KB) {
        override fun sizeOf(key: String, value: ImageBitmap): Int {
            return ((value.width.toLong() * value.height.toLong() * 4L) / 1024L)
                .toInt()
                .coerceAtLeast(1)
        }
    }

    fun get(key: String): ImageBitmap? = synchronized(cache) { cache.get(key) }

    fun clear() = synchronized(cache) { cache.evictAll() }

    fun cacheKey(client: NasApiClient, entry: NasEntry, width: Int = 320): String = when (entry.origin) {
        EntryOrigin.LOCAL -> "local|${entry.path}|${entry.mtime}|$width"
        EntryOrigin.CLOUD, EntryOrigin.WEB -> "remote|${entry.streamUrl.ifBlank { entry.path }}|${entry.mtime}|$width"
        EntryOrigin.NAS -> "${client.baseUrl}|${entry.path}|${entry.mtime}|$width"
    }

    fun supportsThumbnail(entry: NasEntry): Boolean =
        entry.kind == FileKind.IMAGE || (entry.origin == EntryOrigin.LOCAL && entry.kind == FileKind.VIDEO)

    suspend fun getOrLoad(
        client: NasApiClient,
        entry: NasEntry,
        width: Int = 320,
    ): ImageBitmap? {
        if (!supportsThumbnail(entry)) return null
        val key = cacheKey(client, entry, width)
        get(key)?.let { return it }
        return fetchSemaphore.withPermit {
            get(key)?.let { return@withPermit it }
            val bmp = when (entry.origin) {
                EntryOrigin.LOCAL -> LocalFileRepository.decodeLocalThumbnail(entry, width)
                EntryOrigin.CLOUD, EntryOrigin.WEB -> {
                    val u = entry.streamUrl
                    if (u.isBlank()) null
                    else CloudDriveRepository.fetchImageBitmap(
                        url = u,
                        headers = entry.httpHeaders,
                        maxDimension = width,
                        trustSelfSignedLan = client.trustSelfSignedLan,
                    ).getOrNull()
                }
                EntryOrigin.NAS -> client.fetchThumbnail(entry.path, width)
            } ?: return@withPermit null
            val imageBitmap = bmp.asImageBitmap()
            synchronized(cache) { cache.put(key, imageBitmap) }
            imageBitmap
        }
    }

    suspend fun getOrLoad(
        client: NasApiClient,
        path: String,
        mtime: Long,
        width: Int = 320,
    ): ImageBitmap? {
        val key = "${client.baseUrl}|$path|$mtime|$width"
        get(key)?.let { return it }
        return fetchSemaphore.withPermit {
            get(key)?.let { return@withPermit it }
            val bmp = client.fetchThumbnail(path, width) ?: return@withPermit null
            val imageBitmap = bmp.asImageBitmap()
            synchronized(cache) { cache.put(key, imageBitmap) }
            imageBitmap
        }
    }
}
