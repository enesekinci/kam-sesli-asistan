package com.kam.asistan

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.SystemClock
import android.provider.AlarmClock
import android.provider.ContactsContract
import android.telephony.SmsManager
import android.view.KeyEvent
import org.json.JSONArray
import org.json.JSONObject

/**
 * Telefonda calisan araclar (sunucuya gitmez). Bildirimleri token isterken sunucuya yollanir,
 * model cagirinca LiveSession bunlari burada calistirir.
 * Mesaj gonderme ve arama: model once kullanicidan sesli "evet" almali (onaylandi=true).
 */
object PhoneTools {

    private fun obj(vararg props: Pair<String, JSONObject>, required: List<String> = emptyList()) =
        JSONObject().put("type", "object").put("properties", JSONObject().apply { props.forEach { put(it.first, it.second) } })
            .apply { if (required.isNotEmpty()) put("required", JSONArray(required)) }

    private fun str(desc: String) = JSONObject().put("type", "string").put("description", desc)
    private fun int(desc: String) = JSONObject().put("type", "integer").put("description", desc)
    private fun bool(desc: String) = JSONObject().put("type", "boolean").put("description", desc)

    private fun decl(name: String, desc: String, params: JSONObject) =
        JSONObject().put("name", name).put("description", desc).put("parameters", params)

    /** Kilitliyken bile zararsiz olanlar. */
    val LOCKED_OK = setOf("zamanlayici_kur", "fener", "pil_durumu", "kilidi_acmayi_iste")

