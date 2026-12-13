package com.kam.asistan

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import java.time.OffsetDateTime
import kotlin.concurrent.thread

/**
 * Sunucudaki alarm/hatirlaticilari telefonun kendi saatine kurar:
 * sunucuya veya internete ulasilamasa bile alarm calar.
 * Alarm -> setAlarmClock (en guvenilir, uyku modunu deler); hatirlatici -> tam zamanli bildirim.
 */
object AlarmSync {
    private const val PREF = "alarms"
    private const val TAG = "KAM"
    const val ACTION_FIRE = "com.kam.asistan.FIRE"
    const val ACTION_SYNC = "com.kam.asistan.SYNC"

    fun syncAsync(ctx: Context, done: ((String) -> Unit)? = null) {
        val app = ctx.applicationContext
        thread { done?.invoke(runCatching { sync(app) }.getOrElse { "Alarm esitlenemedi: ${it.message}" }) }
    }

    @Synchronized
    fun sync(ctx: Context): String {
        val am = ctx.getSystemService(AlarmManager::class.java)
        val prefs = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val list = Api.alarms(ctx)
        val now = System.currentTimeMillis()
        val seen = mutableSetOf<String>()
        var nAlarm = 0
        var nRem = 0
        for (i in 0 until list.length()) {
            val r = list.getJSONObject(i)
            val id = r.getString("id")
            val at = runCatching { OffsetDateTime.parse(r.getString("sonraki")).toInstant().toEpochMilli() }
                .getOrNull() ?: continue
            if (at <= now) continue
            val wake = r.optBoolean("uyandirma")
            seen += id
            val pi = fireIntent(ctx, id, r.getString("metin"), wake)
            if (wake) {
                val show = PendingIntent.getActivity(ctx, id.hashCode(), android.content.Intent(ctx, MainActivity::class.java),
                    PendingIntent.FLAG_IMMUTABLE)
                am.setAlarmClock(AlarmManager.AlarmClockInfo(at, show), pi)
                nAlarm++
            } else {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
                nRem++
            }
            prefs.edit().putString(id, "${r.getString("metin")}|$wake").apply()
        }
        // sunucuda silinenleri telefondan da kaldir
        for ((id, v) in prefs.all) {
            if (id in seen) continue
            val (metin, wake) = (v as String).split("|").let { it[0] to (it.getOrNull(1) == "true") }
            am.cancel(fireIntent(ctx, id, metin, wake))
            prefs.edit().remove(id).apply()
        }
        scheduleNextSync(ctx)
        Log.i(TAG, "esitlendi: $nAlarm alarm, $nRem hatirlatici")
        return "Esitlendi: $nAlarm alarm, $nRem hatirlatici"
    }

    fun fireIntent(ctx: Context, id: String, metin: String, wake: Boolean): PendingIntent =
        PendingIntent.getBroadcast(ctx, id.hashCode(),
            Intent(ctx, AlarmReceiver::class.java).setAction(ACTION_FIRE)
                .putExtra("id", id).putExtra("metin", metin).putExtra("uyandirma", wake),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    /** 15 dk'da bir yeniden esitle (yeni kurulan alarmlar telefona gelsin). */
    fun scheduleNextSync(ctx: Context) {
        val am = ctx.getSystemService(AlarmManager::class.java)
        val pi = PendingIntent.getBroadcast(ctx, 0,
            Intent(ctx, AlarmReceiver::class.java).setAction(ACTION_SYNC), PendingIntent.FLAG_IMMUTABLE)
        am.setInexactRepeating(AlarmManager.ELAPSED_REALTIME_WAKEUP,
            android.os.SystemClock.elapsedRealtime() + AlarmManager.INTERVAL_FIFTEEN_MINUTES,
            AlarmManager.INTERVAL_FIFTEEN_MINUTES, pi)
    }
}
