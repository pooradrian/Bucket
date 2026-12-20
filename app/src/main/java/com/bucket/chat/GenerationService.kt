package com.bucket.chat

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
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.bucket.BucketApp
import com.bucket.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

class GenerationService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var watcher: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val engine = (application as BucketApp).containerOrNull()?.generation
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            notification(
                engine?.runs?.value?.values?.firstOrNull()?.label,
                engine?.runs?.value?.size ?: 0,
                (engine?.background?.value ?: 0) > 0,
            ),
            if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0,
        )
        running = true
        if (intent?.action == ACTION_STOP) engine?.stopAll()
        if (engine == null) {
            stopSelfNow()
            return START_NOT_STICKY
        }
        if (!wantRunning) {
            stopSelfNow()
            return START_NOT_STICKY
        }
        if (watcher == null) {
            watcher = scope.launch {
                combine(engine.runs, engine.background) { runs, background -> runs to background }.collect { (runs, background) ->
                    if (runs.isNotEmpty() || background > 0) {
                        getSystemService(NotificationManager::class.java).notify(
                            NOTIFICATION_ID,
                            notification(runs.values.firstOrNull()?.label, runs.size, background > 0),
                        )
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun stopSelfNow() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        running = false
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        scope.cancel()
        super.onDestroy()
    }

    private fun notification(label: String?, count: Int, background: Boolean): Notification {
        ensureChannel(this)
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 1,
            Intent(this, GenerationService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val title = when {
            count > 1 -> "Generating $count replies…"
            label != null -> "$label is replying…"
            background -> "Finishing chat update…"
            else -> "Generating reply…"
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle(title)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(open)
            .apply { if (count > 0) addAction(0, "Stop", stop) }
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "generation"
        private const val NOTIFICATION_ID = 1001
        private const val ACTION_STOP = "com.bucket.action.STOP_GENERATION"
        @Volatile private var running = false
        @Volatile private var wantRunning = false

        fun start(context: Context) {
            wantRunning = true
            ContextCompat.startForegroundService(context, Intent(context, GenerationService::class.java))
        }

        fun stop(context: Context) {
            wantRunning = false
            context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
            if (running) context.stopService(Intent(context, GenerationService::class.java))
        }

        private fun ensureChannel(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, "Reply in progress", NotificationManager.IMPORTANCE_LOW).apply {
                        description = "Shown while a reply is being generated"
                        setShowBadge(false)
                    },
                )
            }
        }
    }
}
