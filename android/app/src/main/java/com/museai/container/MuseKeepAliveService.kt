package com.museai.container

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Foreground service penjaga proses: membuat aplikasi tetap hidup saat di-background / layar mati,
 * sehingga ticker Auto Approve, proxy, dan WebView grup tidak berhenti.
 *
 * Service ini TIDAK menjalankan ticker sendiri — satu-satunya sumber tetap WebView Auto Approve.
 * Service hanya menahan proses + menampilkan status (idempoten lewat [isRunning]).
 */
class MuseKeepAliveService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var repository: AccountRepository
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        repository = AccountRepository(this)
        isRunning = true
        acquireWakeLock()
        ensureChannel()
        startForegroundCompat(buildNotification())
        // Segarkan teks status tiap 20 dtk; tidak menyentuh ticker auto-approve.
        scope.launch {
            while (true) {
                delay(STATUS_REFRESH_MS)
                runCatching { notifyStatus() }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        runCatching { notifyStatus() }
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Task di-swipe: jadwalkan hidup lagi bila toggle masih ON. Force-stop tetap tidak bisa dilawan.
        if (repository.loadKeepAliveEnabled()) scheduleRestart()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        isRunning = false
        releaseWakeLock()
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun buildNotification(): Notification {
        val active = runCatching { repository.countActiveAccounts() }.getOrDefault(0)
        val autoApproveOn = runCatching { repository.loadAutoApproveEnabled() }.getOrDefault(false)
        val actionsToday = runCatching { repository.countAutoApproveActionsToday() }.getOrDefault(0)
        val status = "$active akun siap • Auto Approve ${if (autoApproveOn) "ON" else "OFF"} • " +
            "$actionsToday aksi hari ini"

        val pendingIntent = PendingIntent.getActivity(
            this,
            REQUEST_OPEN,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Muse Multi berjalan di latar belakang")
            .setContentText(status)
            .setStyle(NotificationCompat.BigTextStyle().bigText(status))
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setContentIntent(pendingIntent)
            .build()
    }

    private fun notifyStatus() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        manager.notify(NOTIFICATION_ID, buildNotification())
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Muse Multi Latar Belakang",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Status aplikasi yang berjalan terus untuk memantau akun dan auto-approve"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun acquireWakeLock() {
        val power = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MuseMulti::keepAlive").apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    private fun releaseWakeLock() {
        runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
        wakeLock = null
    }

    private fun scheduleRestart() {
        val pending = PendingIntent.getBroadcast(
            this,
            REQUEST_RESTART,
            Intent(this, MuseKeepAliveReceiver::class.java).setAction(ACTION_RESTART),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val alarm = getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        runCatching {
            alarm.setAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP,
                System.currentTimeMillis() + RESTART_DELAY_MS,
                pending
            )
        }
    }

    companion object {
        @Volatile
        var isRunning: Boolean = false
            private set

        const val ACTION_RESTART = "com.museai.container.action.KEEP_ALIVE_RESTART"
        private const val CHANNEL_ID = "muse_keep_alive"
        private const val NOTIFICATION_ID = 7001
        private const val REQUEST_OPEN = 7101
        private const val REQUEST_RESTART = 7102
        private const val STATUS_REFRESH_MS = 20_000L
        private const val RESTART_DELAY_MS = 2_000L

        /** Mulai hanya bila toggle ON dan belum berjalan — mencegah instance ganda. */
        fun startIfEnabled(context: Context) {
            val repo = AccountRepository(context)
            if (!repo.loadKeepAliveEnabled()) return
            if (isRunning) return
            runCatching {
                ContextCompat.startForegroundService(
                    context,
                    Intent(context, MuseKeepAliveService::class.java)
                )
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, MuseKeepAliveService::class.java))
        }
    }
}

/** Boot & restart: hidupkan kembali service hanya bila user pernah menyalakan toggle. */
class MuseKeepAliveReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != Intent.ACTION_LOCKED_BOOT_COMPLETED &&
            action != "android.intent.action.QUICKBOOT_POWERON" &&
            action != MuseKeepAliveService.ACTION_RESTART
        ) return
        if (AccountRepository(context).loadKeepAliveEnabled()) {
            MuseKeepAliveService.startIfEnabled(context)
        }
    }
}