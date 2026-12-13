package com.kam.asistan

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import org.json.JSONArray
import org.json.JSONObject

/**
 * Gelen mesaj bildirimlerini (WhatsApp, SMS, Telegram) SADECE telefonun hafizasinda tutar; kullanici
 * "kim yazdi / Ahmet ne yazmis" diye sorunca KAM okur. Sunucuya gonderilmez. Cevap: bildirimin kendi
 * "Yanitla" dugmesiyle (uygulama acilmadan).
 */
class KamNotifications : NotificationListenerService() {

    data class Msg(val app: String, val pkg: String, val from: String, val text: String, val at: Long,
                   val key: String, val reply: Notification.Action?)

    companion object {
        private val APPS = mapOf(
            "com.whatsapp" to "WhatsApp", "com.whatsapp.w4b" to "WhatsApp Business",
            "org.telegram.messenger" to "Telegram", "com.google.android.apps.messaging" to "Mesajlar",
            "com.samsung.android.messaging" to "Mesajlar", "com.android.mms" to "Mesajlar",
            "com.instagram.android" to "Instagram")
        private val recent = ArrayDeque<Msg>()
        private const val KEEP = 60
        private const val MAX_AGE = 24 * 3600_000L

        fun enabled(ctx: Context): Boolean =
            (Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners") ?: "")
                .contains(ComponentName(ctx, KamNotifications::class.java).flattenToString())

        @Synchronized private fun add(m: Msg) {
            recent.removeAll { it.pkg == m.pkg && it.from == m.from && it.text == m.text }
            recent.addLast(m)
            while (recent.size > KEEP) recent.removeFirst()
        }

        @Synchronized fun list(who: String?, unreadOnly: Boolean = false): List<Msg> {
            val now = System.currentTimeMillis()
            recent.removeAll { now - it.at > MAX_AGE }
            val q = who?.trim()?.lowercase().orEmpty()
            return recent.filter { q.isEmpty() || it.from.lowercase().contains(q) }
        }

        fun read(ctx: Context, a: JSONObject): JSONObject {
            if (!enabled(ctx)) return JSONObject().put("hata",
                "Bildirim okuma izni yok. Kullaniciya: KAM uygulamasinda 'Gelen mesajlari oku' dugmesine bas ve KAM'i ac.")
            val who = a.optString("kisi").takeIf { it.isNotBlank() }
            val msgs = list(who).takeLast(a.optInt("adet", 10).coerceIn(1, 30))
            if (msgs.isEmpty()) return JSONObject().put("sonuc", if (who != null) "$who kisisinden son 24 saatte mesaj yok" else "Son 24 saatte yeni mesaj yok")
            val fmt = java.text.SimpleDateFormat("HH:mm", java.util.Locale("tr"))
            return JSONObject().put("mesajlar", JSONArray(msgs.map {
                JSONObject().put("uygulama", it.app).put("kimden", it.from).put("metin", it.text)
                    .put("saat", fmt.format(java.util.Date(it.at))).put("cevaplanabilir", it.reply != null)
            }))
        }

        fun reply(ctx: Context, a: JSONObject): JSONObject {
            if (!a.optBoolean("onaylandi")) return JSONObject().put("hata",
                "Once kime ne yazacagini kullaniciya oku; 'evet' derse onaylandi=true ile cagir.")
            val who = a.optString("kisi"); val text = a.optString("metin")
            val m = list(who).lastOrNull { it.reply != null }
                ?: return JSONObject().put("hata", "$who kisisinden cevaplanabilir bir bildirim yok; mesaj_gonder kullan.")
            val action = m.reply!!
            val inputs = action.remoteInputs ?: return JSONObject().put("hata", "bildirim cevap kabul etmiyor")
            val intent = Intent()
            val res = Bundle()
            for (ri in inputs) res.putCharSequence(ri.resultKey, text)
            RemoteInput.addResultsToIntent(inputs, intent, res)
            return try {
                action.actionIntent.send(ctx, 0, intent)
                Api.log(ctx, "bildirimden cevap gonderildi (${m.app})")
                JSONObject().put("sonuc", "${m.from} kisisine ${m.app} uzerinden cevap gonderildi")
            } catch (e: PendingIntent.CanceledException) {
                JSONObject().put("hata", "bildirim kapanmis; mesaj_gonder kullan")
            }
        }
    }

    private val lastAnnounced = HashMap<String, Long>()

    /** Yeni mesaji sesli haber ver: gece (22-08) degil, telefon sessizde degil, ayni kisiden 5 dk'da bir. Icerik okunmaz. */
    private fun announce(app: String, from: String) {
        val p = getSharedPreferences("kam", MODE_PRIVATE)
        if (!p.getBoolean("mesaj_haber", true) || !WakeService.running) return
        val h = java.time.LocalTime.now().hour
        if (h >= 22 || h < 8) return
        val am = getSystemService(android.media.AudioManager::class.java)
        if (am.ringerMode != android.media.AudioManager.RINGER_MODE_NORMAL) return
        if (am.mode != android.media.AudioManager.MODE_NORMAL) return   // caliyor / gorusmede
        val now = System.currentTimeMillis()
        if (now - (lastAnnounced[from] ?: 0) < 5 * 60_000) return
        lastAnnounced[from] = now
        WakeService.localAlerts.add("Yeni $app mesaji: $from yazdi. Sadece kimden geldigini soyle ve 'okuyayim mi?' diye sor; " +
            "evet derse gelen_mesajlari_oku ile oku. Telefon kilitliyse okumak icin kilidi acmasini iste.")
    }

    private val CALL_TEXT = Regex("(?i)(g[oö]r[uü]nt[uü]l[uü]|sesli|gelen|cevaps[iı]z)\\s+(arama|[cç]a[gğ]r[iı])|" +
        "incoming (voice |video )?call|missed (voice |video )?call|calling|ar[iı]yor|aramas[iı]")

    /** Arama bildirimleri (gelen/cevapsiz/suren) mesaj degildir. */
    private fun isCall(sbn: StatusBarNotification): Boolean {
        val n = sbn.notification
        if (n.category == android.app.Notification.CATEGORY_CALL || n.category == android.app.Notification.CATEGORY_MISSED_CALL) return true
        if (n.extras.getString(android.app.Notification.EXTRA_TEMPLATE)?.contains("CallStyle") == true) return true
        if (sbn.isOngoing) return true
        val t = listOfNotNull(n.extras.getCharSequence(android.app.Notification.EXTRA_TEXT),
            n.extras.getCharSequence(android.app.Notification.EXTRA_SUB_TEXT)).joinToString(" ")
        return CALL_TEXT.containsMatchIn(t)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val app = APPS[sbn.packageName] ?: return
        if (isCall(sbn)) return
        val n = sbn.notification
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        val ex = n.extras
        val reply = n.actions?.firstOrNull { act -> act.remoteInputs?.any { it.allowFreeFormInput } == true }
        // Mesajlasma stili: her mesaj ayri (grup sohbetlerinde gonderen adi da var)
        val msgs = ex.getParcelableArray(Notification.EXTRA_MESSAGES)
        val conv = ex.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()
        if (msgs != null && msgs.isNotEmpty()) {
            val list = Notification.MessagingStyle.Message.getMessagesFromBundleArray(msgs)
            for (m in list.takeLast(5)) {
                val sender = m.senderPerson?.name?.toString() ?: ex.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: "?"
                val from = if (conv != null && conv != sender) "$sender ($conv)" else sender
                add(Msg(app, sbn.packageName, from, m.text?.toString().orEmpty(), m.timestamp, sbn.key, reply))
            }
            if (System.currentTimeMillis() - (list.lastOrNull()?.timestamp ?: 0) < 60_000)
                announce(app, list.last().senderPerson?.name?.toString() ?: conv ?: "biri")
            return
        }
        val title = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: return
        val text = ex.getCharSequence(Notification.EXTRA_TEXT)?.toString() ?: return
        if (Regex("^\\d+ (yeni )?mesaj|new messages", RegexOption.IGNORE_CASE).containsMatchIn(text)) return
        add(Msg(app, sbn.packageName, title, text, sbn.postTime, sbn.key, reply))
        announce(app, title)
    }
}
