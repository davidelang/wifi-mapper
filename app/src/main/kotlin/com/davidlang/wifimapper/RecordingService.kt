package com.davidlang.wifimapper

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager

/** Keeps the walk recording after the screen turns off, and offers Stop on the notification. */
class RecordingService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null
    private val main = Handler(Looper.getMainLooper())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        synchronized(gate) { instance = this }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        showForeground()
        if (intent?.action == ACTION_STOP) {
            (application as WifiMapperApp).endRecording()
            return START_NOT_STICKY
        }
        acquireWake()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        releaseWake()
        synchronized(gate) {
            if (instance === this) instance = null
        }
        val app = application as WifiMapperApp
        if (app.recorder.openRunId != null) {
            restartIfWalkOpen(applicationContext)
        }
        super.onDestroy()
    }

    /** Location for the whole walk. Connected-device is added only while a reason is active. */
    private fun showForeground() {
        val notification = notification()
        if (Build.VERSION.SDK_INT >= 34) {
            val connected = synchronized(gate) { reasons.isNotEmpty() }
            val type = if (connected) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            }
            try {
                startForeground(NOTIFICATION_ID, notification, type)
            } catch (_: SecurityException) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
            }
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun acquireWake() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(PowerManager::class.java) ?: return
        val lock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "wifi-mapper:recording")
        lock.setReferenceCounted(false)
        lock.acquire()
        wakeLock = lock
    }

    private fun releaseWake() {
        val lock = wakeLock ?: return
        try {
            if (lock.isHeld) lock.release()
        } catch (_: Throwable) {
        }
        wakeLock = null
    }

    private fun notification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            if (manager.getNotificationChannel(CHANNEL) == null) {
                val channel = NotificationChannel(CHANNEL, S("Recording"), NotificationManager.IMPORTANCE_DEFAULT)
                manager.createNotificationChannel(channel)
            }
        }
        val stop = Intent(this, RecordingService::class.java).setAction(ACTION_STOP)
        val pending = PendingIntent.getService(
            this,
            1,
            stop,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val exit = Intent(this, RecordingActivity::class.java).setAction(ACTION_EXIT)
        val pendingExit = PendingIntent.getActivity(
            this,
            2,
            exit,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(this, CHANNEL)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentTitle(S("Wi-Fi Mapper"))
            .setContentText(S("A walk is recording"))
            .setOngoing(true)
            .addAction(Notification.Action.Builder(0, S("Stop"), pending).build())
            .addAction(Notification.Action.Builder(0, S("Exit"), pendingExit).build())
            .build()
    }

    companion object {
        const val ACTION_STOP = "com.davidlang.wifimapper.STOP_RECORDING"
        const val ACTION_EXIT = "com.davidlang.wifimapper.EXIT_APP"
        const val REASON_UWB = "uwb"
        const val REASON_AT_AP = "at_ap"
        private const val CHANNEL = "recording"
        private const val NOTIFICATION_ID = 7
        private val gate = Any()
        private val reasons = HashSet<String>()
        private var instance: RecordingService? = null

        fun start(context: Context) {
            val intent = Intent(context, RecordingService::class.java)
            if (Build.VERSION.SDK_INT >= 26) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        /** Starts again while a walk stays open. Retries on the main thread when the first try fails. */
        fun restartIfWalkOpen(context: Context, attempt: Int = 0) {
            val app = context.applicationContext as? WifiMapperApp ?: return
            if (app.recorder.openRunId == null) return
            val ctx = context.applicationContext
            val retry = Runnable {
                val live = ctx.applicationContext as? WifiMapperApp ?: return@Runnable
                if (live.recorder.openRunId == null) return@Runnable
                try {
                    start(ctx)
                } catch (_: Throwable) {
                    if (attempt < 4) {
                        val next = attempt + 1
                        AppClock.postDelayed(restartHandler, Runnable { restartIfWalkOpen(ctx, next) }, 500L * next)
                    }
                }
            }
            if (Looper.myLooper() == Looper.getMainLooper()) {
                retry.run()
            } else {
                AppClock.post(restartHandler, retry)
            }
        }

        private val restartHandler = Handler(Looper.getMainLooper())

        /** Drops a previous walk's reasons before this walk starts the service. */
        fun prepareWalk() {
            synchronized(gate) { reasons.clear() }
        }

        /** Updates the running service. A reason set before it exists is applied on start. */
        fun noteConnectedDevice(reason: String, active: Boolean) {
            val service = synchronized(gate) {
                if (active) reasons.add(reason) else reasons.remove(reason)
                instance
            } ?: return
            if (Looper.myLooper() == Looper.getMainLooper()) {
                service.showForeground()
            } else {
                AppClock.post(service.main) {
                    if (synchronized(gate) { instance } === service) service.showForeground()
                }
            }
        }
    }
}
