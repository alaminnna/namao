package com.example.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "downloads")
data class DownloadEntity(
    @PrimaryKey val id: String,
    val url: String,
    val resolvedUrl: String,
    val pairedAudioUrl: String? = null,
    val title: String,
    val uploader: String = "",
    val thumbnailUrl: String? = null,
    val durationSec: Int? = null,
    val formatId: String = "direct",
    val formatLabel: String = "",
    val ext: String = "bin",
    val engine: String = "multi_segment",
    val state: String = "queued",
    val progress: Float = 0f,
    val bytesDone: Long = 0L,
    val bytesTotal: Long = -1L,
    val speedBps: Long = 0L,
    val etaSec: Long? = null,
    val tempPath: String? = null,
    val finalUri: String? = null,
    val fileName: String = "",
    val mimeType: String = "application/octet-stream",
    val errorCode: String? = null,
    val errorMessage: String? = null,
    val connections: Int = 8,
    val sendToTelegram: Boolean = false,
    val telegramState: String = "none",
    val telegramMessageId: String? = null,
    val httpHeadersJson: String? = null,
    val cookieHeader: String? = null,
    val sortOrder: Long = 0L,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val completedAt: Long? = null,
)

@Entity(
    tableName = "segments",
    primaryKeys = ["downloadId", "segmentIndex"],
    foreignKeys = [
        ForeignKey(
            entity = DownloadEntity::class,
            parentColumns = ["id"],
            childColumns = ["downloadId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("downloadId")],
)
data class SegmentEntity(
    val downloadId: String,
    val segmentIndex: Int,
    val startByte: Long,
    val endByte: Long,
    val bytesDone: Long,
    val completed: Boolean,
)

@Entity(tableName = "accounts")
data class AccountCookieEntity(
    @PrimaryKey val siteKey: String,
    val displayName: String,
    val loginUrl: String,
    val domainPatterns: String,
    val status: String,
    val cookieCount: Int = 0,
    val alwaysUseCookies: Boolean = false,
    val updatedAt: Long = System.currentTimeMillis(),
)

@Entity(tableName = "recent_links")
data class RecentLinkEntity(
    @PrimaryKey val url: String,
    val domain: String,
    val title: String,
    val thumbnailUrl: String? = null,
    val detectedAt: Long = System.currentTimeMillis(),
)

@Entity(tableName = "extraction_cache")
data class ExtractionCacheEntity(
    @PrimaryKey val canonicalUrl: String,
    val resolvedUrl: String,
    val payloadJson: String,
    val cachedAtMs: Long,
    val expiresAtMs: Long,
)
