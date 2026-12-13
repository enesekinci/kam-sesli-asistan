package com.kam.asistan

import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.ToneGenerator
import android.os.IBinder
import android.os.PowerManager
import kotlin.math.sqrt

/**
 * "Hey Jarvis" ile uyanma. Mikrofon surekli acik ama ses telefondan cikmaz; kelime telefonda aranir.
 * Pil icin: sessizken model calismaz (enerji kapisi); ses gelince son 2 sn'lik tampon da islenir.
 * Kelime duyulunca ayni servis icinde Gemini Live konusmasi acilir; telefon kilitliyse kisitli mod.
 */
class WakeService : Service(), LiveSession.Listener {

    companion object {
        private const val CH = "kam_wake"
        private const val THRESHOLD = 0.35f  // ses izi kontrolu baskalarini zaten eliyor
        @Volatile var running = false
        @Volatile var instance: WakeService? = null
        /** Telefonda olusan sesli uyarilar (gelen mesaj vb.); dinleme dongusu bosken soylenir. */
        val localAlerts = java.util.concurrent.ConcurrentLinkedQueue<String>()

        fun enabled(ctx: Context) = ctx.getSharedPreferences("kam", MODE_PRIVATE).getBoolean("wake_on", false)
        fun setEnabled(ctx: Context, on: Boolean) {
            ctx.getSharedPreferences("kam", MODE_PRIVATE).edit().putBoolean("wake_on", on).apply()
            if (on) ctx.startForegroundService(Intent(ctx, WakeService::class.java))
            else ctx.stopService(Intent(ctx, WakeService::class.java))
        }
    }

    @Volatile private var alive = false
    @Volatile private var current: Talk? = null
    @Volatile private var unlockedResume = false
    @Volatile private var lastUser = ""

