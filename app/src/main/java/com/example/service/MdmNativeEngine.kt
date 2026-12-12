package com.example.service

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

/**
 * JNI bridge to the vendored mdm-engine (Mister Download Manager's Rust
 * download engine, `native/mdm-engine`, built as `libnamao_mdm.so` — see
 * `native/NOTICE.md` and `docs/MDM-INTEGRATION.md`).
 *
 * This is the primary file-download engine: probe, dynamic segmentation,
 * connection workers, resume state, speed limiting and per-host connection
 * learning all run in the upstream Rust code. The Kotlin
 * [SegmentedDownloadEngine] remains only as (a) the HLS playlist segment
 * fetcher and (b) a fallback on devices/ABIs where `libnamao_mdm.so` is
 * absent, so NAMAO never regresses to "cannot download".
 *
 * Pause semantics come from the engine itself: cancelling the download
 * closes its connections after persisting resume state; starting the same
 * id+file again resumes via `Download::resume_or_start`, including after
 * process death.
 */
class MdmNativeEngine(private val appContext: Context) {

    /** Structured native-engine failure (kind mirrors the Rust mapping). */
    class MdmException(val kind: String, message: String) : IOException(message)

    @Volatile
    var available: Boolean = false
        private set

    private val initLock = Any()

    fun ensureInit() {
        if (available) return
        synchronized(initLock) {
            if (available) return
            available = runCatching {
                MdmNative.nativeInit(
                    appContext,
                    statesDir().absolutePath,
                )
            }.onFailure { Log.w(TAG, "nativeInit failed", it) }.getOrDefault(false)
            Log.i(TAG, "mdm-engine available=$available (${runCatching { MdmNative.nativeEngineVersion() }.getOrNull().orEmpty()})")
        }
    }

    private fun statesDir(): File = File(appContext.filesDir, "mdm-states").apply { mkdirs() }

    /**
     * Downloads [url] to [destTempFile] through mdm-engine. Mirrors
     * [SegmentedDownloadEngine.downloadFile]'s signature so the coordinator
     * swaps engines without touching its pipeline.
     *
     * Throws [HttpStatusException] with the server's status (so the
     * coordinator's fresh-URL 403 recovery keeps working), [MdmException]
     * for other structured failures, and [CancellationException] on cancel.
     */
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
        ensureInit()
        check(available) { "libnamao_mdm.so not available; caller must fall back" }

        val mergedHeaders = LinkedHashMap(headers)
        if (!cookieHeader.isNullOrBlank() && mergedHeaders.keys.none { it.equals("Cookie", true) }) {
            mergedHeaders["Cookie"] = cookieHeader
        }
        val headersJson = JSONObject(mergedHeaders as Map<String, String>).toString()
        // YouTube's media servers throttle whole-file requests but serve
        // ~10 MB ranges at full speed (upstream Options::request_cap).
        val requestCap = if (url.contains("googlevideo.com", ignoreCase = true)) {
            10L * 1024L * 1024L
        } else {
            0L
        }
        // googlevideo rate-limits concurrent range bursts on some client
        // classes (12 parallel ranges: first few 206, rest 403 — verified
        // live). Cap concurrency there; the 10 MiB request cap already
        // sequences each connection yt-dlp-style.
        val effectiveConnections = when {
            url.contains("googlevideo.com", ignoreCase = true) -> connections.coerceIn(1, 4)
            // FB CDN throttled parallel ranges hard on device (217 s for
            // 1.1 MB at 8 conns, completed fine at host): stay gentle.
            url.contains("fbcdn.net", ignoreCase = true) -> connections.coerceIn(1, 2)
            else -> connections.coerceIn(1, 32)
        }
        val started = MdmNative.nativeStart(
            downloadId,
            url,
            destTempFile.absolutePath,
            headersJson,
            effectiveConnections,
            speedLimitKbpsProvider().coerceAtLeast(0) * 1024L,
            requestCap,
            if (autoRetry) 5 else 2,
        )
        if (started.startsWith("bad_url") || started.startsWith("engine_not_initialized")) {
            throw MdmException("bad_request", started)
        }

        var lastBytes = 0L
        var lastSampleMs = System.currentTimeMillis()
        var smoothedBps = 0L
        var lastSpeedLimitBps = speedLimitKbpsProvider().coerceAtLeast(0) * 1024L
        var lastEmitMs = 0L
        val startMs = System.currentTimeMillis()

