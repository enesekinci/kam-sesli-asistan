package com.kam.asistan

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlin.concurrent.thread

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        when (intent.action) {
            AlarmSync.ACTION_SYNC -> {
                val pending = goAsync()
                thread { runCatching { AlarmSync.sync(ctx) }; pending.finish() }
            }
            AlarmSync.ACTION_FIRE -> {
                val id = intent.getStringExtra("id") ?: return
                val metin = intent.getStringExtra("metin") ?: "Hatirlatici"
                if (intent.getBooleanExtra("uyandirma", false)) {
                    AlarmService.start(ctx, id, metin)
                } else {
                    reminderNotification(ctx, id, metin)
                    // tekrarlayan ise bir sonrakini kur (sunucu zaten ileri aldi)
                    val pending = goAsync()
                    thread { Thread.sleep(30_000); runCatching { AlarmSync.sync(ctx) }; pending.finish() }
                }
            }
        }
    }

    private fun reminderNotification(ctx: Context, id: String, metin: String) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("kam_rem", "Hatirlaticilar",
            NotificationManager.IMPORTANCE_HIGH))
        val open = PendingIntent.getActivity(ctx, 3, Intent(ctx, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE)
        nm.notify(id.hashCode(), Notification.Builder(ctx, "kam_rem")
            .setSmallIcon(R.drawable.ic_kam)
            .setContentTitle("🔔 KAM")
            .setContentText(metin)
            .setStyle(Notification.BigTextStyle().bigText(metin))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build())
    }
}

/** Telefon yeniden baslayinca / uygulama guncellenince alarmlari tekrar kur. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val pending = goAsync()
        if (WakeService.enabled(ctx)) {
            // Android 14+ acilista mikrofon servisini baslatmaya izin vermeyebilir -> dokununca baslasin
            val ok = runCatching { WakeService.setEnabled(ctx, true) }.isSuccess
            if (!ok) {
                val nm = ctx.getSystemService(android.app.NotificationManager::class.java)
                nm.createNotificationChannel(android.app.NotificationChannel("kam_rem", "KAM hatirlatici",
                    android.app.NotificationManager.IMPORTANCE_HIGH))
                val open = android.app.PendingIntent.getActivity(ctx, 9, Intent(ctx, MainActivity::class.java),
                    android.app.PendingIntent.FLAG_IMMUTABLE)
                nm.notify(9, android.app.Notification.Builder(ctx, "kam_rem").setSmallIcon(R.drawable.ic_kam)
                    .setContentTitle("KAM").setContentText("${WakeWord.PHRASE} icin dokun (telefon yeniden basladi)")
                    .setContentIntent(open).setAutoCancel(true).build())
            }
        }
        thread { runCatching { AlarmSync.sync(ctx) }.onFailure { AlarmSync.scheduleNextSync(ctx) }; pending.finish() }
    }
}
