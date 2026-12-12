package com.example

import android.app.Activity
import android.os.Bundle
import android.os.Debug
import android.util.Log
import com.example.service.MdmNativeEngine
import com.example.service.YtDlpExtractorService
import com.example.service.YtDlpRuntime
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File

/**
 * Benchmark harness (not part of the product UI): runs the real app code
 * paths — yt-dlp extraction, yt-dlp native download, mdm-engine download —
 * and logs `BENCH ...` lines to logcat + writes cacheDir/bench_result.json.
 * Launched via adb am start with extras; finishes itself when done.
 */
class BenchmarkActivity : Activity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Keep the process alive for the whole run even if this activity is
        // dismissed/backgrounded (foreground service holds importance).
        runCatching {
            androidx.core.content.ContextCompat.startForegroundService(
                applicationContext,
                android.content.Intent(applicationContext, BenchKeepAliveService::class.java),
            )
        }
        val mode = intent.getStringExtra("mode") ?: "extract"
        val url = intent.getStringExtra("url") ?: ""
        val formatId = intent.getStringExtra("formatId") ?: "137"
        val trials = intent.getIntExtra("trials", 3)
        scope.launch {
            try {
                when (mode) {
                    "bench" -> runBench(url, formatId, trials)
                    "diag" -> runDiagnostics()
                    else -> runExtract(url, intent.getBooleanExtra("download", true))
                }
            } catch (t: Throwable) {
                Log.e(TAG, "BENCH-FAIL mode=$mode ${t.javaClass.simpleName}: ${t.message}", t)
                writeResult(JSONObject().put("error", t.message ?: t.javaClass.simpleName))
            } finally {
                runCatching {
                    applicationContext.stopService(
                        android.content.Intent(applicationContext, BenchKeepAliveService::class.java),
                    )
                }
                finish()
            }
        }
    }

    /**
     * Sanitized diagnostics export (no signed URLs, headers or cookies):
     * runtime/engine readiness, versions, ABI, last bench outcome.
     */
    private fun runDiagnostics() {
        val mdm = MdmNativeEngine(applicationContext)
        mdm.ensureInit()
        val abi = runCatching { android.os.Build.SUPPORTED_ABIS.firstOrNull().orEmpty() }.getOrDefault("")
        val out = JSONObject()
            .put("appVersion", runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull())
            .put("package", packageName)
            .put("abi", abi)
            .put("ytDlpReady", YtDlpRuntime.isReady)
            .put("mdmAvailable", mdm.available)
            .put("mdmVersion", runCatching { com.example.service.MdmNative.nativeEngineVersion() }.getOrNull())
            .put("device", "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}")
            .put("androidSdk", android.os.Build.VERSION.SDK_INT)
        File(cacheDir, "diag_export.json").writeText(out.toString(2))
        Log.i(TAG, "BENCH diag ytDlpReady=${YtDlpRuntime.isReady} mdm=${mdm.available} abi=$abi")
        writeResult(out)
    }

    private fun writeResult(json: JSONObject) {
        runCatching {
            File(cacheDir, "bench_result.json").writeText(json.toString(2))
        }
    }

    private fun cpuMs(): Long {
        return runCatching {
            val parts = File("/proc/self/stat").readText().split(" ")
            // fields 14/15 (utime/stime), 100 jiffies = 1s typical
            (parts[13].toLong() + parts[14].toLong()) * 10L
        }.getOrDefault(0L)
    }

    private fun heapMb(): Long = Debug.getNativeHeapAllocatedSize() / (1024L * 1024L)

    private suspend fun runExtract(url: String, download: Boolean) {
        YtDlpRuntime.awaitReady(60_000L)
        val extractor = YtDlpExtractorService(applicationContext)
        val t0 = System.nanoTime()
        val result = extractor.extractBlocking(url, null)
        val extractMs = (System.nanoTime() - t0) / 1_000_000
        Log.i(TAG, "BENCH extract ms=$extractMs formats=${result.formats.size} title=${result.title.take(60)}")
        val best = result.formats.firstOrNull { it.isCombined && it.ext == "mp4" }
            ?: result.formats.firstOrNull { it.ext == "mp4" }
            ?: result.formats.firstOrNull()
        val out = JSONObject()
            .put("extractMs", extractMs)
            .put("title", result.title)
            .put("formatCount", result.formats.size)
            .put("formats", result.formats.map { "${it.formatId}:${it.ext}:${it.height}p:${it.protocol}" })
        if (best != null && download) {
            val dest = File(cacheDir, "bench_extract_out.${best.ext.ifBlank { "mp4" }}")
            dest.delete()
            File(dest.absolutePath + ".mdm.part").delete()
            File(dest.absolutePath + ".mdm.json").delete()
            val engine = MdmNativeEngine(applicationContext)
            val d0 = System.nanoTime()
            engine.downloadFile(
                downloadId = "bench_extract",
                url = best.url,
                destTempFile = dest,
                connections = 8,
                knownTotalBytes = best.effectiveSizeBytes ?: -1L,
                headers = best.httpHeaders,
                cookieHeader = null,
                speedLimitKbpsProvider = { 0 },
                autoRetry = true,
                onProgress = {},
            )
            val ms = (System.nanoTime() - d0) / 1_000_000
            Log.i(TAG, "BENCH mdm-download ms=$ms bytes=${dest.length()} fmt=${best.formatId}")
            out.put("downloadMs", ms).put("downloadBytes", dest.length()).put("formatId", best.formatId)
        }
        writeResult(out)
    }

    private data class TrialResult(
        val engine: String,
        val trial: Int,
        val ok: Boolean,
        val bytes: Long,
        val totalMs: Long,
        val ttfbMs: Long,
        val cpuMsDelta: Long,
        val heapMbEnd: Long,
        val error: String = "",
    )

    private suspend fun runBench(url: String, formatId: String, trials: Int) {
        YtDlpRuntime.awaitReady(60_000L)
        val extractor = YtDlpExtractorService(applicationContext)
        val mdm = MdmNativeEngine(applicationContext)
        mdm.ensureInit()
        val results = mutableListOf<TrialResult>()

        suspend fun freshFormat(): Pair<String, Map<String, String>> {
            val r = extractor.extractBlocking(url, null)
            val f = r.formats.firstOrNull { it.formatId == formatId }
                ?: r.formats.firstOrNull { it.isCombined }
                ?: r.formats.first()
            val headers = LinkedHashMap(f.httpHeaders)
            headers["X-Format-Id"] = f.formatId
            return f.url to headers.filterKeys { it != "X-Format-Id" }
        }

        fun benchYtDlp(pageUrl: String, fmt: String, dest: File, trial: Int): TrialResult {
            dest.parentFile?.mkdirs()
            dest.delete()
            val cpu0 = cpuMs()
            val t0 = System.nanoTime()
            var firstAt = 0L
            val req = YoutubeDLRequest(pageUrl).apply {
                addOption("-f", fmt)
                addOption("-o", dest.absolutePath)
                addOption("--no-playlist")
                addOption("-R", "2")
                addOption("--socket-timeout", "20")
            }
            return try {
                YoutubeDL.getInstance().execute(req, null) { _, _, _ ->
                    if (firstAt == 0L) firstAt = System.nanoTime()
                }
                val ms = (System.nanoTime() - t0) / 1_000_000
                val ttfb = if (firstAt > 0) (firstAt - t0) / 1_000_000 else -1
                TrialResult("ytdlp-native", trial, dest.exists() && dest.length() > 0, dest.length(), ms, ttfb, cpuMs() - cpu0, heapMb())
            } catch (t: Throwable) {
                val ms = (System.nanoTime() - t0) / 1_000_000
                TrialResult("ytdlp-native", trial, false, dest.length(), ms, -1, cpuMs() - cpu0, heapMb(), t.message?.take(160).orEmpty())
            }
        }

        suspend fun benchMdm(pageUrl: String, dest: File, trial: Int): TrialResult {
            val (mediaUrl, headers) = freshFormat()
            dest.parentFile?.mkdirs()
            dest.delete()
            listOf(".mdm.part", ".mdm.json").forEach { File(dest.absolutePath + it).delete() }
            // Resume states live in filesDir/mdm-states (hashed names): a
            // stale state from a prior trial would resume the wrong URL.
            mdm.discardState(dest)
            val cpu0 = cpuMs()
            val t0 = System.nanoTime()
            var firstAt = 0L
            var peakBps = 0L
            return try {
                mdm.downloadFile(
                    downloadId = "bench_$trial",
                    url = mediaUrl,
                    destTempFile = dest,
                    connections = 8,
                    knownTotalBytes = -1L,
                    headers = headers,
                    cookieHeader = null,
                    speedLimitKbpsProvider = { 0 },
                    autoRetry = true,
                    onProgress = { p ->
                        if (firstAt == 0L && p.bytesDone > 0) firstAt = System.nanoTime()
                        if (p.speedBps > peakBps) peakBps = p.speedBps
                    },
                )
                val ms = (System.nanoTime() - t0) / 1_000_000
                val ttfb = if (firstAt > 0) (firstAt - t0) / 1_000_000 else -1
                TrialResult("mdm-rust", trial, dest.exists() && dest.length() > 0, dest.length(), ms, ttfb, cpuMs() - cpu0, heapMb())
            } catch (t: Throwable) {
                val ms = (System.nanoTime() - t0) / 1_000_000
                TrialResult("mdm-rust", trial, false, dest.length(), ms, -1, cpuMs() - cpu0, heapMb(), t.message?.take(160).orEmpty())
            }
        }

        for (trial in 1..trials) {
            val dir = File(cacheDir, "bench").apply { mkdirs() }
            // Alternate order per trial to balance network drift.
            val mdmFirst = trial % 2 == 1
            val runners: List<suspend () -> TrialResult> = if (mdmFirst) {
                listOf(
                    { benchMdm(url, File(dir, "mdm_${trial}.out"), trial) },
                    { benchYtDlp(url, formatId, File(dir, "ytdlp_${trial}.out"), trial) },
                )
            } else {
                listOf(
                    { benchYtDlp(url, formatId, File(dir, "ytdlp_${trial}.out"), trial) },
                    { benchMdm(url, File(dir, "mdm_${trial}.out"), trial) },
                )
            }
            for (run in runners) {
                val r = run()
                results += r
                val mibPerSec = if (r.totalMs > 0) r.bytes * 1000L / r.totalMs / (1024L * 1024L / 1000L) else 0
                Log.i(
                    TAG,
                    "BENCH engine=${r.engine} trial=${r.trial} ok=${r.ok} bytes=${r.bytes} ms=${r.totalMs} " +
                        "ttfbMs=${r.ttfbMs} mibPerSecApprox=$mibPerSec cpuMs=${r.cpuMsDelta} heapMb=${r.heapMbEnd} err=${r.error}",
                )
            }
        }
        val arr = org.json.JSONArray()
        results.forEach { r ->
            arr.put(
                JSONObject()
                    .put("engine", r.engine).put("trial", r.trial).put("ok", r.ok)
                    .put("bytes", r.bytes).put("totalMs", r.totalMs).put("ttfbMs", r.ttfbMs)
                    .put("cpuMs", r.cpuMsDelta).put("heapMb", r.heapMbEnd).put("error", r.error),
            )
        }
        writeResult(JSONObject().put("url", url).put("formatId", formatId).put("results", arr))
    }

    companion object {
        private const val TAG = "BenchMark"
    }
}

/** Foreground keep-alive so benchmark coroutines survive activity dismissal. */
class BenchKeepAliveService : android.app.Service() {
    override fun onBind(intent: android.content.Intent?) = null

    override fun onStartCommand(intent: android.content.Intent?, flags: Int, startId: Int): Int {
        val channelId = "bench_keepalive"
        val nm = getSystemService(NOTIFICATION_SERVICE) as android.app.NotificationManager
        nm.createNotificationChannel(
            android.app.NotificationChannel(channelId, "Benchmark", android.app.NotificationManager.IMPORTANCE_LOW),
        )
        val notification = androidx.core.app.NotificationCompat.Builder(this, channelId)
            .setContentTitle("Benchmark running")
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setOngoing(true)
            .build()
        startForeground(7911, notification)
        return START_STICKY
    }
}
