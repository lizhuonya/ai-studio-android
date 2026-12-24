package com.aistudio.client

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

class KeepAliveService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null
    private var currentStatus: String = DEFAULT_STATUS

    private val stopReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == ACTION_STOP) {
                stopSelf()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        registerStopReceiver()
        acquireWakeLock()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                currentStatus = intent.getStringExtra(EXTRA_STATUS) ?: DEFAULT_STATUS
                startForegroundCompat()
                isRunning = true
            }
            ACTION_UPDATE -> {
                val status = intent.getStringExtra(EXTRA_STATUS)
                if (!status.isNullOrEmpty()) {
                    currentStatus = status
                    if (isRunning) {
                        updateNotification()
                    }
                }
            }
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            else -> {
                startForegroundCompat()
                isRunning = true
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        isRunning = false
        releaseWakeLock()
        unregisterStopReceiver()
        super.onDestroy()
    }

    private fun startForegroundCompat() {
        val notification = buildNotification(currentStatus)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceCompat.startForeground(
                this,
                NOTIF_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            ServiceCompat.startForeground(
                this,
                NOTIF_ID,
                notification,
                0
            )
        }
    }

    private fun updateNotification() {
        val notification = buildNotification(currentStatus)
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(NOTIF_ID, notification)
    }

    private fun buildNotification(status: String): Notification {
        val contentIntent = PendingIntent.getActivity(
            this,
            REQ_CONTENT,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val refreshIntent = PendingIntent.getBroadcast(
            this,
            REQ_REFRESH,
            Intent(ACTION_REFRESH).setPackage(packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = PendingIntent.getBroadcast(
            this,
            REQ_STOP,
            Intent(ACTION_STOP).setPackage(packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.notif_channel_name))
            .setContentText(status)
            .setStyle(NotificationCompat.BigTextStyle().bigText(status))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(contentIntent)
            .addAction(0, getString(R.string.notif_action_back), contentIntent)
            .addAction(0, getString(R.string.notif_action_refresh), refreshIntent)
            .addAction(0, getString(R.string.notif_action_stop), stopIntent)
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (manager.getNotificationChannel(CHANNEL_ID) != null) return
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notif_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notif_channel_desc)
                setShowBadge(false)
                enableLights(false)
                enableVibration(false)
            }
            manager.createNotificationChannel(channel)
        }
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            WAKE_LOCK_TAG
        ).apply {
            setReferenceCounted(false)
            acquire(WAKE_LOCK_TIMEOUT_MS)
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.let {
            if (it.isHeld) {
                try {
                    it.release()
                } catch (_: RuntimeException) {
                }
            }
        }
        wakeLock = null
    }

    private fun registerStopReceiver() {
        val filter = IntentFilter(ACTION_STOP)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(stopReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(stopReceiver, filter)
        }
    }

    private fun unregisterStopReceiver() {
        try {
            unregisterReceiver(stopReceiver)
        } catch (_: IllegalArgumentException) {
        }
    }

    companion object {
        const val ACTION_START = "com.aistudio.client.action.KEEPALIVE_START"
        const val ACTION_UPDATE = "com.aistudio.client.action.KEEPALIVE_UPDATE"
        const val ACTION_STOP = "com.aistudio.client.action.KEEPALIVE_STOP"
        const val ACTION_REFRESH = "com.aistudio.client.action.KEEPALIVE_REFRESH"
        const val ACTION_STOPPED = "com.aistudio.client.action.KEEPALIVE_STOPPED"
        const val EXTRA_STATUS = "extra_status"

        private const val CHANNEL_ID = "aistudio_keepalive_channel"
        private const val NOTIF_ID = 1001
        private const val WAKE_LOCK_TAG = "AIStudio:StreamingWakeLock"
        private const val WAKE_LOCK_TIMEOUT_MS = 10 * 60 * 1000L
        private const val DEFAULT_STATUS = "AI Studio 后台保活运行中"

        private const val REQ_CONTENT = 2001
        private const val REQ_REFRESH = 2002
        private const val REQ_STOP = 2003

        @Volatile
        var isRunning: Boolean = false

        @Volatile
        private var lastSentStatus: String = ""

        fun start(context: Context, status: String = DEFAULT_STATUS) {
            lastSentStatus = status
            val intent = Intent(context, KeepAliveService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_STATUS, status)
            }
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (_: RuntimeException) {
            }
        }

        fun updateStatus(context: Context, status: String) {
            if (!isRunning || status.isBlank() || status == lastSentStatus) return
            lastSentStatus = status
            val intent = Intent(context, KeepAliveService::class.java).apply {
                action = ACTION_UPDATE
                putExtra(EXTRA_STATUS, status)
            }
            try {
                context.startService(intent)
            } catch (_: RuntimeException) {
            }
        }

        fun stop(context: Context) {
            lastSentStatus = ""
            val intent = Intent(context, KeepAliveService::class.java).apply {
                action = ACTION_STOP
            }
            try {
                context.startService(intent)
            } catch (_: RuntimeException) {
            }
            context.sendBroadcast(Intent(ACTION_STOPPED).setPackage(context.packageName))
        }
    }
}
