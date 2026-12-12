package com.example.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface DownloadDao {
    @Query("SELECT * FROM downloads ORDER BY sortOrder ASC, createdAt DESC")
    fun observeAll(): Flow<List<DownloadEntity>>

    @Query("SELECT * FROM downloads WHERE id = :id")
    suspend fun getById(id: String): DownloadEntity?

    @Query("SELECT * FROM downloads WHERE state IN ('queued', 'fetching', 'downloading', 'merging', 'uploading') ORDER BY sortOrder ASC, createdAt ASC")
    suspend fun getRunnable(): List<DownloadEntity>

    @Query("SELECT * FROM downloads WHERE state IN ('queued', 'fetching', 'downloading', 'paused', 'merging', 'uploading')")
    suspend fun getUnfinished(): List<DownloadEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(item: DownloadEntity)

    @Query(
        """
        UPDATE downloads
        SET state = :state,
            progress = :progress,
            bytesDone = :bytesDone,
            bytesTotal = :bytesTotal,
            speedBps = :speedBps,
            etaSec = :etaSec,
            updatedAt = :updatedAt
        WHERE id = :id
        """,
    )
    suspend fun updateProgress(
        id: String,
        state: String,
        progress: Float,
        bytesDone: Long,
        bytesTotal: Long,
        speedBps: Long,
        etaSec: Long?,
        updatedAt: Long = System.currentTimeMillis(),
    )

    @Query("UPDATE downloads SET state = :state, errorCode = :errorCode, errorMessage = :errorMessage, speedBps = 0, updatedAt = :updatedAt WHERE id = :id")
    suspend fun updateStateAndError(
        id: String,
        state: String,
        errorCode: String?,
        errorMessage: String?,
        updatedAt: Long = System.currentTimeMillis(),
    )

    @Query("UPDATE downloads SET finalUri = :finalUri, fileName = :fileName, state = 'completed', progress = 1.0, speedBps = 0, etaSec = 0, completedAt = :completedAt, updatedAt = :completedAt WHERE id = :id")
    suspend fun markCompleted(
        id: String,
        finalUri: String,
        fileName: String,
        completedAt: Long = System.currentTimeMillis(),
    )

    @Query("UPDATE downloads SET telegramState = :telegramState, telegramMessageId = :messageId, updatedAt = :updatedAt WHERE id = :id")
    suspend fun updateTelegramState(
        id: String,
        telegramState: String,
        messageId: String? = null,
        updatedAt: Long = System.currentTimeMillis(),
    )

    @Query("UPDATE downloads SET sortOrder = :sortOrder WHERE id = :id")
    suspend fun updateSortOrder(id: String, sortOrder: Long)

    @Query("DELETE FROM downloads WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM downloads WHERE state IN ('completed', 'failed', 'cancelled')")
    suspend fun clearFinished()
}

@Dao
interface SegmentDao {
    @Query("SELECT * FROM segments WHERE downloadId = :downloadId ORDER BY segmentIndex ASC")
    suspend fun getSegments(downloadId: String): List<SegmentEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(segments: List<SegmentEntity>)

    @Query("UPDATE segments SET bytesDone = :bytesDone, completed = :completed WHERE downloadId = :downloadId AND segmentIndex = :index")
    suspend fun updateSegment(downloadId: String, index: Int, bytesDone: Long, completed: Boolean)

    @Query("DELETE FROM segments WHERE downloadId = :downloadId")
    suspend fun deleteForDownload(downloadId: String)
}

@Dao
interface AccountCookieDao {
    @Query("SELECT * FROM accounts ORDER BY displayName ASC")
    fun observeAll(): Flow<List<AccountCookieEntity>>

    @Query("SELECT * FROM accounts")
    suspend fun getAll(): List<AccountCookieEntity>

    @Query("SELECT * FROM accounts WHERE siteKey = :siteKey")
    suspend fun getByKey(siteKey: String): AccountCookieEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(account: AccountCookieEntity)

    @Query("DELETE FROM accounts WHERE siteKey = :siteKey")
    suspend fun deleteByKey(siteKey: String)
}

@Dao
interface RecentLinkDao {
    @Query("SELECT * FROM recent_links ORDER BY detectedAt DESC LIMIT 12")
    fun observeRecent(): Flow<List<RecentLinkEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(link: RecentLinkEntity)

    @Query("DELETE FROM recent_links")
    suspend fun clearAll()
}

@Dao
interface ExtractionCacheDao {
    @Query("SELECT * FROM extraction_cache WHERE canonicalUrl = :canonicalUrl LIMIT 1")
    suspend fun getByCanonicalUrl(canonicalUrl: String): ExtractionCacheEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entry: ExtractionCacheEntity)

    @Query("DELETE FROM extraction_cache WHERE canonicalUrl = :canonicalUrl")
    suspend fun deleteByCanonicalUrl(canonicalUrl: String)

    @Query("DELETE FROM extraction_cache WHERE expiresAtMs < :nowMs")
    suspend fun pruneExpired(nowMs: Long = System.currentTimeMillis())

    @Query("SELECT COUNT(*) FROM extraction_cache")
    suspend fun count(): Int

    @Query("SELECT COALESCE(SUM(LENGTH(payloadJson)), 0) FROM extraction_cache")
    suspend fun totalPayloadBytes(): Long

    @Query("DELETE FROM extraction_cache")
    suspend fun clearAll()
}