    val declarations: JSONArray get() = JSONArray(listOf(
        decl("rehberde_ara", "Telefon rehberinde kisi arar; isim ve numaralari dondurur. Arama/mesajdan once kullan.",
            obj("isim" to str("Aranacak isim (kismi olabilir)"), required = listOf("isim"))),
        decl("telefon_et", "Birini arar. Normal hat ya da WhatsApp sesli/goruntulu arama. Once kisiyi rehberde bul, " +
            "kime arayacagini soyle ve kullanici 'evet' derse onaylandi=true ile cagir.",
            obj("kisi" to str("Rehberdeki isim ya da numara"),
                "kanal" to str("hat | whatsapp | whatsapp_goruntulu"),
                "onaylandi" to bool("Kullanici sesli onay verdi mi"), required = listOf("kisi", "onaylandi"))),
        decl("gelen_mesajlari_oku", "Son 24 saatte gelen WhatsApp/SMS/Telegram mesajlarini okur (bildirimlerden). " +
            "'Kim yazdi', 'Ahmet ne yazmis', 'mesajlarimi oku' icin. Kisi verilirse sadece onunkiler.",
            obj("kisi" to str("Gonderen adi (bos = herkes)"), "adet" to int("Kac mesaj (varsayilan 10)"))),
        decl("mesaja_cevap_ver", "Gelen bir mesaja, bildirimin 'Yanitla' ozelligiyle cevap yazar (uygulama acilmaz). " +
            "ONCE kime ne yazacagini oku, 'evet' derse onaylandi=true ile cagir.",
            obj("kisi" to str("Mesaji gonderen"), "metin" to str("Cevap"), "onaylandi" to bool("Kullanici onayladi mi"),
                required = listOf("kisi", "metin", "onaylandi"))),
        decl("mesaj_gonder", "SMS ya da WhatsApp mesaji gonderir. ONCE metni ve kisiyi kullaniciya " +
            "oku, 'evet' derse onaylandi=true ile cagir. (Gelen bir mesaja cevapsa mesaja_cevap_ver daha iyi.)",
            obj("kisi" to str("Rehberdeki isim ya da numara"), "metin" to str("Mesaj"),
                "kanal" to str("sms | whatsapp"), "onaylandi" to bool("Kullanici onayladi mi"),
                required = listOf("kisi", "metin", "kanal", "onaylandi"))),
        decl("uygulama_ac", "Telefondaki bir uygulamayi adiyla acar (ornek: Instagram, Ayarlar, Kamera, Spotify).",
            obj("ad" to str("Uygulama adi"), required = listOf("ad"))),
        decl("ekrani_oku", "Telefon ekraninda su an acik olan uygulamadaki yazilari ve dugmeleri okur. Kullanici " +
            "'ekranda ne var', 'son mesaji oku (Instagram vb.)', 'bu sayfada ne yaziyor' derse; ya da bir uygulamada " +
            "islem yapmadan once nerede oldugunu gormek icin.", obj()),
        decl("ekranda_tikla", "Ekrandaki bir dugmeye/yaziya yazisina gore basar (once ekrani_oku ile bak). Gonder, sil, " +
            "ode, satin al, paylas gibi geri alinamaz dugmeler icin ONCE kullaniciya sor, evet derse onaylandi=true.",
            obj("yazi" to str("Dugmenin uzerindeki yazi ya da aciklamasi"), "onaylandi" to bool("Tehlikeli dugmede sesli onay"),
                required = listOf("yazi"))),
        decl("ekrana_yaz", "Ekrandaki yazi alanina (arama kutusu, mesaj kutusu) metin yazar; gondermez.",
            obj("metin" to str("Yazilacak metin"), required = listOf("metin"))),
        decl("ekranda_gezin", "Ekranda gezinme: geri, ana_ekran, son_uygulamalar, asagi (kaydir), yukari (kaydir).",
            obj("islem" to str("geri | ana_ekran | son_uygulamalar | asagi | yukari"), required = listOf("islem"))),
        decl("saglik_durumu", "Saat/bileklik verisi (Mi Fitness vb., Health Connect uzerinden): bugunku ve dunku adim, " +
            "dun geceki uyku (yatis, kalkis, sure, derin uyku).", obj()),
        decl("youtube_ac", "YouTube'da arama yapar ya da bir sey acar (ornek: 'koyun kirkimi videosu').",
            obj("arama" to str("Aranacak sey"), required = listOf("arama"))),
        decl("telefon_alarmi_kur", "Telefonun kendi Saat uygulamasina alarm kurar.",
            obj("saat" to int("0-23"), "dakika" to int("0-59"), "etiket" to str("Alarm adi"),
                "gunler" to str("Tekrar gunleri, virgulle: pzt,sal,car,per,cum,cmt,paz (bos=bir kez)"),
                required = listOf("saat", "dakika"))),
        decl("telefon_alarmlarini_goster", "Telefonun Saat uygulamasindaki alarm listesini ekranda acar.", obj()),
        decl("telefon_alarmini_kapat", "Telefonun Saat uygulamasinda calan ya da siradaki alarmi kapatir.",
            obj("etiket" to str("Belirli alarmin adi (bos=hepsi/siradaki)"))),
        decl("zamanlayici_kur", "Geri sayim zamanlayicisi kurar.",
            obj("saniye" to int("Sure saniye"), "etiket" to str("Ad"), required = listOf("saniye"))),
        decl("fener", "El fenerini acar/kapatir.", obj("acik" to bool("true=ac"), required = listOf("acik"))),
        decl("ses_seviyesi", "Ses seviyesini ayarlar (yuzde).",
            obj("yuzde" to int("0-100"), "tur" to str("medya | zil | alarm"), required = listOf("yuzde"))),
        decl("muzik", "Calan muzik/medyayi kontrol eder.",
            obj("komut" to str("oynat | durdur | sonraki | onceki"), required = listOf("komut"))),
        decl("yol_tarifi", "Google Haritalar'da navigasyonu baslatir.",
            obj("hedef" to str("Adres ya da yer adi"), required = listOf("hedef"))),
        decl("web_sayfasi_ac", "Tarayicida bir adres ya da Google aramasi acar (kullanici ekranda gormek isterse).",
            obj("adres_veya_arama" to str("URL ya da arama metni"), required = listOf("adres_veya_arama"))),
        decl("pil_durumu", "Telefonun pil yuzdesi ve sarj durumu.", obj()),
        decl("kilidi_acmayi_iste", "SADECE telefon kilitliyken: kullanici kilitliyken yapilamayan bir sey isterse " +
            "(Claude, Mac, arama, mesaj, takvim, not...) bunu cagir; ekranda kilit acma istegi cikar. Kullanici " +
            "parmak izi/yuzle acinca konusma tam yetkiyle ayni istekten devam eder.", obj()),
    ))

    val names: Set<String> by lazy {
        (0 until declarations.length()).map { declarations.getJSONObject(it).getString("name") }.toSet()
    }

