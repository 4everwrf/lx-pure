package com.lxpure.music.core.player

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.Cache as Media3Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import coil.ImageLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Cache
import java.io.File

/**
 * Disk-backed LRU audio stream cache + image/HTTP cache coordinator.
 * Eliminates repeated cellular downloads on replay, single-loop, and seek-back
 * while keeping RAM usage strictly bounded.
 */
@OptIn(UnstableApi::class)
class MediaCacheManager(
    context: Context,
    private val httpDiskCache: Cache?
) {
    companion object {
        const val MAX_AUDIO_CACHE_BYTES: Long = 300L * 1024L * 1024L // 300 MB disk LRU
        const val MAX_IMAGE_DISK_CACHE_BYTES: Long = 64L * 1024L * 1024L // 64 MB image LRU

        /**
         * Inspects an existing Media3 [Media3Cache] entry before ExoPlayer opens it and evicts it
         * if the cached upstream content metadata / offset-0 binary header indicates a VIP preview
         * or truncated clip. Uses only authoritative upstream [ContentMetadata.getContentLength]
         * (never partial cached bytes) so partially-buffered full tracks are never falsely evicted.
         */
        @OptIn(UnstableApi::class)
        internal fun evictIfSuspectedPreviewFromCache(
            cache: Media3Cache,
            cacheKey: String?,
            expectedDurationMs: Long
        ): Boolean {
            if (cacheKey.isNullOrBlank() ||
                expectedDurationMs < PlaybackRecoveryPolicy.MIN_EXPECTED_DURATION_FOR_NOTICE_STUB_CHECK_MS
            ) {
                return false
            }
            return runCatching {
                val contentLength = ContentMetadata.getContentLength(cache.getContentMetadata(cacheKey))
                    .takeIf { it > 0L }
                val firstSpan = cache.getCachedSpans(cacheKey)
                    .firstOrNull { it.isCached && it.position == 0L && it.file != null }
                val spanFile = firstSpan?.file
                val headerBytes = if (spanFile != null && spanFile.isFile) {
                    runCatching {
                        val maxRead = minOf(spanFile.length(), PlaybackRecoveryPolicy.STREAM_PROBE_RANGE_BYTES.toLong())
                            .coerceAtLeast(0L)
                            .toInt()
                        if (maxRead <= 0) {
                            ByteArray(0)
                        } else {
                            val buf = ByteArray(maxRead)
                            spanFile.inputStream().use { input ->
                                var offset = 0
                                while (offset < maxRead) {
                                    val read = input.read(buf, offset, maxRead - offset)
                                    if (read <= 0) break
                                    offset += read
                                }
                                if (offset == maxRead) buf else buf.copyOf(offset)
                            }
                        }
                    }.getOrDefault(ByteArray(0))
                } else {
                    ByteArray(0)
                }
                if (headerBytes.isEmpty() && contentLength == null) {
                    return@runCatching false
                }
                val inspection = PlaybackRecoveryPolicy.inspectAudioHeader(headerBytes, contentLength)
                if (PlaybackRecoveryPolicy.isSuspectedPreviewOrNoticeProbeResult(expectedDurationMs, contentLength, inspection)) {
                    cache.removeResource(cacheKey)
                    true
                } else {
                    false
                }
            }.getOrDefault(false)
        }
    }

    private val appContext = context.applicationContext
    private val audioCacheDir = File(appContext.cacheDir, "audio_stream_cache")
    private val imageCacheDir = File(appContext.cacheDir, "image_cache")
    private val cacheLock = Any()

    @Volatile
    private var simpleCache: SimpleCache? = null

    fun getAudioCache(): SimpleCache {
        simpleCache?.let { return it }
        return synchronized(cacheLock) {
            simpleCache ?: run {
                if (!audioCacheDir.exists()) audioCacheDir.mkdirs()
                SimpleCache(
                    audioCacheDir,
                    LeastRecentlyUsedCacheEvictor(MAX_AUDIO_CACHE_BYTES),
                    StandaloneDatabaseProvider(appContext)
                ).also { simpleCache = it }
            }
        }
    }

    fun wrapWithAudioCache(upstreamFactory: DataSource.Factory): DataSource.Factory {
        return CacheDataSource.Factory()
            .setCache(getAudioCache())
            .setUpstreamDataSourceFactory(upstreamFactory)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }

    /**
     * Evicts a single stream cache key (e.g. if a truncated/corrupted partial stream caused a playback error).
     */
    fun removeCacheKey(cacheKey: String?) {
        if (cacheKey.isNullOrBlank()) return
        runCatching {
            getAudioCache().removeResource(cacheKey)
        }
    }

    /**
     * Inspects an existing SimpleCache entry before ExoPlayer opens it and evicts it if the cached
     * upstream content metadata / offset-0 binary header indicates a VIP preview or truncated clip.
     */
    fun evictIfSuspectedPreview(cacheKey: String?, expectedDurationMs: Long): Boolean {
        if (cacheKey.isNullOrBlank() ||
            expectedDurationMs < PlaybackRecoveryPolicy.MIN_EXPECTED_DURATION_FOR_NOTICE_STUB_CHECK_MS
        ) {
            return false
        }
        return runCatching {
            evictIfSuspectedPreviewFromCache(
                cache = getAudioCache(),
                cacheKey = cacheKey,
                expectedDurationMs = expectedDurationMs
            )
        }.getOrDefault(false)
    }

    suspend fun calculateTotalCacheBytes(): Long = withContext(Dispatchers.IO) {
        val audioBytes = runCatching { simpleCache?.cacheSpace ?: directorySize(audioCacheDir) }.getOrDefault(0L)
        val imageBytes = directorySize(imageCacheDir)
        val httpBytes = runCatching { httpDiskCache?.size() ?: 0L }.getOrDefault(0L)
        audioBytes + imageBytes + httpBytes
    }

    @kotlin.OptIn(coil.annotation.ExperimentalCoilApi::class)
    suspend fun clearAllCaches(imageLoader: ImageLoader): Unit = withContext(Dispatchers.IO) {
        // Clear audio stream LRU entries safely without instantiating SimpleCache if not yet opened
        runCatching {
            var activeCache: SimpleCache? = null
            synchronized(cacheLock) {
                activeCache = simpleCache
                if (activeCache == null && audioCacheDir.exists()) {
                    audioCacheDir.listFiles()?.forEach { child ->
                        runCatching { child.deleteRecursively() }
                    }
                }
            }
            activeCache?.let { cache ->
                val keys = cache.keys.toList()
                keys.forEach { key ->
                    runCatching { cache.removeResource(key) }
                }
            }
        }
        // Clear Coil memory + disk cache
        runCatching { imageLoader.memoryCache?.clear() }
        runCatching { imageLoader.diskCache?.clear() }
        // Clear OkHttp HTTP cache
        runCatching { httpDiskCache?.evictAll() }
    }

    private fun directorySize(dir: File): Long {
        if (!dir.exists()) return 0L
        var total = 0L
        dir.walkTopDown().forEach { f ->
            if (f.isFile) total += f.length()
        }
        return total
    }
}
