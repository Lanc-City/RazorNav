package com.example.razornav

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

/**
 * Single ongoing navigation notification for Razor Nav. It runs one silent,
 * low-importance foreground service while guidance is active. The same
 * notification ID is used for full next-turn text and for the compact
 * "RazorNav is guiding you" fallback.
 */
class TurnNotificationController private constructor() {

    companion object {
        const val CHANNEL_ID = "razornav_navigation_guidance"
        const val NOTIFICATION_ID = 7301
        private const val EXTRA_GUIDING = "guiding"
        private const val EXTRA_ENABLED = "enabled"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_CONTENT = "content"
        private const val COMPACT_TEXT = "RazorNav is guiding you"

        @Volatile
        private var serviceRunning: Boolean = false

        @Volatile
        private var serviceStartPending: Boolean = false

        @Volatile
        private var notificationActive: Boolean = false

        fun updateGuidance(
            context: Context,
            enabled: Boolean,
            title: String,
            distanceText: String
        ) {
            val app = context.applicationContext
            ensureChannel(app)
            if (!serviceRunning && !serviceStartPending) {
                val intent = Intent(app, TurnNotificationService::class.java).apply {
                    putExtra(EXTRA_GUIDING, true)
                    putExtra(EXTRA_ENABLED, enabled)
                    putExtra(EXTRA_TITLE, title)
                    putExtra(EXTRA_CONTENT, distanceText)
                }
                val started = runCatching {
                    ContextCompat.startForegroundService(app, intent)
                }.isSuccess
                if (started) {
                    serviceStartPending = true
                    notificationActive = true
                } else {
                    notifySameId(app, buildNotification(app, enabled, title, distanceText))
                }
            } else {
                notifySameId(app, buildNotification(app, enabled, title, distanceText))
            }
        }

        fun stop(context: Context) {
            val app = context.applicationContext
            if (serviceRunning || serviceStartPending) {
                runCatching {
                    app.stopService(Intent(app, TurnNotificationService::class.java))
                }
                serviceRunning = false
                serviceStartPending = false
            }
            if (notificationActive) {
                runCatching {
                    NotificationManagerCompat.from(app).cancel(NOTIFICATION_ID)
                }
                notificationActive = false
            }
        }

        internal fun ensureChannel(context: Context) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (manager.getNotificationChannel(CHANNEL_ID) != null) return
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Navigation guidance",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Silent ongoing navigation status"
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            manager.createNotificationChannel(channel)
        }

        internal fun buildNotification(
            context: Context,
            enabled: Boolean,
            title: String,
            distanceText: String
        ): Notification {
            val builder = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_menu_mylocation)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
                .setShowWhen(false)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            if (enabled && title.isNotBlank()) {
                builder.setContentTitle(title)
                if (distanceText.isNotBlank()) {
                    builder.setContentText(distanceText)
                }
            } else {
                builder.setContentText(COMPACT_TEXT)
            }
            return builder.build()
        }

        private fun notifySameId(context: Context, notification: Notification) {
            runCatching {
                NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification)
                notificationActive = true
            }
        }

        internal fun onServiceStarted() {
            serviceRunning = true
            serviceStartPending = false
            notificationActive = true
        }

        internal fun onServiceStopped() {
            serviceRunning = false
            serviceStartPending = false
        }
    }
}

/**
 * Foreground service host for [TurnNotificationController]. It uses the same
 * notification ID for every guidance update and stops itself when guidance
 * ends.
 */
class TurnNotificationService : Service() {

    override fun onCreate() {
        super.onCreate()
        TurnNotificationController.ensureChannel(this)
        // Enter the foreground immediately so a pending start request always
        // satisfies the platform timeout, even before onStartCommand runs.
        val fallback = TurnNotificationController.buildNotification(
            this,
            enabled = false,
            title = "",
            distanceText = ""
        )
        if (enterForeground(fallback)) {
            TurnNotificationController.onServiceStarted()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val guiding = intent?.getBooleanExtra("guiding", false) ?: false
        if (!guiding) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            TurnNotificationController.onServiceStopped()
            stopSelf()
            return START_NOT_STICKY
        }
        val enabled = intent?.getBooleanExtra("enabled", true) ?: true
        val title = intent?.getStringExtra("title").orEmpty()
        val content = intent?.getStringExtra("content").orEmpty()
        val notification = TurnNotificationController.buildNotification(
            this,
            enabled,
            title,
            content
        )
        if (enterForeground(notification)) {
            TurnNotificationController.onServiceStarted()
        } else {
            // Never leave a startForegroundService() request pending: post
            // the guidance as a normal notification and stop the service.
            runCatching {
                NotificationManagerCompat.from(this).notify(
                    TurnNotificationController.NOTIFICATION_ID,
                    notification
                )
            }
            TurnNotificationController.onServiceStopped()
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun enterForeground(notification: Notification): Boolean {
        val types = listOf(
            ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        )
        for (type in types) {
            val entered = runCatching {
                ServiceCompat.startForeground(
                    this,
                    TurnNotificationController.NOTIFICATION_ID,
                    notification,
                    type
                )
            }.onFailure { error ->
                Log.w(
                    "TurnNotification",
                    "startForeground failed for type=$type",
                    error
                )
            }.isSuccess
            if (entered) return true
        }
        return runCatching {
            @Suppress("DEPRECATION")
            startForeground(TurnNotificationController.NOTIFICATION_ID, notification)
        }.onFailure { error ->
            Log.e("TurnNotification", "startForeground failed", error)
        }.isSuccess
    }

    override fun onDestroy() {
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        TurnNotificationController.onServiceStopped()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
