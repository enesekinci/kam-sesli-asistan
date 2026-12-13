package com.kam.asistan

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Kendini guncelleme: sunucuda daha yeni surum varsa indirir ve Android'in "Guncelle" penceresini acar.
 * Kurulumu her zaman kullanici onaylar (Android bunu zorunlu tutar).
 */
object Updater {
    private val busy = AtomicBoolean(false)
    private val http = OkHttpClient.Builder().readTimeout(120, TimeUnit.SECONDS).build()
    const val ACTION = "com.kam.asistan.UPDATE_STATUS"

    private fun get(ctx: Context, path: String) = Request.Builder().url(Api.baseUrl(ctx) + path)
        .header("Authorization", "Bearer ${BuildConfig.KAM_TOKEN}").build()

    /** force=false: en fazla 6 saatte bir bakar. */
    fun check(ctx: Context, force: Boolean = false, onMsg: (String) -> Unit = {}) {
        val p = ctx.getSharedPreferences("kam", Context.MODE_PRIVATE)
        if (!force && System.currentTimeMillis() - p.getLong("upd_checked", 0) < 6 * 3600_000L) return
        if (!busy.compareAndSet(false, true)) return
        Thread {
            try {
                p.edit().putLong("upd_checked", System.currentTimeMillis()).apply()
                val info = http.newCall(get(ctx, "/app/version")).execute().use { r ->
                    if (!r.isSuccessful) throw RuntimeException("sunucu ${r.code}"); JSONObject(r.body.string())
                }
                val code = info.optInt("versionCode", 0)
                val name = info.optString("versionName")
                if (code <= BuildConfig.VERSION_CODE) { if (force) onMsg("KAM guncel (${BuildConfig.VERSION_NAME})"); return@Thread }
                if (Build.VERSION.SDK_INT >= 26 && !ctx.packageManager.canRequestPackageInstalls()) {
                    onMsg("Yeni surum $name var. Kurabilmem icin KAM'a 'bilinmeyen uygulamalari yukle' izni ver (Guncelle'ye bas).")
                    notify(ctx, "KAM $name hazir", "Guncellemek icin dokun",
                        Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            android.net.Uri.parse("package:${ctx.packageName}")))
                    return@Thread
                }
                onMsg("Yeni surum $name indiriliyor…")
                val f = File(ctx.cacheDir, "kam-update.apk")
                http.newCall(get(ctx, "/app/kam.apk")).execute().use { r ->
                    if (!r.isSuccessful) throw RuntimeException("indirme ${r.code}")
                    f.outputStream().use { r.body.byteStream().copyTo(it) }
                }
                Api.log(ctx, "guncelleme indirildi: ${BuildConfig.VERSION_NAME} -> $name (${f.length() / 1_000_000} MB)")
                install(ctx, f)
                onMsg("$name hazir: cikan pencerede Guncelle'ye bas.")
            } catch (e: Exception) {
                Api.log(ctx, "guncelleme hatasi: $e")
                if (force) onMsg("Guncelleme bakilamadi: ${e.message}")
            } finally { busy.set(false) }
        }.start()
    }

    private fun install(ctx: Context, f: File) {
        val pi = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        val id = pi.createSession(params)
        pi.openSession(id).use { s ->
            s.openWrite("kam.apk", 0, f.length()).use { out -> f.inputStream().use { it.copyTo(out) }; s.fsync(out) }
            val cb = PendingIntent.getBroadcast(ctx, id, Intent(ctx, UpdateReceiver::class.java).setAction(ACTION),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
            s.commit(cb.intentSender)
        }
    }

    fun notify(ctx: Context, title: String, text: String, intent: Intent) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("guncelleme", "Guncelleme", NotificationManager.IMPORTANCE_HIGH))
        val pi = PendingIntent.getActivity(ctx, 77, intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        nm.notify(77, android.app.Notification.Builder(ctx, "guncelleme")
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(title).setContentText(text).setContentIntent(pi).setAutoCancel(true).build())
    }
}

class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        when (val st = i.getIntExtra(PackageInstaller.EXTRA_STATUS, -999)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = (if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                    else i.getParcelableExtra(Intent.EXTRA_INTENT)) ?: return
                // Ekran ustu izni varsa pencere dogrudan acilir; yoksa bildirime dokunulur
                runCatching { ctx.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                Updater.notify(ctx, "KAM guncellemesi hazir", "Kurmak icin dokun", confirm)
            }
            PackageInstaller.STATUS_SUCCESS -> Api.log(ctx, "guncelleme kuruldu")
            else -> Api.log(ctx, "guncelleme kurulamadi: $st ${i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
        }
    }
}
