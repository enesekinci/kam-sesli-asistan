package com.kam.asistan

import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.concurrent.thread

class MainActivity : Activity(), LiveSession.Listener {

    private lateinit var status: TextView
    private lateinit var log: TextView
    private lateinit var talk: Button
    private lateinit var scroll: ScrollView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Api.installCrashLogger(this)
        val pad = (16 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad * 2, pad, pad)
            setBackgroundColor(Color.parseColor("#0B1220"))
        }
        status = TextView(this).apply {
            textSize = 16f; setTextColor(Color.parseColor("#94A3B8")); gravity = Gravity.CENTER
        }
        talk = Button(this).apply {
            textSize = 26f
            setOnClickListener { if (VoiceService.active) VoiceService.stop(this@MainActivity) else startTalk() }
        }
        log = TextView(this).apply { textSize = 16f; setTextColor(Color.parseColor("#E0F2FE")) }
        scroll = ScrollView(this).apply { addView(log) }
        val sync = Button(this).apply {
            text = "Alarmlari esitle"
            setOnClickListener { AlarmSync.syncAsync(this@MainActivity) { m -> runOnUiThread { say("ℹ️ $m") } } }
        }
        val settings = Button(this).apply { text = "Ayarlar"; setOnClickListener { settingsDialog() } }
        val assist = Button(this).apply {
            text = "Asistan yap"
            setOnClickListener {
                val tries = listOf(Settings.ACTION_VOICE_INPUT_SETTINGS, Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)
                tries.firstOrNull { runCatching { startActivity(Intent(it)) }.isSuccess }
                say("ℹ️ 'Dijital asistan uygulamasi' -> KAM sec")
            }
        }
        val row = LinearLayout(this).apply { addView(sync); addView(settings); addView(assist) }
        val wakeBtn = Button(this)
        fun wakeLabel() { wakeBtn.text = if (WakeService.enabled(this)) "👂 ${WakeWord.PHRASE}: ACIK" else "👂 ${WakeWord.PHRASE}: KAPALI" }
        wakeLabel()
        wakeBtn.setOnClickListener {
            val on = !WakeService.enabled(this)
            if (on && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                askPermissions(); return@setOnClickListener
            }
            WakeService.setEnabled(this, on)
            wakeLabel()
            if (on) {
                say("ℹ️ ${WakeWord.PHRASE} acik. Telefon kilitliyken KAM sadece saat, hava ve alarm yapar.")
                val pm = getSystemService(android.os.PowerManager::class.java)
                if (!pm.isIgnoringBatteryOptimizations(packageName)) runCatching {
                    startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
                }
            }
        }

        root.addView(TextView(this).apply {
            text = "KAM"; textSize = 40f; setTextColor(Color.parseColor("#38BDF8")); gravity = Gravity.CENTER
        })
        root.addView(status)
        root.addView(talk, LinearLayout.LayoutParams(-1, (120 * resources.displayMetrics.density).toInt()))
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(wakeBtn, LinearLayout.LayoutParams(-1, -2))
        val modeBtn = Button(this)
        fun modeLabel() { modeBtn.text = if (Talk.live(this)) "🎧 Mod: CANLI (pahali, dogal ses)" else "💰 Mod: UCUZ (telefon sesi)" }
        modeLabel()
        modeBtn.setOnClickListener { Talk.setLive(this, !Talk.live(this)); modeLabel() }
        root.addView(modeBtn, LinearLayout.LayoutParams(-1, -2))
        val voiceBtn = Button(this)
        fun voiceLabel() { voiceBtn.text = if (SpeakerId.enrolled(this) != null) "🗣 Sesim tanitildi (yenile)" else "🗣 Sesimi tanit" }
        voiceLabel()
        voiceBtn.setOnClickListener { enrollVoice { runOnUiThread { voiceLabel() } } }
        voiceBtn.setOnLongClickListener {
            SpeakerId.clear(this); voiceLabel(); say("ℹ️ Ses kaydi silindi; kilitliyken yine kisitli mod."); true
        }
        root.addView(voiceBtn, LinearLayout.LayoutParams(-1, -2))
        root.addView(Button(this).apply {
            text = "🎙 Uyanma sozunu kaydet (KAM uyan)"
            setOnClickListener { recordWakeSamples() }
        }, LinearLayout.LayoutParams(-1, -2))
        root.addView(Button(this).apply {
            text = "⬆️ Guncelleme var mi? (${BuildConfig.VERSION_NAME})"
            setOnClickListener { Updater.check(this@MainActivity, force = true) { m -> runOnUiThread { say("ℹ️ $m") } } }
        }, LinearLayout.LayoutParams(-1, -2))
        val waBtn = Button(this).apply {
            text = if (KamAccessibility.enabled(this@MainActivity)) "✅ Ekran kontrolu + WhatsApp gonder: ACIK" else "💬 Ekran kontrolu + WhatsApp gonder: izin ver"
            setOnClickListener {
                say("ℹ️ Acilan listede 'KAM'i bul ve ac. 'Kisitlanmis ayar' derse: Ayarlar > Uygulamalar > KAM > sag ust ⋮ > " +
                    "'Kisitlanmis ayarlara izin ver', sonra tekrar dene.")
                runCatching { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
            }
        }
        root.addView(waBtn, LinearLayout.LayoutParams(-1, -2))
        root.addView(Button(this).apply {
            text = if (KamNotifications.enabled(this@MainActivity)) "✅ Gelen mesajlari okuma: ACIK" else "📨 Gelen mesajlari oku: izin ver"
            setOnClickListener {
                say("ℹ️ Listede KAM'i ac. Mesajlar sadece telefonda tutulur (24 saat), sunucuya gitmez.")
                runCatching { startActivity(Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS")) }
            }
        }, LinearLayout.LayoutParams(-1, -2))
        healthBtn = Button(this).apply {
            setOnClickListener {
                val ctx = this@MainActivity
                val avail = Health.available(ctx)
                val sdk = androidx.health.connect.client.HealthConnectClient.getSdkStatus(ctx)
                Api.log(ctx, "saglik dugmesi: sdk=$sdk")
                if (!avail) {
                    android.widget.Toast.makeText(ctx, "Health Connect hazir degil (durum $sdk)", android.widget.Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                // Android 14+: saglik izinleri normal calisma zamani izni gibi istenir
                val r = runCatching {
                    if (Build.VERSION.SDK_INT >= 34) requestPermissions(Health.PERMS.toTypedArray(), Health.REQ)
                    else startActivityForResult(Health.permissionIntent(ctx), Health.REQ)
                }
                Api.log(ctx, "saglik izin ekrani: " + (r.exceptionOrNull()?.toString() ?: "acildi"))
                if (r.isFailure) {
                    // Yedek: Health Connect'te KAM'in izin sayfasi / ana ekran
                    val alt = listOf(
                        Intent("android.health.connect.action.MANAGE_HEALTH_PERMISSIONS").putExtra(Intent.EXTRA_PACKAGE_NAME, packageName),
                        Intent("android.health.connect.action.HEALTH_HOME_SETTINGS"),
                        Intent("androidx.health.ACTION_HEALTH_CONNECT_SETTINGS"))
                    val ok = alt.any { i -> runCatching { startActivity(i) }.isSuccess }
                    android.widget.Toast.makeText(ctx, if (ok) "Health Connect'te KAM icin adim ve uyku iznini ac"
                        else "Health Connect acilamadi", android.widget.Toast.LENGTH_LONG).show()
                }
            }
        }
        root.addView(healthBtn, LinearLayout.LayoutParams(-1, -2)); healthLabel()
        val annBtn = Button(this)
        fun annLabel() { annBtn.text = if (getSharedPreferences("kam", MODE_PRIVATE).getBoolean("mesaj_haber", true))
            "🔔 Gelen mesaji sesli haber ver: ACIK (22-08 sessiz)" else "🔕 Gelen mesaji sesli haber ver: KAPALI" }
        annLabel()
        annBtn.setOnClickListener {
            val p = getSharedPreferences("kam", MODE_PRIVATE)
            p.edit().putBoolean("mesaj_haber", !p.getBoolean("mesaj_haber", true)).apply(); annLabel()
        }
        root.addView(annBtn, LinearLayout.LayoutParams(-1, -2))
        root.addView(row)
        setContentView(root)

        askPermissions()
        refreshButton()
        if (WakeService.enabled(this) && !WakeService.running) runCatching { WakeService.setEnabled(this, true) }
        thread {
            val ok = Api.health(this)
            runOnUiThread { status.text = if (ok) "Sunucu bagli ✓" else "Sunucuya ulasilamiyor ✗ (Tailscale acik mi?)" }
            if (ok) AlarmSync.syncAsync(this) { m -> runOnUiThread { say("ℹ️ $m") } }
        }
        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    /** Asistan tusu / "VOICE_COMMAND" ile acildiysa hemen dinlemeye basla. */
    private fun handleIntent(i: Intent?) {
        if (i?.action == Intent.ACTION_ASSIST || i?.action == Intent.ACTION_VOICE_COMMAND) {
            if (!VoiceService.active) startTalk()
        }
    }

    override fun onResume() {
        super.onResume()
        VoiceService.ui = this
        refreshButton()
        val app = applicationContext
        thread { if (Health.granted(app)) Api.health(app, Health.summary(app)) }
    }

    @Deprecated("plain Activity")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == Health.REQ) healthLabel()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == Health.REQ) healthLabel()
    }

    private var healthBtn: Button? = null
    private fun healthLabel() {
        val app = applicationContext
        thread {
            val t = when {
                !Health.available(app) -> "❤️ Saglik verisi: Health Connect yok"
                Health.granted(app) -> "✅ Saglik verisi (Mi Fitness → Health Connect): ACIK"
                else -> "❤️ Saglik verisi (adim, uyku): izin ver"
            }
            runOnUiThread { healthBtn?.text = t }
        }
    }

    override fun onPause() {
        super.onPause()
        VoiceService.ui = null
    }

    private fun startTalk() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            askPermissions(); return
        }
        VoiceService.start(this)
        talk.text = "■  Bitir"
    }

    private fun refreshButton() {
        talk.text = if (VoiceService.active) "■  Bitir" else "🎙  KAM ile konus"
    }

    private fun say(line: String) {
        log.append(line + "\n\n")
        scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
    }

    override fun onStatus(text: String) = runOnUiThread { status.text = text }
    override fun onUser(text: String) = runOnUiThread { say("🗣 $text") }
    override fun onKam(text: String) = runOnUiThread { say("🤖 $text") }
    override fun onEnded(reason: String) = runOnUiThread { status.text = reason; refreshButton() }

    /** 5 kez "Hey Jarvis" kaydi -> ses izi. Kayit sirasinda uyanma dinleyicisi mikrofonu birakir. */
    @android.annotation.SuppressLint("MissingPermission")
    private fun enrollVoice(done: () -> Unit) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) { askPermissions(); return }
        thread {
            VoiceService.active = true
            try {
                Thread.sleep(600)
                val embs = mutableListOf<FloatArray>()
                var tries = 0
                while (embs.size < 5 && tries++ < 9) {
                    runOnUiThread { say("🎙 Bip sesinden sonra normal sesinle \"${WakeWord.PHRASE}\" de (${embs.size + 1}/5)") }
                    Thread.sleep(900)
                    android.media.ToneGenerator(android.media.AudioManager.STREAM_MUSIC, 80)
                        .startTone(android.media.ToneGenerator.TONE_PROP_BEEP, 150)
                    Thread.sleep(200)
                    val buf = ShortArray(16000 * 5 / 2)
                    val rec = android.media.AudioRecord(android.media.MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000,
                        android.media.AudioFormat.CHANNEL_IN_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT, 16000 * 2)
                    rec.startRecording()
                    var got = 0
                    while (got < buf.size) { val n = rec.read(buf, got, buf.size - got); if (n <= 0) break; got += n }
                    rec.stop(); rec.release()
                    val t = SpeakerId.trim(buf)
                    if (t.size < 16000 * 4 / 10 || t.size > 16000 * 2) { runOnUiThread { say("⚠️ Duyamadim, tekrar.") }; continue }
                    embs += SpeakerId.embed(this, t)
                }
                if (embs.size < 5) { runOnUiThread { say("⚠️ Ses kaydi tamamlanamadi.") }; return@thread }
                var minSim = 1f
                for (i in embs.indices) for (j in i + 1 until embs.size) minSim = minOf(minSim, SpeakerId.cosine(embs[i], embs[j]))
                SpeakerId.save(this, embs)
                Api.log(this, "ses izi kaydedildi: kayitlar arasi en dusuk benzerlik ${"%.2f".format(minSim)}")
                runOnUiThread { say("✅ Sesin kaydedildi. Artik KAM sadece senin sesine cevap verecek; seni taninca kilitliyken de tam yetkili.") }
            } catch (e: Exception) {
                Api.log(this, "ses kaydi hatasi: $e")
                runOnUiThread { say("⚠️ Hata: ${e.message}") }
            } finally {
                VoiceService.active = false
                done()
            }
        }
    }

    /** Yeni uyanma modeli icin kullanicinin sesinden ornekler. Sadece telefonda saklanir; Mac kabloyla/adb ile alir. */
    @android.annotation.SuppressLint("MissingPermission")
    private fun recordWakeSamples() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) { askPermissions(); return }
        val dir = java.io.File(getExternalFilesDir(null), "uyanma").apply { mkdirs() }
        thread {
            VoiceService.active = true
            try {
                Thread.sleep(600)
                val tips = listOf("normal sesle", "yavasca", "hizlica", "biraz uzaktan (kol boyu)", "alcak sesle",
                    "yuksek sesle", "telefon masadayken")
                val total = 30
                var n = dir.listFiles { f -> f.name.startsWith("poz_") }?.size ?: 0
                while (n < total) {
                    val tip = tips[n % tips.size]
                    runOnUiThread { say("🎙 (${n + 1}/$total) Bip'ten sonra $tip: \"KAM uyan\"") }
                    Thread.sleep(1100)
                    beep()
                    val pcm = record(2500)
                    val peak = pcm.maxOf { kotlin.math.abs(it.toInt()) }
                    if (peak < 1500) { runOnUiThread { say("⚠️ Duyamadim, tekrar.") }; Thread.sleep(800); continue }
                    writeWav(java.io.File(dir, "poz_%02d.wav".format(n)), pcm)
                    n++
                }
                runOnUiThread { say("🗣 Son adim: bip'ten sonra 30 saniye normal konus (ne olursa: gununu anlat, say, sarki soyle). " +
                    "\"KAM uyan\" DEME.") }
                Thread.sleep(3500)
                beep()
                writeWav(java.io.File(dir, "neg_konusma.wav"), record(30_000))
                Api.log(this, "uyanma ornekleri kaydedildi: $total + 30 sn konusma")
                runOnUiThread { say("✅ Kayitlar tamam, tesekkurler. Mac'e haber ver: 'kaydettim'.") }
            } catch (e: Exception) {
                runOnUiThread { say("⚠️ Hata: ${e.message}") }
            } finally { VoiceService.active = false }
        }
    }

    private fun beep() {
        android.media.ToneGenerator(android.media.AudioManager.STREAM_MUSIC, 80).startTone(android.media.ToneGenerator.TONE_PROP_BEEP, 150)
        Thread.sleep(250)
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun record(ms: Int): ShortArray {
        val buf = ShortArray(16 * ms)
        val rec = android.media.AudioRecord(android.media.MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000,
            android.media.AudioFormat.CHANNEL_IN_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT, 32000)
        rec.startRecording()
        var got = 0
        while (got < buf.size) { val k = rec.read(buf, got, buf.size - got); if (k <= 0) break; got += k }
        rec.stop(); rec.release()
        return buf
    }

    private fun writeWav(f: java.io.File, pcm: ShortArray) {
        val bb = java.nio.ByteBuffer.allocate(44 + pcm.size * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        bb.put("RIFF".toByteArray()).putInt(36 + pcm.size * 2).put("WAVE".toByteArray()).put("fmt ".toByteArray())
            .putInt(16).putShort(1).putShort(1).putInt(16000).putInt(32000).putShort(2).putShort(16)
            .put("data".toByteArray()).putInt(pcm.size * 2)
        pcm.forEach { bb.putShort(it) }
        f.writeBytes(bb.array())
    }

    private fun askPermissions() {
        val need = mutableListOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.ACTIVITY_RECOGNITION,
            Manifest.permission.READ_CONTACTS, Manifest.permission.CALL_PHONE, Manifest.permission.SEND_SMS)
        if (Build.VERSION.SDK_INT >= 33) need += Manifest.permission.POST_NOTIFICATIONS
        val missing = need.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), 1)
        // Arka plandan (Hey Jarvis) arama/uygulama acabilmek icin "ustte gosterme" izni
        if (missing.isEmpty() && !Settings.canDrawOverlays(this)) {
            say("⚠️ KAM'in sesle arama yapip uygulama acabilmesi icin 'Diger uygulamalarin uzerinde goster' iznini ver.")
            runCatching {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            }
            return
        }
        // Android 14+: kilit ekraninda tam ekran alarm icin ayri izin
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 34 && !nm.canUseFullScreenIntent()) {
            say("⚠️ Alarmin kilit ekraninda tam ekran acilmasi icin izin ver (acilan ayarda KAM'i ac).")
            runCatching {
                startActivity(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:$packageName")))
            }
        }
    }

    private fun settingsDialog() {
        val prefs = getSharedPreferences("kam", Context.MODE_PRIVATE)
        val input = EditText(this).apply {
            setText(Api.baseUrl(this@MainActivity))
            hint = BuildConfig.KAM_URL
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("Sunucu adresi (Tailscale)")
            .setView(input)
            .setPositiveButton("Kaydet") { _, _ ->
                prefs.edit().putString("server_url", input.text.toString().trim()).apply()
                recreate()
            }
            .setNegativeButton("Vazgec", null)
            .show()
    }
}
