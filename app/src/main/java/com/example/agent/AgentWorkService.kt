package com.example.agent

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
import android.util.Log
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.R

private const val TAG = "SkimAgentNotif"

/**
 * Lightweight foreground service that keeps Skim alive while performing autonomous
 * actions and displays a visible live progress notification in the status bar and shade
 * (even when floating overlay permission is turned off).
 */
class AgentWorkService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                SkimAgentEngine.get(this).stop("Stopped from notification.", stopNotificationService = false)
                stopForegroundCompat()
                isServiceActive = false
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_DONE -> {
                val summary = intent.getStringExtra(EXTRA_TEXT).orEmpty().ifBlank { "Task finished." }
                stopForegroundCompat()
                postDoneNotification(this, summary)
                isServiceActive = false
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_CLEAR -> {
                stopForegroundCompat()
                isServiceActive = false
                stopSelf()
                return START_NOT_STICKY
            }
            else -> {
                val title = intent?.getStringExtra(EXTRA_TITLE)
                    ?: getString(R.string.agent_notification_title)
                val text = intent?.getStringExtra(EXTRA_TEXT)
                    ?: "Working…"
                val step = intent?.getIntExtra(EXTRA_STEP, 0) ?: 0
                val maxSteps = intent?.getIntExtra(EXTRA_MAX_STEPS, 0) ?: 0
                val notification = buildWorkingNotification(this, title, text, step, maxSteps)
                startForegroundCompat(notification)
                return START_STICKY
            }
        }
    }

    override fun onDestroy() {
        isServiceActive = false
        stopForegroundCompat()
        super.onDestroy()
    }

    private fun startForegroundCompat(notification: Notification) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    WORKING_NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            } else {
                startForeground(WORKING_NOTIFICATION_ID, notification)
            }
            isServiceActive = true
        } catch (e: Exception) {
            isServiceActive = false
            Log.e(TAG, "Failed to start foreground notification", e)
        }
    }

    private fun stopForegroundCompat() {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
        }
    }

    private fun createChannel() {
        ensureChannel(this)
    }

    companion object {
        private const val CHANNEL_ID = "skim_agent_live_v2"
        private const val WORKING_NOTIFICATION_ID = 4103
        private const val DONE_NOTIFICATION_ID = 4104

        private const val ACTION_UPDATE = "com.example.agent.ACTION_UPDATE"
        private const val ACTION_STOP = "com.example.agent.ACTION_STOP"
        private const val ACTION_DONE = "com.example.agent.ACTION_DONE"
        private const val ACTION_CLEAR = "com.example.agent.ACTION_CLEAR"

        private const val EXTRA_TITLE = "extra_title"
        private const val EXTRA_TEXT = "extra_text"
        private const val EXTRA_STEP = "extra_step"
        private const val EXTRA_MAX_STEPS = "extra_max_steps"

        @Volatile
        private var isServiceActive: Boolean = false

        private fun ensureChannel(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val manager = context.getSystemService(NotificationManager::class.java) ?: return
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    context.getString(R.string.agent_channel_name),
                    NotificationManager.IMPORTANCE_DEFAULT
                ).apply {
                    description = context.getString(R.string.agent_channel_description)
                    setShowBadge(true)
                    enableVibration(false)
                    setSound(null, null)
                    lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                }
                manager.createNotificationChannel(channel)
            }
        }

        private fun buildWorkingNotification(
            context: Context,
            title: String,
            text: String,
            step: Int,
            maxSteps: Int
        ): Notification {
            val openPending = PendingIntent.getActivity(
                context,
                10,
                Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val stopPending = PendingIntent.getService(
                context,
                11,
                Intent(context, AgentWorkService::class.java).apply { action = ACTION_STOP },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val builder = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_menu_compass)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setCategory(NotificationCompat.CATEGORY_PROGRESS)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setContentIntent(openPending)
                .addAction(0, context.getString(R.string.agent_notification_stop), stopPending)

            if (step > 0 && maxSteps > 0) {
                builder.setProgress(maxSteps, step.coerceAtMost(maxSteps), false)
            } else {
                builder.setProgress(0, 0, true)
            }

            return builder.build()
        }

        private fun postDoneNotification(context: Context, summary: String) {
            ensureChannel(context)
            val openPending = PendingIntent.getActivity(
                context,
                12,
                Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notification = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_menu_compass)
                .setContentTitle(context.getString(R.string.agent_notification_done_title))
                .setContentText(summary)
                .setStyle(NotificationCompat.BigTextStyle().bigText(summary))
                .setAutoCancel(true)
                .setSilent(true)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setContentIntent(openPending)
                .build()

            try {
                context.getSystemService(NotificationManager::class.java)
                    ?.notify(DONE_NOTIFICATION_ID, notification)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to post done notification", e)
            }
        }

        fun update(
            context: Context,
            title: String,
            text: String,
            step: Int = 0,
            maxSteps: Int = 0
        ) {
            ensureChannel(context)
            if (isServiceActive) {
                try {
                    val notification = buildWorkingNotification(context, title, text, step, maxSteps)
                    context.getSystemService(NotificationManager::class.java)
                        ?.notify(WORKING_NOTIFICATION_ID, notification)
                    return
                } catch (e: Exception) {
                    Log.e(TAG, "Failed direct notification update", e)
                }
            }

            val intent = Intent(context, AgentWorkService::class.java).apply {
                action = ACTION_UPDATE
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_TEXT, text)
                putExtra(EXTRA_STEP, step)
                putExtra(EXTRA_MAX_STEPS, maxSteps)
            }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (e: Exception) {
                Log.e(TAG, "startForegroundService failed; falling back to direct notify", e)
                runCatching {
                    val notification = buildWorkingNotification(context, title, text, step, maxSteps)
                    context.getSystemService(NotificationManager::class.java)
                        ?.notify(WORKING_NOTIFICATION_ID, notification)
                }
            }
        }

        fun finish(context: Context, summary: String) {
            if (isServiceActive) {
                val intent = Intent(context, AgentWorkService::class.java).apply {
                    action = ACTION_DONE
                    putExtra(EXTRA_TEXT, summary)
                }
                try {
                    context.startService(intent)
                    return
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to finish service cleanly", e)
                }
            }
            runCatching {
                context.getSystemService(NotificationManager::class.java)
                    ?.cancel(WORKING_NOTIFICATION_ID)
            }
            postDoneNotification(context, summary)
        }

        fun stop(context: Context) {
            if (isServiceActive) {
                val intent = Intent(context, AgentWorkService::class.java).apply {
                    action = ACTION_CLEAR
                }
                try {
                    context.startService(intent)
                    return
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to stop service cleanly", e)
                }
            }
            runCatching {
                context.getSystemService(NotificationManager::class.java)
                    ?.cancel(WORKING_NOTIFICATION_ID)
            }
        }
    }
}
