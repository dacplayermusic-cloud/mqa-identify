package com.mqaidentify.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.mqaidentify.app.R
import java.text.NumberFormat
import java.util.Locale

/**
 * Hält den Prozess während eines Scans im Vordergrund (Benachrichtigung mit Fortschritt)
 * und die CPU bei ausgeschaltetem Display wach. Der Scan selbst läuft im MainViewModel.
 */
class ScanService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        instance = this
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else {
            0
        }
        val started = runCatching {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(this, 0, 0), type)
        }.isSuccess
        // Scan kann schon fertig sein, bevor der Service gestartet wurde
        if (!started || !active) {
            finish()
            return START_NOT_STICKY
        }
        if (wakeLock == null) {
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MqaIdentify:scan")
                .apply { acquire(MAX_WAKE_MILLIS) }
        }
        return START_NOT_STICKY
    }

    // Android 15 begrenzt dataSync-Services zeitlich und verlangt dann ein Stoppen
    override fun onTimeout(startId: Int, fgsType: Int) {
        finish()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        finish()
    }

    override fun onDestroy() {
        releaseWakeLock()
        if (instance === this) instance = null
        super.onDestroy()
    }

    private fun finish() {
        releaseWakeLock()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    companion object {
        private const val CHANNEL_ID = "scan_progress"
        private const val NOTIFICATION_ID = 1
        private const val MAX_WAKE_MILLIS = 6 * 60 * 60 * 1000L

        private val lock = Any()
        private var instance: ScanService? = null
        @Volatile
        private var active = false
        private var lastUpdate = 0L

        fun start(context: Context) {
            synchronized(lock) {
                active = true
                lastUpdate = 0L
            }
            context.getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL_ID, context.getString(R.string.channel_name), NotificationManager.IMPORTANCE_LOW)
            )
            runCatching {
                ContextCompat.startForegroundService(context, Intent(context, ScanService::class.java))
            }
        }

        /** Aktualisiert die Benachrichtigung höchstens zweimal pro Sekunde. */
        fun update(context: Context, scanned: Int, total: Int) {
            synchronized(lock) {
                if (!active) return
                val now = SystemClock.elapsedRealtime()
                if (scanned < total && now - lastUpdate < 500L) return
                lastUpdate = now
                context.getSystemService(NotificationManager::class.java)
                    .notify(NOTIFICATION_ID, buildNotification(context, scanned, total))
            }
        }

        fun stop() {
            synchronized(lock) { active = false }
            instance?.finish()
        }

        private fun buildNotification(context: Context, scanned: Int, total: Int): Notification {
            val numbers = NumberFormat.getIntegerInstance(Locale.getDefault())
            val title = if (total > 0) {
                context.getString(R.string.notif_scanning, numbers.format(scanned), numbers.format(total))
            } else {
                context.getString(R.string.searching_files)
            }
            val openApp = context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
                PendingIntent.getActivity(context, 0, it, PendingIntent.FLAG_IMMUTABLE)
            }
            return NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_scan)
                .setContentTitle(title)
                .setProgress(total, scanned, total == 0)
                .setContentIntent(openApp)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
                .build()
        }
    }
}