    /** UnlockActivity: kullanici kilidi acti -> kilitli oturumu kapat, tam yetkiyle yeniden baslat. */
    fun onUnlocked() {
        val s = current ?: return
        unlockedResume = true
        s.stop("Kilit acildi")
    }
    @Volatile private var talking = false
    @Volatile private var lastTalkAt = 0L
    private var thread: Thread? = null
    private var wake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Api.installCrashLogger(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "stop") { setEnabled(this, false); return START_NOT_STICKY }
        startForeground(3, notification("${WakeWord.PHRASE} de, dinliyorum"), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        if (!alive) {
            alive = true; running = true; instance = this
            wake = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "kam:wake").apply { acquire() }
            thread = Thread({ loop() }, "kam-wake").also { it.start() }
            Movement.start(this)
        }
        return START_STICKY
    }

    override fun onDestroy() {
        alive = false; running = false; instance = null
        thread?.interrupt()
        Movement.stop()
        runCatching { wake?.release() }
        super.onDestroy()
    }

    @SuppressLint("MissingPermission")
    private fun open(): AudioRecord {
        val min = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        return AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT, maxOf(min, WakeWord.CHUNK * 2 * 4)).also { it.startRecording() }
    }

    private fun loop() {
        val det = try { WakeWord(this) } catch (e: Throwable) {
            Api.log(this, "uyanma modeli yuklenemedi: $e"); stopSelf(); return
        }
        Api.log(this, "uyanma dinleyici basladi")
        var rec: AudioRecord? = null
        val chunk = ShortArray(WakeWord.CHUNK)
        val ring = ArrayDeque<ShortArray>()
        var active = false; var quiet = 0; var floor = 100.0
        var best = 0f; var bestAt = System.currentTimeMillis()
        var segPeak = 0f; var segRms = 0.0; var segN = 0; var lastLog = 0L
        var lastPoll = 0L
        var hbAt = System.currentTimeMillis(); var hbRms = 0.0; var hbChunks = 0; var hbErr = 0; var hbLastErr = 0
        val pm = getSystemService(PowerManager::class.java)
        try {
            while (alive) {
                // Elle konusma (VoiceService) ya da kendi konusmamiz suruyorsa mikrofonu birak
                if (talking || VoiceService.active) {
                    lastTalkAt = System.currentTimeMillis()
                    rec?.let { runCatching { it.stop(); it.release() } }; rec = null
                    Thread.sleep(300); continue
                }
                if (rec == null) {
                    val r = runCatching { open() }
                    rec = r.getOrNull()
                    if (rec == null) { Api.log(this, "mikrofon acilamadi: ${r.exceptionOrNull()}"); Thread.sleep(5000); continue }
                    Api.log(this, "mikrofon acildi durum=${rec.recordingState}")
                    det.reset(); ring.clear(); active = false
                }
                var got = 0
                while (got < chunk.size) {
                    val n = rec.read(chunk, got, chunk.size - got)
                    if (n <= 0) { hbErr++; hbLastErr = n; Thread.sleep(20); break }
                    got += n
                }
                if (got < chunk.size) continue

                var sum = 0.0
                for (v in chunk) sum += v.toDouble() * v
                val rms = sqrt(sum / chunk.size)
                val loud = rms > maxOf(300.0, floor * 3)
                // Teshis nabzi: ekran kapaliyken dakikada bir (mikrofon gercekten ses veriyor mu?)
                hbChunks++; if (rms > hbRms) hbRms = rms
                val hbNow = System.currentTimeMillis()
                if (hbNow - hbAt > 60_000) {
                    if (!pm.isInteractive) Api.log(this, "nabiz (ekran kapali): ${hbChunks} parca, tepe rms ${hbRms.toInt()}, " +
                        "taban ${floor.toInt()}, okuma hatasi $hbErr (son $hbLastErr), kayit durum ${rec.recordingState}, " +
                        "sessizlestirildi=${runCatching { rec.activeRecordingConfiguration?.isClientSilenced }.getOrNull()}")
                    hbAt = hbNow; hbRms = 0.0; hbChunks = 0; hbErr = 0
                }
                if (!loud) floor = 0.95 * floor + 0.05 * rms
                ring.addLast(chunk.copyOf()); if (ring.size > 25) ring.removeFirst()

                var score = 0f
                if (!active && loud) {
                    active = true; quiet = 0; det.reset()
                    for (c in ring) score = maxOf(score, det.step(c))
                } else if (active) {
                    score = det.step(chunk)
                    quiet = if (loud) 0 else quiet + 1
                    if (quiet > 19) {
                        active = false
                        // Teshis: her ses parcasi icin en yuksek skor (en fazla 10 sn'de bir)
                        val now = System.currentTimeMillis()
                        if (now - lastLog > 10_000) {
                            lastLog = now
                            Api.log(this, "ses parcasi: ${segN * 80} ms, tepe skor ${"%.2f".format(segPeak)}, " +
                                "tepe rms ${segRms.toInt()}, taban ${floor.toInt()}")
                        }
                        segPeak = 0f; segRms = 0.0; segN = 0
                    }
                }
                if (active) { segN++; if (score > segPeak) segPeak = score; if (rms > segRms) segRms = rms }
                if (score > best) best = score
                if (System.currentTimeMillis() - bestAt > 10 * 60_000) {
                    Api.log(this, "uyanma: son 10 dk en yuksek skor ${"%.2f".format(best)}")
                    best = 0f; bestAt = System.currentTimeMillis()
                }
                // 30 sn'de bir sunucuya: soylenecek uyari var mi (Claude Code, hatirlatici)
                // Konusma bittikten sonra 30 sn bekle: sohbetin hemen ardindan (ya da arasina) uyari girmesin
                if (!active && System.currentTimeMillis() - lastTalkAt > 30_000 &&
                    getSystemService(AudioManager::class.java).mode == AudioManager.MODE_NORMAL &&
                    (localAlerts.isNotEmpty() || System.currentTimeMillis() - lastPoll > 30_000)) {
                    lastPoll = System.currentTimeMillis()
                    Updater.check(this)
                    val say = pollAnnouncements()
                    if (say != null) {
                        rec.stop(); rec.release(); rec = null
                        speak(say)
                        continue
                    }
                }
                if (score >= THRESHOLD) {
                    rec.stop(); rec.release(); rec = null
                    val audio = ShortArray(ring.size * WakeWord.CHUNK)
                    ring.forEachIndexed { i, c -> System.arraycopy(c, 0, audio, i * WakeWord.CHUNK, WakeWord.CHUNK) }
                    onWake(score, audio)
                }
            }
        } catch (_: InterruptedException) {
        } finally {
            rec?.let { runCatching { it.stop(); it.release() } }
            det.close()
        }
    }

    /** Yeni duyurulari al. Gece (00-08) sadece zorunlu olanlar; 15 dk'dan eski olanlar atlanir. */
    private fun pollAnnouncements(): String? {
        val prefs = getSharedPreferences("kam", MODE_PRIVATE)
        val now = System.currentTimeMillis() / 1000.0
        val since = prefs.getString("ev_since", null)?.toDoubleOrNull() ?: now
        val list = runCatching { Api.events(this, since) }.getOrNull()
            ?: return generateSequence { localAlerts.poll() }.toList().takeIf { it.isNotEmpty() }?.joinToString("\n- ", prefix = "- ")
        var cursor = since
        val parts = mutableListOf<String>()
        val hour = java.time.LocalTime.now().hour
        for (i in 0 until list.length()) {
            val e = list.getJSONObject(i)
            val t = e.optDouble("t", 0.0)
            if (t > cursor) cursor = t
            val tur = e.optString("tur")
            if (tur == "alarm") continue            // alarmi AlarmService caliyor
            if (now - t > 15 * 60) continue
            if (hour < 8) continue                  // sessiz saatler
            if (tur != "hatirlatici" && System.currentTimeMillis() - prefs.getLong("kapat_at", 0) < 10 * 60_000) continue  // "Kapat" dendi
            val m = e.optString("metin")
            parts += if (tur == "hatirlatici") "Hatirlatici: $m" else m
        }
        prefs.edit().putString("ev_since", cursor.toString()).apply()
        while (true) parts += localAlerts.poll() ?: break
        return parts.takeIf { it.isNotEmpty() }?.joinToString("\n- ", prefix = "- ")
    }

    private fun speak(text: String) {
        val locked = getSystemService(KeyguardManager::class.java).isKeyguardLocked
        Api.log(this, "sesli uyari (${text.length} harf) kilitli=$locked")
        beep(); beep()
        talking = true
        VoiceService.active = true
        update("Uyari soyleniyor")
        val opening = "[OTOMATIK UYARI - kullanici bir sey sormadi, sen basliyorsun. Asagidakileri kisaca, " +
            "dogal bir dille soyle; gerekirse ne yapmak istedigini sor]\n$text"
        converse(opening, locked)
    }

    /** Konusma; kilitliyken kullanici kilidi acarsa ayni istekle tam yetkili yeni oturuma gecer. */
    private fun converse(firstOpening: String?, firstLocked: Boolean) {
        var opening = firstOpening
        var locked = firstLocked
        while (alive) {
            talking = true
            VoiceService.active = true
            unlockedResume = false
            lastUser = ""
            update(if (locked) "Konusuyor (kilitli mod)" else "Konusuyor")
            current = Talk.create(this, opening, this, locked).also { it.start() }
            while (talking && alive) Thread.sleep(200)
            current = null
            if (!unlockedResume) break
            Api.log(this, "kilit acildi, tam yetkiyle devam")
            opening = "[OTOMATIK: Kullanici az once telefonun kilidini acti. Kilitliyken sunu istemisti: \"$lastUser\". " +
                "Simdi tam yetkin var; bu istegi hemen yerine getir, tekrar sorma.]"
            locked = false
        }
        VoiceService.active = false
        update("${WakeWord.PHRASE} de, dinliyorum")
    }

    private fun beep() = runCatching {
        ToneGenerator(AudioManager.STREAM_MUSIC, 80).apply {
            startTone(ToneGenerator.TONE_PROP_ACK, 150); Thread.sleep(190); release()
        }
    }

    private fun onWake(score: Float, audio: ShortArray) {
        val keyguard = getSystemService(KeyguardManager::class.java).isKeyguardLocked
        // Ses izi kayitliysa: sadece sahibinin sesine cevap ver; tanirsa kilit kisiti yok
        val voice = runCatching { SpeakerId.score(this, audio) }.onFailure { Api.log(this, "ses izi hatasi: $it") }.getOrNull()
        if (voice != null && voice < SpeakerId.THRESHOLD) {
            Api.log(this, "uyanma reddedildi: ses tanimadi (benzerlik ${"%.2f".format(voice)}, kelime ${"%.2f".format(score)})")
            return
        }
        val locked = keyguard && voice == null
        Api.log(this, "uyandim: skor ${"%.2f".format(score)} ses ${voice?.let { "%.2f".format(it) } ?: "kayitsiz"} " +
            "ekran kilidi=$keyguard kisitli=$locked")
        runCatching {
            ToneGenerator(AudioManager.STREAM_MUSIC, 80).apply {
                startTone(ToneGenerator.TONE_PROP_ACK, 180); Thread.sleep(220); release()
            }
        }
        converse(null, locked)
    }

    override fun onStatus(text: String) { VoiceService.ui?.onStatus(text) }
    override fun onUser(text: String) { lastUser = text; VoiceService.ui?.onUser(text) }
    override fun onKam(text: String) { VoiceService.ui?.onKam(text) }
    override fun onEnded(reason: String) {
        VoiceService.ui?.onEnded(reason)
        AlarmSync.syncAsync(this)
        talking = false
    }

    private fun update(text: String) =
        getSystemService(NotificationManager::class.java).notify(3, notification(text))

    private fun notification(text: String): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH, "KAM uyanma kelimesi", NotificationManager.IMPORTANCE_MIN))
        val stop = PendingIntent.getService(this, 4, Intent(this, WakeService::class.java).setAction("stop"),
            PendingIntent.FLAG_IMMUTABLE)
        val open = PendingIntent.getActivity(this, 5, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CH)
            .setSmallIcon(R.drawable.ic_kam)
            .setContentTitle("KAM")
            .setContentText(text)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Kapat", stop).build())
            .setOngoing(true)
            .build()
    }
}
