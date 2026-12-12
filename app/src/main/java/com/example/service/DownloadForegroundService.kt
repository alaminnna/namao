package com.example.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.NamaoApp
import com.example.R
import com.example.domain.logic.UrlExtractor
import com.example.domain.model.DownloadState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class DownloadForegroundService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var observerJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannels(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val initial = buildProgressNotification(
            activeCount = 1,
            title = "Preparing downloads...",
            progressPercent = 0,
            indeterminate = true,
            speedText = "",
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID_PROGRESS,
                initial,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            startForeground(NOTIFICATION_ID_PROGRESS, initial)
        }

        if (observerJob == null) {
            val coordinator = (application as NamaoApp).container.downloadCoordinator
            var lastNotifyMs = 0L
            var lastTitle = ""
            var lastCount = -1
            observerJob = scope.launch {
                coordinator.downloadsFlow.collect { list ->
                    val running = list.filter { DownloadState.fromKey(it.state).isRunning }
                    if (running.isEmpty()) {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    } else {
                        val lead = running.first()
                        val title = if (running.size == 1) {
                            lead.title
                        } else {
                            "${running.size} active downloads"
                        }
                        val now = System.currentTimeMillis()
                        if (now - lastNotifyMs < 800L && running.size == lastCount && title == lastTitle) {
                            return@collect
                        }
                        lastNotifyMs = now
                        lastCount = running.size
                        lastTitle = title

                        val avgPct = (running.map { it.progress }.average() * 100).toInt().coerceIn(0, 100)
                        val totalSpeed = running.sumOf { it.speedBps }
                        val indeterminate = running.all { it.bytesTotal <= 0L }
                        val notif = buildProgressNotification(
                            activeCount = running.size,
                            title = title,
                            progressPercent = avgPct,
                            indeterminate = indeterminate,
                            speedText = UrlExtractor.formatSpeed(totalSpeed),
                        )
                        val nm = getSystemService(NotificationManager::class.java)
                        nm.notify(NOTIFICATION_ID_PROGRESS, notif)
                    }
                }
            }
        }
        return START_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        val coordinator = (application as? NamaoApp)?.container?.downloadCoordinator
        coordinator?.pauseAll()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        observerJob?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    private fun buildProgressNotification(
        activeCount: Int,
        title: String,
        progressPercent: Int,
        indeterminate: Boolean,
        speedText: String,
    ): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val pauseIntent = PendingIntent.getBroadcast(
            this,
            1,
            Intent(this, DownloadActionReceiver::class.java).setAction(DownloadActionReceiver.ACTION_PAUSE_ALL),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val subtitle = buildString {
            append("$activeCount running")
            if (!indeterminate) append(" • $progressPercent%")
            if (speedText.isNotBlank() && speedText != "0 KB/s") append(" • $speedText")
        }

        return NotificationCompat.Builder(this, CHANNEL_DOWNLOADS)
            .setSmallIcon(R.drawable.ic_stat_namao)
            .setContentTitle(title)
            .setContentText(subtitle)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, progressPercent, indeterminate)
            .setContentIntent(openIntent)
            .addAction(android.R.drawable.ic_media_pause, "Pause all", pauseIntent)
            .build()
    }

    companion object {
        const val CHANNEL_DOWNLOADS = "namao_active_downloads"
        const val CHANNEL_COMPLETED = "namao_completed_downloads"
        const val NOTIFICATION_ID_PROGRESS = 4001

        fun ensureChannels(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            val activeChannel = NotificationChannel(
                CHANNEL_DOWNLOADS,
                context.getString(R.string.notification_channel_downloads),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = context.getString(R.string.notification_channel_downloads_desc)
            }
            val doneChannel = NotificationChannel(
                CHANNEL_COMPLETED,
                context.getString(R.string.notification_channel_completed),
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = context.getString(R.string.notification_channel_completed_desc)
            }
            nm.createNotificationChannel(activeChannel)
            nm.createNotificationChannel(doneChannel)
        }

        fun notifyCompleted(context: Context, title: String, uriString: String, mimeType: String) {
            ensureChannels(context)
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(Uri.parse(uriString), mimeType.ifBlank { "*/*" })
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val pending = PendingIntent.getActivity(
                context,
                uriString.hashCode(),
                Intent.createChooser(viewIntent, "Open file"),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )

            val notification = NotificationCompat.Builder(context, CHANNEL_COMPLETED)
                .setSmallIcon(R.drawable.ic_stat_namao)
                .setContentTitle("Saved to Downloads/Namao")
                .setContentText(title)
                .setAutoCancel(true)
                .setContentIntent(pending)
                .build()

            nm.notify((System.currentTimeMillis() % 100_000).toInt() + 5000, notification)
        }
    }
}
