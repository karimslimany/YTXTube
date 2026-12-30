package com.tensei.ytxtube

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.ForegroundServiceStartNotAllowedException
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

/**
 * Keeps downloads alive when the user leaves the app. Without a foreground
 * service Android freezes/kills the process in the background and the
 * download "stops" the moment the user presses Back or Home; with it, the
 * transfer keeps running behind a small ongoing notification.
 */
class DownloadService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager?.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Downloads", NotificationManager.IMPORTANCE_LOW),
            )
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val active = Downloads.tasks.filter {
            it.status == DownloadStatus.Downloading || it.status == DownloadStatus.Processing
        }
        val first = active.firstOrNull()
        val text = when {
            first == null -> "Preparing download…"
            active.size > 1 -> "${first.title} + ${active.size - 1} more"
            else -> first.title
        }
        val percent = (Downloads.progress * 100).toInt().coerceIn(0, 100)
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Downloading…")
            .setContentText(text)
            .setContentIntent(openApp)
            .setOngoing(true)
            .setProgress(100, percent, Downloads.progress <= 0f)
            .build()
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (e: Exception) {
            // API 31+ throws ForegroundServiceStartNotAllowedException when the
            // app is in the background; the class does not exist below API 31,
            // so match by name there instead of referencing it directly.
            val notAllowed = if (Build.VERSION.SDK_INT >= 31) {
                e is ForegroundServiceStartNotAllowedException
            } else {
                e.javaClass.name == "android.app.ForegroundServiceStartNotAllowedException"
            }
            if (!notAllowed) throw e
            stopSelf()
            return START_NOT_STICKY
        }
        if (!Downloads.busy) stopSelf()
        return START_NOT_STICKY
    }

    // Android 15+ (API 35) caps dataSync foreground services; the system
    // calls this when the budget runs out and expects a prompt stopSelf(),
    // otherwise it crashes the app with ForegroundServiceDidNotStopInTime.
    @androidx.annotation.RequiresApi(35)
    override fun onTimeout(startId: Int, fgsType: Int) {
        Downloads.pauseForTimeout()
        stopSelf()
    }

    companion object {
        private const val CHANNEL_ID = "downloads"
        private const val NOTIFICATION_ID = 4201

        /** Start the service while downloads are active; stop it when idle. */
        fun sync(context: Context?) {
            val ctx = context ?: return
            runCatching {
                if (Downloads.serviceActive && !Downloads.timedOut) {
                    ContextCompat.startForegroundService(ctx, Intent(ctx, DownloadService::class.java))
                } else {
                    ctx.stopService(Intent(ctx, DownloadService::class.java))
                }
            }.onFailure { android.util.Log.w("DownloadService", "sync failed", it) }
        }
    }
}
