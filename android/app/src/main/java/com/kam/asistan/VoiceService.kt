package com.kam.asistan

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder

/** Ekran kapansa da konusma surebilsin diye mikrofon on plan servisi. */
class VoiceService : Service(), LiveSession.Listener {

    companion object {
        const val EXTRA_OPENING = "opening"
        private const val CH = "kam_voice"
        @Volatile var ui: LiveSession.Listener? = null
        @Volatile var active = false

        fun start(ctx: Context, opening: String? = null) {
            ctx.startForegroundService(Intent(ctx, VoiceService::class.java).putExtra(EXTRA_OPENING, opening))
        }

        fun stop(ctx: Context) {
            ctx.startService(Intent(ctx, VoiceService::class.java).setAction("stop"))
        }
    }

    private var session: Talk? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "stop") {
            session?.stop("Kapattin") ?: stopSelf()
            return START_NOT_STICKY
        }
        startForeground(1, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        if (session == null) {
            active = true
            session = Talk.create(this, intent?.getStringExtra(EXTRA_OPENING), this).also { it.start() }
        }
        return START_NOT_STICKY
    }

    private fun notification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH, "KAM konusma", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 1, Intent(this, VoiceService::class.java).setAction("stop"),
            PendingIntent.FLAG_IMMUTABLE)
        val open = PendingIntent.getActivity(this, 2, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CH)
            .setSmallIcon(R.drawable.ic_kam)
            .setContentTitle("KAM dinliyor")
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Bitir", stop).build())
            .setOngoing(true)
            .build()
    }

    override fun onStatus(text: String) { ui?.onStatus(text) }
    override fun onUser(text: String) { ui?.onUser(text) }
    override fun onKam(text: String) { ui?.onKam(text) }

    override fun onEnded(reason: String) {
        active = false
        session = null
        ui?.onEnded(reason)
        AlarmSync.syncAsync(this) // konusmada alarm kurulmus olabilir
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }
}