        try {
            while (coroutineContext.isActive) {
                val snap = parseSnapshot(downloadId)
                if (snap.downloaded == 0L && snap.state != "done" && snap.state != "failed" &&
                    snap.state != "cancelled" && System.currentTimeMillis() - startMs > CONNECT_STALL_MS
                ) {
                    MdmNative.nativeCancel(downloadId)
                    MdmNative.nativeForget(downloadId)
                    throw MdmException("stall", "Connection stalled at 0 bytes")
                }
                when (snap.state) {
                    "done" -> {
                        val total = snap.size ?: knownTotalBytes.takeIf { it > 0L } ?: snap.downloaded
                        onProgress(EngineProgress(snap.downloaded, total, 0L, 0L, snap.connections.coerceAtLeast(1)))
                        MdmNative.nativeForget(downloadId)
                        return
                    }
                    "failed" -> {
                        MdmNative.nativeForget(downloadId)
                        val code = snap.httpStatus
                        if (code != null) throw HttpStatusException(code, "HTTP $code")
                        throw MdmException(snap.errorKind.ifBlank { "engine" }, snap.error.ifBlank { "mdm-engine download failed" })
                    }
                    "cancelled", "missing" -> {
                        MdmNative.nativeForget(downloadId)
                        throw CancellationException("mdm-engine download cancelled")
                    }
                }

                val now = System.currentTimeMillis()
                val limitBps = speedLimitKbpsProvider().coerceAtLeast(0) * 1024L
                if (limitBps != lastSpeedLimitBps) {
                    lastSpeedLimitBps = limitBps
                    MdmNative.nativeSetSpeedLimit(downloadId, limitBps)
                }
                if (now - lastEmitMs >= PROGRESS_EMIT_MS) {
                    lastEmitMs = now
                    val dt = (now - lastSampleMs).coerceAtLeast(1L)
                    val instant = ((snap.downloaded - lastBytes).coerceAtLeast(0L) * 1000L) / dt
                    smoothedBps = if (smoothedBps == 0L) instant else (smoothedBps * 3L + instant) / 4L
                    lastBytes = snap.downloaded
                    lastSampleMs = now
                    val total = snap.size ?: knownTotalBytes.takeIf { it > 0L } ?: -1L
                    val eta = if (total > 0L && smoothedBps > 0L) {
                        (total - snap.downloaded).coerceAtLeast(0L) / smoothedBps
                    } else null
                    onProgress(
                        EngineProgress(
                            bytesDone = snap.downloaded,
                            bytesTotal = total,
                            speedBps = smoothedBps,
                            etaSec = eta,
                            activeConnections = snap.receiving.coerceAtLeast(1),
                        ),
                    )
                }
                delay(POLL_MS)
            }
            coroutineContext.ensureActive()
        } catch (ce: CancellationException) {
            // Pause/cancel: let the engine close connections and persist
            // resume state before propagating (bounded wait).
            MdmNative.nativeCancel(downloadId)
            val deadline = System.currentTimeMillis() + CANCEL_WAIT_MS
            while (System.currentTimeMillis() < deadline) {
                val state = runCatching { parseSnapshot(downloadId).state }.getOrNull()
                if (state == "cancelled" || state == "missing" || state == "done" || state == "failed") break
                delay(100L)
            }
            MdmNative.nativeForget(downloadId)
            throw ce
        }
    }

    /**
     * Drops the engine's resume state + part file for [destTempFile] so the
     * next start is fresh against a new URL. Required before re-downloading
     * a re-resolved (fresh signed) URL: `resume_or_start` otherwise resumes
     * the address stored in the state file.
     */
    fun discardState(destTempFile: File) {
        runCatching { File(destTempFile.absolutePath + ".mdm.part").delete() }
        val hash = statePathHash(destTempFile.absolutePath)
        statesDir().listFiles()?.forEach { candidate ->
            if (candidate.name.contains(".$hash.mdm.json")) {
                runCatching { candidate.delete() }
            }
        }
    }

    private fun statePathHash(destPath: String): String {
        // Mirrors upstream state::path_key: first 8 bytes of SHA-256 of the
        // destination path, hex. Best-effort cleanup only.
        val digest = MessageDigest.getInstance("SHA-256").digest(destPath.toByteArray(Charsets.UTF_8))
        return digest.take(8).joinToString("") { "%02x".format(it) }
    }

    private data class Snapshot(
        val state: String,
        val downloaded: Long,
        val size: Long?,
        val connections: Int,
        val receiving: Int,
        val error: String,
        val errorKind: String,
        val httpStatus: Int?,
    )

    private fun parseSnapshot(downloadId: String): Snapshot {
        val json = JSONObject(MdmNative.nativeSnapshot(downloadId))
        return Snapshot(
            state = json.optString("state", "missing"),
            downloaded = json.optLong("downloaded", 0L),
            size = if (json.isNull("size")) null else json.optLong("size").takeIf { it > 0L },
            connections = json.optInt("connections", 1),
            receiving = json.optInt("receiving", 1),
            error = json.optString("error", ""),
            errorKind = json.optString("error_kind", ""),
            httpStatus = if (json.isNull("http_status")) null else json.optInt("http_status"),
        )
    }

    private companion object {
        const val TAG = "MdmNativeEngine"
        const val POLL_MS = 100L
        const val PROGRESS_EMIT_MS = 100L
        const val CANCEL_WAIT_MS = 5_000L
        const val CONNECT_STALL_MS = 12_000L
    }
}

/** JNI entry points implemented in `native/namao-mdm/src/lib.rs`. */
object MdmNative {
    init {
        runCatching { System.loadLibrary("namao_mdm") }
            .onFailure { android.util.Log.w("MdmNative", "libnamao_mdm.so not loaded (native build missing?)", it) }
    }

    external fun nativeInit(context: Context, statesDir: String): Boolean
    external fun nativeStart(
        id: String,
        url: String,
        destPath: String,
        headersJson: String,
        connections: Int,
        speedLimitBps: Long,
        requestCapBytes: Long,
        maxRetries: Int,
    ): String
    external fun nativeSnapshot(id: String): String
    external fun nativeCancel(id: String)
    external fun nativeSetSpeedLimit(id: String, bps: Long)
    external fun nativeForget(id: String)
    external fun nativeEngineVersion(): String
}
