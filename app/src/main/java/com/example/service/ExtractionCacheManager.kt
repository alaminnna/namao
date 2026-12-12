package com.example.service

import android.content.Context
import android.util.LruCache
import coil.imageLoader
import coil.request.ImageRequest
import com.example.data.db.ExtractionCacheDao
import com.example.data.db.ExtractionCacheEntity
import com.example.domain.logic.UrlExtractor
import com.example.domain.model.MediaInfoResult
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

data class CachedExtraction(
    val canonicalUrl: String,
    val resolvedUrl: String,
    val result: MediaInfoResult,
    val cachedAtMs: Long,
    val expiresAtMs: Long,
) {
    fun isExpired(nowMs: Long = System.currentTimeMillis()): Boolean = nowMs >= expiresAtMs

    /**
     * Returns true if the cached signed CDN URLs have < 5 minutes remaining,
     * so UI can open immediately from cache while silently refreshing in background.
     */
    fun isExpiringSoon(nowMs: Long = System.currentTimeMillis()): Boolean {
        val remainingMs = expiresAtMs - nowMs
        return remainingMs in 1L until (5L * 60L * 1000L)
    }
}

data class ExtractionCacheStats(
    val entryCount: Int,
    val approxBytes: Long,
)

class ExtractionCacheManager(
    private val context: Context,
    private val cacheDao: ExtractionCacheDao,
) {
    companion object {
        private const val L1_MAX_ENTRIES = 50
        private const val DEFAULT_TTL_MS = 20L * 60L * 1000L // 20 minutes
        private const val MAX_TTL_MS = 30L * 60L * 1000L
    }

    private val moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()
    private val adapter = moshi.adapter(MediaInfoResult::class.java)

    private val l1Cache = LruCache<String, CachedExtraction>(L1_MAX_ENTRIES)
    private val aliasMap = ConcurrentHashMap<String, String>()

    suspend fun get(rawUrl: String): CachedExtraction? {
        val inputCanonical = UrlExtractor.canonicalizeUrl(rawUrl)
        val key = aliasMap[inputCanonical] ?: inputCanonical
        val now = System.currentTimeMillis()

        // L1 In-Memory lookup (< 1ms)
        l1Cache.get(key)?.let { cached ->
            if (!cached.isExpired(now)) {
                return cached
            } else {
                l1Cache.remove(key)
            }
        }

        // L2 Room SQLite lookup (< 15ms)
        return withContext(Dispatchers.IO) {
            val entity = cacheDao.getByCanonicalUrl(key)
                ?: cacheDao.getByCanonicalUrl(inputCanonical)
                ?: return@withContext null

            if (now >= entity.expiresAtMs) {
                cacheDao.deleteByCanonicalUrl(entity.canonicalUrl)
                return@withContext null
            }

            val parsed = runCatching { adapter.fromJson(entity.payloadJson) }.getOrNull()
                ?: return@withContext null

            val cached = CachedExtraction(
                canonicalUrl = entity.canonicalUrl,
                resolvedUrl = entity.resolvedUrl,
                result = parsed,
                cachedAtMs = entity.cachedAtMs,
                expiresAtMs = entity.expiresAtMs,
            )
            l1Cache.put(entity.canonicalUrl, cached)
            if (inputCanonical != entity.canonicalUrl) {
                aliasMap[inputCanonical] = entity.canonicalUrl
            }
            prewarmThumbnail(parsed.thumbnailUrl)
            cached
        }
    }

    suspend fun put(rawUrl: String, result: MediaInfoResult) {
        val now = System.currentTimeMillis()
        val inputCanonical = UrlExtractor.canonicalizeUrl(rawUrl)
        val resolvedCanonical = UrlExtractor.canonicalizeUrl(result.url)
        val expiresAt = computeExpiresAtMs(result, now)

        val cached = CachedExtraction(
            canonicalUrl = resolvedCanonical,
            resolvedUrl = result.url,
            result = result,
            cachedAtMs = now,
            expiresAtMs = expiresAt,
        )

        l1Cache.put(resolvedCanonical, cached)
        if (inputCanonical != resolvedCanonical) {
            aliasMap[inputCanonical] = resolvedCanonical
            l1Cache.put(inputCanonical, cached)
        }

        prewarmThumbnail(result.thumbnailUrl)

        withContext(Dispatchers.IO) {
            val json = runCatching { adapter.toJson(result) }.getOrNull() ?: return@withContext
            cacheDao.upsert(
                ExtractionCacheEntity(
                    canonicalUrl = resolvedCanonical,
                    resolvedUrl = result.url,
                    payloadJson = json,
                    cachedAtMs = now,
                    expiresAtMs = expiresAt,
                ),
            )
            if (inputCanonical != resolvedCanonical) {
                cacheDao.upsert(
                    ExtractionCacheEntity(
                        canonicalUrl = inputCanonical,
                        resolvedUrl = result.url,
                        payloadJson = json,
                        cachedAtMs = now,
                        expiresAtMs = expiresAt,
                    ),
                )
            }
            cacheDao.pruneExpired(now)
        }
    }

    suspend fun stats(): ExtractionCacheStats = withContext(Dispatchers.IO) {
        cacheDao.pruneExpired(System.currentTimeMillis())
        ExtractionCacheStats(
            entryCount = cacheDao.count(),
            approxBytes = cacheDao.totalPayloadBytes(),
        )
    }

    suspend fun clearAll() {
        l1Cache.evictAll()
        aliasMap.clear()
        withContext(Dispatchers.IO) {
            cacheDao.clearAll()
        }
    }

    fun prewarmThumbnail(thumbnailUrl: String?) {
        if (thumbnailUrl.isNullOrBlank()) return
        runCatching {
            val request = ImageRequest.Builder(context)
                .data(thumbnailUrl)
                .build()
            context.imageLoader.enqueue(request)
        }
    }

    private fun computeExpiresAtMs(result: MediaInfoResult, nowMs: Long): Long {
        val defaultExpiry = nowMs + DEFAULT_TTL_MS
        val minUrlExpiry = result.formats
            .asSequence()
            .mapNotNull { extractUrlExpiryMs(it.url) }
            .minOrNull()

        return if (minUrlExpiry != null && minUrlExpiry > nowMs) {
            minOf(minUrlExpiry, nowMs + MAX_TTL_MS)
        } else {
            defaultExpiry
        }
    }

    private fun extractUrlExpiryMs(url: String): Long? {
        val match = Regex("[?&]expire=(\\d{10,13})").find(url) ?: return null
        val raw = match.groupValues[1].toLongOrNull() ?: return null
        return if (raw < 10_000_000_000L) raw * 1000L else raw
    }
}
