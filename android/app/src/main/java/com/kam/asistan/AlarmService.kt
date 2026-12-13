package com.kam.asistan

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator

/**
 * Alarm sesi: ALARM kanalindan calar (sessiz mod / Rahatsiz Etmeyin'i asar), alarm ses seviyesi
 * en yuksege cekilir, ses 0'dan 60 sn'de tam guce cikar, titresim. Kullanici uyandigini
 * kanitlayana kadar susmaz (en fazla 60 dk).
 */
class AlarmService : Service() {

    companion object {
        private const val CH = "kam_alarm"
        @Volatile var currentId: String? = null
        @Volatile var currentText: String? = null

        fun start(ctx: Context, id: String, metin: String) {
            ctx.startForegroundService(Intent(ctx, AlarmService::class.java)
                .putExtra("id", id).putExtra("metin", metin))
        }

        fun stop(ctx: Context) = ctx.stopService(Intent(ctx, AlarmService::class.java))
    }

    private var player: MediaPlayer? = null
    private var wake: PowerManager.WakeLock? = null
    private var oldVolume = -1
    private val h = Handler(Looper.getMainLooper())
    private var level = 0.15f

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val id = intent?.getStringExtra("id") ?: "alarm"
        val metin = intent?.getStringExtra("metin") ?: "Uyanma vakti"
        currentId = id; currentText = metin
        startForeground(2, notification(id, metin), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        wake = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "kam:alarm").apply { acquire(60 * 60 * 1000L) }
        startSound()
        // Ekran aciksa dogrudan ac; kilitliyse tam ekran bildirimi (fullScreenIntent) acar
        runCatching { startActivity(Intent(this, AlarmActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        h.postDelayed({ stopSelf() }, 60 * 60 * 1000L)
        return START_STICKY
    }

    private fun startSound() {
        if (player != null) return
        val am = getSystemService(AudioManager::class.java)
        oldVolume = am.getStreamVolume(AudioManager.STREAM_ALARM)
        am.setStreamVolume(AudioManager.STREAM_ALARM, am.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0)
        val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
        player = MediaPlayer().apply {
            setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            setDataSource(this@AlarmService, uri)
            isLooping = true
            setVolume(level, level)
            prepare()
            start()
        }
        val ramp = object : Runnable {
            override fun run() {
                level = minOf(1f, level + 0.05f)
                player?.setVolume(level, level)
                if (level < 1f) h.postDelayed(this, 3000)
            }
        }
        h.postDelayed(ramp, 3000)
        getSystemService(Vibrator::class.java)?.vibrate(
            VibrationEffect.createWaveform(longArrayOf(0, 800, 600), 0),
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build())
    }

    private fun notification(id: String, metin: String): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH, "Alarm", NotificationManager.IMPORTANCE_HIGH).apply {
            setSound(null, null); setBypassDnd(true)
        })
        val full = PendingIntent.getActivity(this, 4, Intent(this, AlarmActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CH)
            .setSmallIcon(R.drawable.ic_kam)
            .setContentTitle("⏰ $metin")
            .setContentText("Susturmak icin uyandigini kanitla")
            .setCategory(Notification.CATEGORY_ALARM)
            .setFullScreenIntent(full, true)
            .setContentIntent(full)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        h.removeCallbacksAndMessages(null)
        runCatching { player?.stop(); player?.release() }
        player = null
        getSystemService(Vibrator::class.java)?.cancel()
        if (oldVolume >= 0) runCatching {
            getSystemService(AudioManager::class.java).setStreamVolume(AudioManager.STREAM_ALARM, oldVolume, 0)
        }
        runCatching { wake?.release() }
        currentId = null; currentText = null
        super.onDestroy()
    }
}