    fun run(ctx: Context, name: String, a: JSONObject): JSONObject = try {
        when (name) {
            "rehberde_ara" -> contacts(ctx, a.getString("isim"))
            "telefon_et" -> call(ctx, a)
            "mesaj_gonder" -> message(ctx, a)
            "uygulama_ac" -> openApp(ctx, a.getString("ad"))
            "saglik_durumu" -> Health.summary(ctx).also { Api.health(ctx, it) }
            "ekrani_oku" -> KamAccessibility.readScreen()
            "ekranda_tikla" -> KamAccessibility.click(a.getString("yazi"), a.optBoolean("onaylandi"))
            "ekrana_yaz" -> KamAccessibility.type(a.getString("metin"))
            "ekranda_gezin" -> KamAccessibility.nav(a.getString("islem"))
            "youtube_ac" -> launch(ctx, Intent(Intent.ACTION_VIEW,
                Uri.parse("https://www.youtube.com/results?search_query=" + Uri.encode(a.getString("arama")))), "YouTube acildi")
            "telefon_alarmi_kur" -> setAlarm(ctx, a)
            "telefon_alarmlarini_goster" -> launch(ctx, Intent(AlarmClock.ACTION_SHOW_ALARMS), "Alarmlar acildi")
            "telefon_alarmini_kapat" -> dismissAlarm(ctx, a.optString("etiket"))
            "zamanlayici_kur" -> launch(ctx, Intent(AlarmClock.ACTION_SET_TIMER)
                .putExtra(AlarmClock.EXTRA_LENGTH, a.getInt("saniye"))
                .putExtra(AlarmClock.EXTRA_MESSAGE, a.optString("etiket", "KAM"))
                .putExtra(AlarmClock.EXTRA_SKIP_UI, true), "Zamanlayici kuruldu: ${a.getInt("saniye")} sn")
            "fener" -> torch(ctx, a.getBoolean("acik"))
            "ses_seviyesi" -> volume(ctx, a.getInt("yuzde"), a.optString("tur", "medya"))
            "muzik" -> media(ctx, a.getString("komut"))
            "yol_tarifi" -> launch(ctx, Intent(Intent.ACTION_VIEW,
                Uri.parse("google.navigation:q=" + Uri.encode(a.getString("hedef")))), "Navigasyon baslatildi")
            "web_sayfasi_ac" -> {
                val q = a.getString("adres_veya_arama").trim()
                val url = if (Regex("^(https?://)?[\\w-]+(\\.[\\w-]+)+(/\\S*)?$").matches(q))
                    (if (q.startsWith("http")) q else "https://$q") else "https://www.google.com/search?q=" + Uri.encode(q)
                launch(ctx, Intent(Intent.ACTION_VIEW, Uri.parse(url)), "Acildi")
            }
            "kilidi_acmayi_iste" -> {
                launch(ctx, Intent(ctx, UnlockActivity::class.java), "")
                ok("Ekranda kilit acma istegi cikti. Kullaniciya kisaca 'kilidi acin efendim, acinca hemen yapiyorum' de.")
            }
            "gelen_mesajlari_oku" -> KamNotifications.read(ctx, a)
            "mesaja_cevap_ver" -> KamNotifications.reply(ctx, a)
            "pil_durumu" -> {
                val bm = ctx.getSystemService(BatteryManager::class.java)
                ok("Pil %${bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)}" +
                    if (bm.isCharging) ", sarj oluyor" else "")
            }
            else -> err("bilinmeyen arac")
        }
    } catch (e: SecurityException) {
        err("izin yok: ${e.message}. Kullaniciya KAM uygulamasini acip izin vermesini soyle.")
    } catch (e: Exception) {
        err("${e.javaClass.simpleName}: ${e.message}")
    }

    private fun ok(m: String) = JSONObject().put("sonuc", m)
    private fun err(m: String) = JSONObject().put("hata", m)

    /** Arka plandan ekran acmak icin "diger uygulamalarin uzerinde goster" izni gerekir. */
    private fun launch(ctx: Context, i: Intent, msg: String): JSONObject {
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ctx.startActivity(i)
        return ok(msg)
    }

    // ------------------------------------------------------------ rehber
    private data class Contact(val id: Long, val name: String, val numbers: List<String>)

