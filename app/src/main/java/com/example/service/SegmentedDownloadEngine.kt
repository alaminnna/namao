package com.example.service

import com.example.data.db.SegmentDao
import com.example.data.db.SegmentEntity
import com.example.domain.logic.CookieFormatter
import com.example.domain.logic.DownloadRouter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.net.URI
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.min

data class EngineProgress(
    val bytesDone: Long,
    val bytesTotal: Long,
    val speedBps: Long,
    val etaSec: Long?,
    val activeConnections: Int = 1,
)

/**
 * High-throughput segmented download engine implementing the full MDM Engine architecture:
 * 1. Fast Range-probe (`probeRemoteFile`) with ETag/Accept-Ranges/Content-Length inspection.
 * 2. Dynamic `SegmentPlanner` with work-stealing (idle workers split the largest active lagging segment in half).
 * 3. Smart dynamic connection scaling (<2MB: 1-2, 2-15MB: up to 4, >15MB: up to configured 16).
 * 4. 256 KB buffered I/O, token-bucket throttling, 10 Hz progress reporting, and 1.5s Room checkpoints.
 * 5. Automatic recovery on HTTP 403/416/405 (falls back to 1-connection stream + header-clean retry).
 */
class SegmentedDownloadEngine(
    private val okHttpClient: OkHttpClient,
    private val segmentDao: SegmentDao,
) {

    companion object {
        private const val IO_BUFFER_BYTES = 512 * 1024 // 512 KB buffered writes (avoids flash/syscall stalls)
        private const val READ_CHUNK_BYTES = 64 * 1024 // 64 KB network read buffer
        private const val PROGRESS_EMIT_MS = 100L      // ~10 Hz progress updates
        private const val DB_CHECKPOINT_MS = 1500L     // Avoid SQLite WAL lock inside hot loop
        private const val MIN_STEAL_REMAINING_BYTES = 512L * 1024L
    }

    suspend fun downloadFile(
        downloadId: String,
        url: String,
        destTempFile: File,
        connections: Int,
        knownTotalBytes: Long = -1L,
        headers: Map<String, String>,
        cookieHeader: String?,
        speedLimitKbpsProvider: () -> Int,
        autoRetry: Boolean,
        onProgress: suspend (EngineProgress) -> Unit,
    ) {
        val probe = probeRemoteFile(url, headers, cookieHeader)
        val totalBytes = when {
            probe.contentLength > 0L -> probe.contentLength
            knownTotalBytes > 0L -> knownTotalBytes
            else -> -1L
        }
        val effectiveConnections = DownloadRouter.scaleConnectionsForSize(
            preferredConnections = connections,
            knownSizeBytes = totalBytes.takeIf { it > 0L },
        )
        val supportsRange = probe.acceptsRanges && totalBytes > 512_000L && effectiveConnections > 1

        if (supportsRange) {
            try {
                downloadSegmentedWithPlanner(
                    downloadId = downloadId,
                    url = url,
                    destTempFile = destTempFile,
                    totalBytes = totalBytes,
                    connections = effectiveConnections,
                    headers = headers,
                    cookieHeader = cookieHeader,
                    speedLimitKbpsProvider = speedLimitKbpsProvider,
                    autoRetry = autoRetry,
                    onProgress = onProgress,
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                val code = (t as? HttpStatusException)?.code
                if (code == 416 || code == 403 || code == 405 || t is RangeUnsupportedException) {
                    segmentDao.deleteForDownload(downloadId)
                    runCatching { destTempFile.delete() }
                    val cleanHeaders = if (code == 403) stripSpoofedRefererHeaders(headers) else headers
                    downloadSingleStream(
                        url = url,
                        destTempFile = destTempFile,
                        knownTotal = totalBytes,
                        headers = cleanHeaders,
                        cookieHeader = cookieHeader,
                        speedLimitKbpsProvider = speedLimitKbpsProvider,
                        autoRetry = autoRetry,
                        onProgress = onProgress,
                    )
                } else {
                    throw t
                }
            }
        } else {
            try {
                downloadSingleStream(
                    url = url,
                    destTempFile = destTempFile,
                    knownTotal = totalBytes,
                    headers = headers,
                    cookieHeader = cookieHeader,
                    speedLimitKbpsProvider = speedLimitKbpsProvider,
                    autoRetry = autoRetry,
                    onProgress = onProgress,
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (httpErr: HttpStatusException) {
                if (httpErr.code == 403 && headers.any { it.key.equals("Referer", true) || it.key.equals("Origin", true) }) {
                    // Retry cleanly without spoofed Referer/Origin (fixes YouTube/CDN mobile client 403s)
                    runCatching { destTempFile.delete() }
                    downloadSingleStream(
                        url = url,
                        destTempFile = destTempFile,
                        knownTotal = totalBytes,
                        headers = stripSpoofedRefererHeaders(headers),
                        cookieHeader = cookieHeader,
                        speedLimitKbpsProvider = speedLimitKbpsProvider,
                        autoRetry = autoRetry,
                        onProgress = onProgress,
                    )
                } else {
                    throw httpErr
                }
            }
        }
    }

    suspend fun downloadHlsPlaylist(
        downloadId: String,
        playlistUrl: String,
        destTempFile: File,
        headers: Map<String, String>,
        cookieHeader: String?,
        speedLimitKbpsProvider: () -> Int,
        onProgress: suspend (EngineProgress) -> Unit,
    ) = coroutineScope {
        val playlistBody = fetchText(playlistUrl, headers, cookieHeader)
        val segmentUrls = parseHlsSegmentUrls(playlistUrl, playlistBody, headers, cookieHeader)
        if (segmentUrls.isEmpty()) {
            throw IOException("HLS playlist contained no playable media segments")
        }

        val totalSegments = segmentUrls.size
        val tempDir = File(destTempFile.parentFile, "hls_$downloadId").apply { mkdirs() }
        val bytesDone = AtomicLong(0L)
        val speedSampler = SpeedTracker(bytesDone)
        val limiter = TokenBucketLimiter(speedLimitKbpsProvider)

        val reporterJob = launch(Dispatchers.Default) {
            while (isActive) {
                delay(PROGRESS_EMIT_MS)
                val done = bytesDone.get()
                val speed = speedSampler.sample()
                onProgress(
                    EngineProgress(
                        bytesDone = done,
                        bytesTotal = -1L,
                        speedBps = speed,
                        etaSec = null,
                        activeConnections = 4,
                    ),
                )
            }
        }

        try {
            val semaphore = kotlinx.coroutines.sync.Semaphore(4)
            segmentUrls.mapIndexed { index, segUrl ->
                async(Dispatchers.IO) {
                    semaphore.acquire()
                    try {
                        val segFile = File(tempDir, "seg_%05d.ts".format(index))
                        if (!segFile.exists() || segFile.length() == 0L) {
                            downloadToExactFile(
                                url = segUrl,
                                target = segFile,
                                headers = headers,
                                cookieHeader = cookieHeader,
                                limiter = limiter,
                                bytesCounter = bytesDone,
                            )
                        } else {
                            bytesDone.addAndGet(segFile.length())
                        }
                    } finally {
                        semaphore.release()
                    }
                }
            }.awaitAll()

            BufferedOutputStream(FileOutputStream(destTempFile), IO_BUFFER_BYTES).use { output ->
                val buf = ByteArray(IO_BUFFER_BYTES)
                for (index in 0 until totalSegments) {
                    val segFile = File(tempDir, "seg_%05d.ts".format(index))
                    if (segFile.exists()) {
                        segFile.inputStream().use { input ->
                            while (true) {
                                val r = input.read(buf)
                                if (r <= 0) break
                                output.write(buf, 0, r)
                            }
                        }
                    }
                }
                output.flush()
            }
            onProgress(EngineProgress(bytesDone.get(), destTempFile.length(), 0L, 0L, 4))
        } finally {
            reporterJob.cancel()
            tempDir.deleteRecursively()
        }
    }

    private suspend fun downloadSegmentedWithPlanner(
        downloadId: String,
        url: String,
        destTempFile: File,
        totalBytes: Long,
        connections: Int,
        headers: Map<String, String>,
        cookieHeader: String?,
        speedLimitKbpsProvider: () -> Int,
        autoRetry: Boolean,
        onProgress: suspend (EngineProgress) -> Unit,
    ) = coroutineScope {
        destTempFile.parentFile?.mkdirs()
        if (!destTempFile.exists() || destTempFile.length() != totalBytes) {
            RandomAccessFile(destTempFile, "rw").use { it.setLength(totalBytes) }
        }

        val existing = segmentDao.getSegments(downloadId)
        val initialSegments = if (existing.isNotEmpty() && existing.last().endByte == totalBytes - 1L) {
            existing
        } else {
            val chunkSize = totalBytes / connections
            val generated = (0 until connections).map { idx ->
                val start = idx * chunkSize
                val end = if (idx == connections - 1) totalBytes - 1L else (start + chunkSize - 1L)
                SegmentEntity(
                    downloadId = downloadId,
                    segmentIndex = idx,
                    startByte = start,
                    endByte = end,
                    bytesDone = 0L,
                    completed = false,
                )
            }
            segmentDao.deleteForDownload(downloadId)
            segmentDao.upsertAll(generated)
            generated
        }

        val planner = DynamicSegmentPlanner(downloadId, initialSegments, segmentDao)
        val totalDone = AtomicLong(initialSegments.sumOf { it.bytesDone })
        val tracker = SpeedTracker(totalDone)
        val limiter = TokenBucketLimiter(speedLimitKbpsProvider)

        val reporter = launch(Dispatchers.Default) {
            while (isActive) {
                delay(PROGRESS_EMIT_MS)
                val done = totalDone.get()
                val speed = tracker.sample()
                val remaining = (totalBytes - done).coerceAtLeast(0L)
                val eta = if (speed > 0L) remaining / speed else null
                onProgress(EngineProgress(done, totalBytes, speed, eta, connections))
            }
        }

        try {
            (0 until connections).map { workerId ->
                async(Dispatchers.IO) {
                    while (isActive) {
                        val task = planner.acquireNextTask(workerId) ?: break
                        executePlannedSegment(
                            planner = planner,
                            task = task,
                            url = url,
                            destTempFile = destTempFile,
                            headers = headers,
                            cookieHeader = cookieHeader,
                            limiter = limiter,
                            autoRetry = autoRetry,
                            totalDone = totalDone,
                        )
                    }
                }
            }.awaitAll()

            planner.flushAllCheckpoints()
            onProgress(EngineProgress(totalBytes, totalBytes, 0L, 0L, connections))
        } finally {
            reporter.cancel()
        }
    }

    private suspend fun CoroutineScope.executePlannedSegment(
        planner: DynamicSegmentPlanner,
        task: PlannedSegmentState,
        url: String,
        destTempFile: File,
        headers: Map<String, String>,
        cookieHeader: String?,
        limiter: TokenBucketLimiter,
        autoRetry: Boolean,
        totalDone: AtomicLong,
    ) {
        var attempt = 0
        val maxAttempts = if (autoRetry) 4 else 1

        while (isActive) {
            val startPos = task.startByte + task.bytesDone.get()
            val targetEnd = task.endByte.get()
            if (startPos > targetEnd) {
                planner.markCompleted(task)
                return
            }

            try {
                val req = buildRequest(url, headers, cookieHeader)
                    .header("Range", "bytes=$startPos-$targetEnd")
                    .build()

                okHttpClient.newCall(req).execute().use { response ->
                    if (response.code == 416) {
                        throw RangeUnsupportedException("Server returned HTTP 416 for Range")
                    }
                    if (!response.isSuccessful && response.code != 206) {
                        throw HttpStatusException(response.code, "HTTP ${response.code}")
                    }
                    if (response.code != 206 && startPos > 0L) {
                        throw RangeUnsupportedException("Server ignored Range header (HTTP ${response.code})")
                    }

                    val body = response.body ?: throw IOException("Empty response body")
                    RandomAccessFile(destTempFile, "rw").use { raf ->
                        raf.seek(startPos)
                        val readBuf = ByteArray(READ_CHUNK_BYTES)
                        val writeAcc = ByteArray(IO_BUFFER_BYTES)
                        var accLen = 0
                        val stream = body.byteStream()
                        var lastCheckpoint = System.currentTimeMillis()
                        try {
                            while (isActive) {
                                val currentTargetEnd = task.endByte.get()
                                val currentOffset = task.startByte + task.bytesDone.get()
                                val remainingAllowed = (currentTargetEnd - currentOffset) + 1L
                                if (remainingAllowed <= 0L) break

                                val maxRead = min(readBuf.size.toLong(), remainingAllowed).toInt()
                                val read = stream.read(readBuf, 0, maxRead)
                                if (read == -1) break

                                if (accLen + read > writeAcc.size) {
                                    if (accLen > 0) {
                                        raf.write(writeAcc, 0, accLen)
                                        accLen = 0
                                    }
                                    if (read >= writeAcc.size) {
                                        raf.write(readBuf, 0, read)
                                    } else {
                                        System.arraycopy(readBuf, 0, writeAcc, 0, read)
                                        accLen = read
                                    }
                                } else {
                                    System.arraycopy(readBuf, 0, writeAcc, accLen, read)
                                    accLen += read
                                }

                                task.bytesDone.addAndGet(read.toLong())
                                totalDone.addAndGet(read.toLong())
                                limiter.consume(read)

                                val now = System.currentTimeMillis()
                                if (now - lastCheckpoint >= DB_CHECKPOINT_MS) {
                                    lastCheckpoint = now
                                    planner.persistCheckpoint(task)
                                }
                            }
                        } finally {
                            if (accLen > 0) {
                                raf.write(writeAcc, 0, accLen)
                            }
                        }
                    }
                }

                val finalTarget = task.endByte.get()
                val expectedLen = (finalTarget - task.startByte) + 1L
                if (task.bytesDone.get() >= expectedLen) {
                    planner.markCompleted(task)
                    return
                }
            } catch (ce: CancellationException) {
                planner.persistCheckpoint(task)
                throw ce
            } catch (t: Throwable) {
                attempt++
                planner.persistCheckpoint(task)
                if (attempt >= maxAttempts || (t is HttpStatusException && t.code in listOf(401, 403, 404, 410))) {
                    throw t
                }
                delay(750L * attempt)
            }
        }
    }

    private suspend fun downloadSingleStream(
        url: String,
        destTempFile: File,
        knownTotal: Long,
        headers: Map<String, String>,
        cookieHeader: String?,
        speedLimitKbpsProvider: () -> Int,
        autoRetry: Boolean,
        onProgress: suspend (EngineProgress) -> Unit,
    ) = coroutineScope {
        destTempFile.parentFile?.mkdirs()
        var attempt = 0
        val maxAttempts = if (autoRetry) 3 else 1
        val limiter = TokenBucketLimiter(speedLimitKbpsProvider)

        while (true) {
            try {
                val existingBytes = if (destTempFile.exists()) destTempFile.length() else 0L
                val reqBuilder = buildRequest(url, headers, cookieHeader)
                if (existingBytes > 0L && knownTotal > 0L && existingBytes < knownTotal) {
                    reqBuilder.header("Range", "bytes=$existingBytes-")
                }

                okHttpClient.newCall(reqBuilder.build()).execute().use { response ->
                    if (!response.isSuccessful && response.code != 206) {
                        throw HttpStatusException(response.code, "HTTP ${response.code}")
                    }
                    val append = response.code == 206
                    val body = response.body ?: throw IOException("Empty response body")
                    val contentLen = body.contentLength()
                    val totalBytes = when {
                        knownTotal > 0L -> knownTotal
                        contentLen > 0L -> if (append) existingBytes + contentLen else contentLen
                        else -> -1L
                    }

                    var done = if (append) existingBytes else 0L
                    val doneAtomic = AtomicLong(done)
                    val tracker = SpeedTracker(doneAtomic)
                    var lastEmit = 0L

                    BufferedOutputStream(FileOutputStream(destTempFile, append), IO_BUFFER_BYTES).use { output ->
                        val buffer = ByteArray(IO_BUFFER_BYTES)
                        val stream = body.byteStream()
                        while (isActive) {
                            val read = stream.read(buffer)
                            if (read == -1) break
                            output.write(buffer, 0, read)
                            done += read
                            doneAtomic.set(done)
                            limiter.consume(read)

                            val now = System.currentTimeMillis()
                            if (now - lastEmit >= PROGRESS_EMIT_MS) {
                                lastEmit = now
                                val speed = tracker.sample()
                                val eta = if (totalBytes > 0L && speed > 0L) (totalBytes - done) / speed else null
                                onProgress(EngineProgress(done, totalBytes, speed, eta, 1))
                            }
                        }
                        output.flush()
                    }
                    val finalTotal = if (totalBytes > 0L) totalBytes else done
                    onProgress(EngineProgress(done, finalTotal, 0L, 0L, 1))
                }
                return@coroutineScope
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                attempt++
                if (attempt >= maxAttempts || (t is HttpStatusException && t.code in listOf(401, 403, 404, 410))) {
                    throw t
                }
                delay(750L * attempt)
            }
        }
    }

    private suspend fun downloadToExactFile(
        url: String,
        target: File,
        headers: Map<String, String>,
        cookieHeader: String?,
        limiter: TokenBucketLimiter,
        bytesCounter: AtomicLong,
    ) {
        val req = buildRequest(url, headers, cookieHeader).build()
        okHttpClient.newCall(req).execute().use { response ->
            if (!response.isSuccessful) throw HttpStatusException(response.code, "HTTP ${response.code}")
            val body = response.body ?: throw IOException("Empty segment body")
            BufferedOutputStream(FileOutputStream(target), IO_BUFFER_BYTES).use { out ->
                val buf = ByteArray(64 * 1024)
                val stream = body.byteStream()
                while (true) {
                    val read = stream.read(buf)
                    if (read == -1) break
                    out.write(buf, 0, read)
                    bytesCounter.addAndGet(read.toLong())
                    limiter.consume(read)
                }
                out.flush()
            }
        }
    }

    private fun stripSpoofedRefererHeaders(headers: Map<String, String>): Map<String, String> {
        return headers.filterKeys {
            !it.equals("Referer", ignoreCase = true) && !it.equals("Origin", ignoreCase = true)
        }
    }

    private fun buildRequest(
        url: String,
        headers: Map<String, String>,
        cookieHeader: String?,
    ): Request.Builder {
        val builder = Request.Builder().url(url)
        var hasUa = false
        headers.forEach { (k, v) ->
            if (k.equals("User-Agent", ignoreCase = true)) hasUa = true
            builder.header(k, v)
        }
        if (!hasUa) {
            builder.header("User-Agent", CookieFormatter.CHROME_MOBILE_USER_AGENT)
        }
        if (!cookieHeader.isNullOrBlank()) {
            builder.header("Cookie", cookieHeader)
        }
        return builder
    }

    private data class ProbeResult(val contentLength: Long, val acceptsRanges: Boolean)

    private fun probeRemoteFile(
        url: String,
        headers: Map<String, String>,
        cookieHeader: String?,
    ): ProbeResult {
        // 1-RTT fast Range probe first (avoids wasted HEAD timeouts on TikTok/social CDNs)
        runCatching {
            val rangeReq = buildRequest(url, headers, cookieHeader)
                .header("Range", "bytes=0-0")
                .build()
            okHttpClient.newCall(rangeReq).execute().use { resp ->
                if (resp.code == 206 || resp.isSuccessful) {
                    val rangeHeader = resp.header("Content-Range")
                    val totalFromRange = rangeHeader?.substringAfterLast('/')?.toLongOrNull() ?: -1L
                    val len = if (totalFromRange > 0L) totalFromRange else resp.header("Content-Length")?.toLongOrNull() ?: -1L
                    val acceptsRanges = resp.code == 206 || resp.header("Accept-Ranges")?.contains("bytes", ignoreCase = true) == true
                    return ProbeResult(len, acceptsRanges)
                }
            }
        }
        return runCatching {
            val headReq = buildRequest(url, headers, cookieHeader).head().build()
            okHttpClient.newCall(headReq).execute().use { resp ->
                if (resp.isSuccessful) {
                    val len = resp.header("Content-Length")?.toLongOrNull() ?: -1L
                    val ranges = resp.header("Accept-Ranges")?.contains("bytes", ignoreCase = true) == true
                    ProbeResult(len, ranges)
                } else {
                    ProbeResult(-1L, false)
                }
            }
        }.getOrElse { ProbeResult(-1L, false) }
    }

    private fun fetchText(url: String, headers: Map<String, String>, cookieHeader: String?): String {
        val req = buildRequest(url, headers, cookieHeader).build()
        okHttpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw HttpStatusException(resp.code, "HTTP ${resp.code}")
            return resp.body?.string().orEmpty()
        }
    }

    private fun parseHlsSegmentUrls(
        baseUrl: String,
        playlist: String,
        headers: Map<String, String>,
        cookieHeader: String?,
    ): List<String> {
        val baseUri = URI(baseUrl)
        val lines = playlist.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        if (lines.any { it.startsWith("#EXT-X-STREAM-INF") }) {
            val firstVariant = lines.firstOrNull { !it.startsWith("#") } ?: return emptyList()
            val variantUrl = baseUri.resolve(firstVariant).toString()
            val subPlaylist = fetchText(variantUrl, headers, cookieHeader)
            return parseHlsSegmentUrls(variantUrl, subPlaylist, headers, cookieHeader)
        }
        return lines.filter { !it.startsWith("#") }
            .map { baseUri.resolve(it).toString() }
    }

    private class PlannedSegmentState(
        val segmentIndex: Int,
        val startByte: Long,
        initialEndByte: Long,
        initialBytesDone: Long,
        @Volatile var completed: Boolean,
        @Volatile var assignedWorkerId: Int = -1,
    ) {
        val endByte = AtomicLong(initialEndByte)
        val bytesDone = AtomicLong(initialBytesDone)

        fun remainingBytes(): Long {
            if (completed) return 0L
            return (endByte.get() - (startByte + bytesDone.get()) + 1L).coerceAtLeast(0L)
        }
    }

    /**
     * Port of MDM Engine's dynamic work-stealing Planner:
     * Assigns unfinished segments first, and once any worker finishes early, dynamically splits
     * the largest lagging active segment in half so all TCP connections stay saturated.
     */
    private class DynamicSegmentPlanner(
        private val downloadId: String,
        initialEntities: List<SegmentEntity>,
        private val segmentDao: SegmentDao,
    ) {
        private val mutex = Mutex()
        private val states = initialEntities.map {
            PlannedSegmentState(
                segmentIndex = it.segmentIndex,
                startByte = it.startByte,
                initialEndByte = it.endByte,
                initialBytesDone = it.bytesDone,
                completed = it.completed,
            )
        }.toMutableList()
        private var nextIndex = (initialEntities.maxOfOrNull { it.segmentIndex } ?: -1) + 1

        suspend fun acquireNextTask(workerId: Int): PlannedSegmentState? = mutex.withLock {
            val unassigned = states.firstOrNull { !it.completed && it.assignedWorkerId == -1 }
            if (unassigned != null) {
                unassigned.assignedWorkerId = workerId
                return@withLock unassigned
            }

            // Work-stealing: find the lagging active segment with the largest remaining bytes
            val donor = states
                .filter { !it.completed && it.assignedWorkerId != workerId }
                .maxByOrNull { it.remainingBytes() }

            if (donor != null && donor.remainingBytes() >= MIN_STEAL_REMAINING_BYTES) {
                val donorCurrentPos = donor.startByte + donor.bytesDone.get()
                val donorEnd = donor.endByte.get()
                val remaining = (donorEnd - donorCurrentPos) + 1L
                if (remaining >= MIN_STEAL_REMAINING_BYTES) {
                    val splitStart = donorCurrentPos + (remaining / 2L)
                    donor.endByte.set(splitStart - 1L)
                    val stolen = PlannedSegmentState(
                        segmentIndex = nextIndex++,
                        startByte = splitStart,
                        initialEndByte = donorEnd,
                        initialBytesDone = 0L,
                        completed = false,
                        assignedWorkerId = workerId,
                    )
                    states += stolen
                    segmentDao.upsertAll(
                        listOf(
                            SegmentEntity(
                                downloadId = downloadId,
                                segmentIndex = stolen.segmentIndex,
                                startByte = stolen.startByte,
                                endByte = stolen.endByte.get(),
                                bytesDone = 0L,
                                completed = false,
                            ),
                        ),
                    )
                    return@withLock stolen
                }
            }
            null
        }

        suspend fun markCompleted(task: PlannedSegmentState) {
            task.completed = true
            task.assignedWorkerId = -1
            persistCheckpoint(task)
        }

        suspend fun persistCheckpoint(task: PlannedSegmentState) {
            segmentDao.upsertAll(
                listOf(
                    SegmentEntity(
                        downloadId = downloadId,
                        segmentIndex = task.segmentIndex,
                        startByte = task.startByte,
                        endByte = task.endByte.get(),
                        bytesDone = task.bytesDone.get(),
                        completed = task.completed,
                    ),
                ),
            )
        }

        suspend fun flushAllCheckpoints() = mutex.withLock {
            segmentDao.upsertAll(
                states.map {
                    SegmentEntity(
                        downloadId = downloadId,
                        segmentIndex = it.segmentIndex,
                        startByte = it.startByte,
                        endByte = it.endByte.get(),
                        bytesDone = it.bytesDone.get(),
                        completed = it.completed,
                    )
                },
            )
        }
    }

    /**
     * Smooth shared token-bucket bandwidth limiter modeled after MDM Engine's Limiter.
     */
    private class TokenBucketLimiter(
        private val speedLimitKbpsProvider: () -> Int,
    ) {
        private val mutex = Mutex()
        private var availableTokens = 0.0
        private var lastRefillMs = System.currentTimeMillis()

        suspend fun consume(bytes: Int) {
            val limitKbps = speedLimitKbpsProvider()
            if (limitKbps <= 0 || bytes <= 0) return

            val bytesPerSec = limitKbps * 1024.0
            val maxBurst = bytesPerSec * 0.5
            var waitMs = 0L

            mutex.withLock {
                val now = System.currentTimeMillis()
                val elapsedSec = ((now - lastRefillMs).coerceAtLeast(0L)) / 1000.0
                lastRefillMs = now
                availableTokens = (availableTokens + elapsedSec * bytesPerSec).coerceAtMost(maxBurst)
                availableTokens -= bytes.toDouble()
                if (availableTokens < 0.0) {
                    waitMs = ((-availableTokens / bytesPerSec) * 1000.0).toLong().coerceIn(1L, 1000L)
                }
            }

            if (waitMs > 0L) {
                delay(waitMs)
            }
        }
    }

    private class SpeedTracker(private val counter: AtomicLong) {
        private var lastBytes = counter.get()
        private var lastTime = System.currentTimeMillis()
        private var smoothedBps = 0L

        fun sample(): Long {
            val now = System.currentTimeMillis()
            val currentBytes = counter.get()
            val dt = (now - lastTime).coerceAtLeast(1L)
            val diff = (currentBytes - lastBytes).coerceAtLeast(0L)
            lastBytes = currentBytes
            lastTime = now
            val instant = (diff * 1000L) / dt
            smoothedBps = if (smoothedBps == 0L) instant else ((smoothedBps * 3L) + instant) / 4L
            return smoothedBps
        }
    }
}

class HttpStatusException(val code: Int, message: String) : IOException(message)

class RangeUnsupportedException(message: String) : IOException(message)