    @SuppressLint("Range")
    private fun findContacts(ctx: Context, q: String): List<Contact> {
        if (ctx.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED)
            throw SecurityException("rehber")
        val out = linkedMapOf<Long, Contact>()
        ctx.contentResolver.query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER),
            "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?", arrayOf("%$q%"), null)?.use { c ->
            while (c.moveToNext() && out.size < 8) {
                val id = c.getLong(0)
                val num = c.getString(2).replace(" ", "")
                val cur = out[id]
                out[id] = if (cur == null) Contact(id, c.getString(1), listOf(num))
                else cur.copy(numbers = (cur.numbers + num).distinctBy { it.takeLast(10) })
            }
        }
        return out.values.toList()
    }

    private fun contacts(ctx: Context, q: String): JSONObject {
        val list = findContacts(ctx, q)
        if (list.isEmpty()) return ok("Rehberde '$q' bulunamadi")
        return JSONObject().put("kisiler", JSONArray(list.map {
            JSONObject().put("isim", it.name).put("numaralar", JSONArray(it.numbers))
        }))
    }

    /** "kisi" numara mi isim mi; tek eslesme yoksa modele secenekleri dondur. */
    private fun resolve(ctx: Context, who: String): Pair<Contact?, JSONObject?> {
        val digits = who.filter { it.isDigit() || it == '+' }
        if (digits.length >= 7 && digits.length >= who.count { !it.isWhitespace() } - 2)
            return Contact(-1, who, listOf(digits)) to null
        val list = findContacts(ctx, who)
        val exact = list.filter { it.name.equals(who, true) }
        return when {
            exact.size == 1 -> exact[0] to null
            list.size == 1 -> list[0] to null
            list.isEmpty() -> null to err("Rehberde '$who' yok")
            else -> null to JSONObject().put("birden_fazla", JSONArray(list.map { it.name }))
                .put("not", "Kullaniciya hangisi oldugunu sor")
        }
    }

    private fun intl(n: String): String {
        var d = n.filter { it.isDigit() }
        if (d.startsWith("00")) d = d.drop(2)
        else if (d.startsWith("0")) d = "90" + d.drop(1)
        else if (d.length == 10) d = "90$d"
        return d
    }

    // ------------------------------------------------------------ arama / mesaj
    private fun call(ctx: Context, a: JSONObject): JSONObject {
        if (!a.optBoolean("onaylandi")) return err("Once kullaniciya kimi arayacagini soyle ve onay al")
        val (c, problem) = resolve(ctx, a.getString("kisi"))
        if (c == null) return problem!!
        return when (a.optString("kanal", "hat")) {
            "whatsapp", "whatsapp_goruntulu" -> whatsappCall(ctx, c, a.getString("kanal") == "whatsapp_goruntulu")
            else -> {
                if (ctx.checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED)
                    throw SecurityException("arama")
                launch(ctx, Intent(Intent.ACTION_CALL, Uri.parse("tel:" + c.numbers[0])), "${c.name} aranıyor")
            }
        }
    }

    @SuppressLint("Range")
    private fun whatsappCall(ctx: Context, c: Contact, video: Boolean): JSONObject {
        val mime = if (video) "vnd.android.cursor.item/vnd.com.whatsapp.video.call"
        else "vnd.android.cursor.item/vnd.com.whatsapp.voip.call"
        var dataId: Long? = null
        ctx.contentResolver.query(ContactsContract.Data.CONTENT_URI, arrayOf(ContactsContract.Data._ID),
            "${ContactsContract.Data.MIMETYPE}=? AND ${ContactsContract.Data.CONTACT_ID}=?",
            arrayOf(mime, c.id.toString()), null)?.use { if (it.moveToFirst()) dataId = it.getLong(0) }
        val id = dataId ?: return err("${c.name} icin WhatsApp arama kaydi yok (kisi WhatsApp kullanmiyor olabilir)")
        val i = Intent(Intent.ACTION_VIEW).setDataAndType(
            Uri.parse("content://com.android.contacts/data/$id"), mime).setPackage("com.whatsapp")
        return launch(ctx, i, "${c.name} WhatsApp'tan aranıyor")
    }

    private fun message(ctx: Context, a: JSONObject): JSONObject {
        if (!a.optBoolean("onaylandi")) return err("Once mesaji ve kisiyi kullaniciya oku, onay al")
        val (c, problem) = resolve(ctx, a.getString("kisi"))
        if (c == null) return problem!!
        val text = a.getString("metin")
        return if (a.optString("kanal") == "whatsapp") {
            val i = Intent(Intent.ACTION_VIEW, Uri.parse(
                "https://api.whatsapp.com/send?phone=${intl(c.numbers[0])}&text=${Uri.encode(text)}"))
                .setPackage("com.whatsapp")
            val auto = KamAccessibility.enabled(ctx)
            if (auto) KamAccessibility.armSend(ctx, text)
            val locked = ctx.getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked
            launch(ctx, i, when {
                auto && locked -> "WhatsApp mesaji hazir; telefonun kilidi acilinca otomatik gonderilecek (60 sn icinde)"
                auto -> "WhatsApp'tan ${c.name} kisisine mesaj gonderiliyor"
                else -> "WhatsApp'ta mesaj yazili acildi ama otomatik gonderme kapali: kullanici gonder tusuna bassin " +
                    "ya da KAM uygulamasinda 'WhatsApp otomatik gonder' iznini acsin"
            })
        } else {
            if (ctx.checkSelfPermission(Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED)
                throw SecurityException("sms")
            val sms = ctx.getSystemService(SmsManager::class.java)
            sms.sendMultipartTextMessage(c.numbers[0], null, sms.divideMessage(text), null, null)
            ok("SMS gonderildi: ${c.name}")
        }
    }

    // ------------------------------------------------------------ uygulamalar
    private fun norm(s: String) = s.lowercase()
        .replace('ı', 'i').replace('ş', 's').replace('ğ', 'g').replace('ü', 'u').replace('ö', 'o').replace('ç', 'c')
        .filter { it.isLetterOrDigit() }

    private fun openApp(ctx: Context, name: String): JSONObject {
        val pm = ctx.packageManager
        val apps = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        val q = norm(name)
        val hit = apps.firstOrNull { norm(it.loadLabel(pm).toString()) == q }
            ?: apps.firstOrNull { norm(it.loadLabel(pm).toString()).startsWith(q) }
            ?: apps.firstOrNull { norm(it.loadLabel(pm).toString()).contains(q) }
            ?: return err("'$name' adinda uygulama yok")
        val i = pm.getLaunchIntentForPackage(hit.activityInfo.packageName) ?: return err("acilamadi")
        return launch(ctx, i, "${hit.loadLabel(pm)} acildi")
    }

    // ------------------------------------------------------------ alarm / saat
    private val DAYS = mapOf("paz" to java.util.Calendar.SUNDAY, "pzt" to java.util.Calendar.MONDAY,
        "sal" to java.util.Calendar.TUESDAY, "car" to java.util.Calendar.WEDNESDAY,
        "per" to java.util.Calendar.THURSDAY, "cum" to java.util.Calendar.FRIDAY, "cmt" to java.util.Calendar.SATURDAY)

    private fun setAlarm(ctx: Context, a: JSONObject): JSONObject {
        val i = Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, a.getInt("saat"))
            .putExtra(AlarmClock.EXTRA_MINUTES, a.getInt("dakika"))
            .putExtra(AlarmClock.EXTRA_MESSAGE, a.optString("etiket", "KAM"))
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        val days = a.optString("gunler").split(",").mapNotNull { DAYS[norm(it).take(3)] }
        if (days.isNotEmpty()) i.putExtra(AlarmClock.EXTRA_DAYS, ArrayList(days))
        return launch(ctx, i, "Telefon alarmi kuruldu %02d:%02d".format(a.getInt("saat"), a.getInt("dakika")))
    }

    private fun dismissAlarm(ctx: Context, label: String): JSONObject {
        val i = Intent(AlarmClock.ACTION_DISMISS_ALARM)
        if (label.isNotBlank()) {
            i.putExtra(AlarmClock.EXTRA_ALARM_SEARCH_MODE, AlarmClock.ALARM_SEARCH_MODE_LABEL)
            i.putExtra(AlarmClock.EXTRA_MESSAGE, label)
        } else {
            i.putExtra(AlarmClock.EXTRA_ALARM_SEARCH_MODE, AlarmClock.ALARM_SEARCH_MODE_NEXT)
        }
        return launch(ctx, i, "Alarm kapatma istegi gonderildi")
    }

    // ------------------------------------------------------------ donanim
    private fun torch(ctx: Context, on: Boolean): JSONObject {
        val cm = ctx.getSystemService(CameraManager::class.java)
        val id = cm.cameraIdList.firstOrNull {
            cm.getCameraCharacteristics(it).get(android.hardware.camera2.CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        } ?: return err("fener yok")
        cm.setTorchMode(id, on)
        return ok(if (on) "Fener acik" else "Fener kapali")
    }

    private fun volume(ctx: Context, pct: Int, kind: String): JSONObject {
        val am = ctx.getSystemService(AudioManager::class.java)
        val stream = when (kind) {
            "zil" -> AudioManager.STREAM_RING
            "alarm" -> AudioManager.STREAM_ALARM
            else -> AudioManager.STREAM_MUSIC
        }
        val max = am.getStreamMaxVolume(stream)
        am.setStreamVolume(stream, (max * pct.coerceIn(0, 100) / 100f).toInt(), 0)
        return ok("$kind sesi %$pct")
    }

    private fun media(ctx: Context, cmd: String): JSONObject {
        val code = when (cmd) {
            "durdur" -> KeyEvent.KEYCODE_MEDIA_PAUSE
            "sonraki" -> KeyEvent.KEYCODE_MEDIA_NEXT
            "onceki" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            else -> KeyEvent.KEYCODE_MEDIA_PLAY
        }
        val am = ctx.getSystemService(AudioManager::class.java)
        val t = SystemClock.uptimeMillis()
        am.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0))
        am.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_UP, code, 0))
        return ok("Muzik: $cmd")
    }
}
