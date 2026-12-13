package com.kam.asistan

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Ucuz ses modu: telefonun Google ses tanimasi (ucretsiz) -> sunucuda metin modeli (cok ucuz) ->
 * telefonun Turkce sesi (ucretsiz). Canli moddaki araclarin hepsi ayni.
 */
class CheapSession(
    private val ctx: Context,
    private val opening: String?,
    private val listener: LiveSession.Listener,
    private val locked: Boolean = false,
) : Talk {

    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private val running = AtomicBoolean(false)
    private val sid = UUID.randomUUID().toString()
    private var tts: TextToSpeech? = null
    private var rec: SpeechRecognizer? = null
    // Cihaz ici tanima bu telefonda Turkce icin 11 (baglanti koptu) veriyor: bir kez gorunce kalici olarak Google'a gec
    private val prefs = ctx.getSharedPreferences("kam", android.content.Context.MODE_PRIVATE)
    private var onDevice = prefs.getBoolean("stt_cihaz_ici", true)
    private var misses = 0
    private var fails = 0
    private var first = true

    companion object { @Volatile private var voicesLogged = false }

    override fun start() {
        if (!running.compareAndSet(false, true)) return
        listener.onStatus("Hazirlaniyor…")
        Api.log(ctx, "ucuz mod basladi kilitli=$locked")
        main.post {
            routeComm(true)
            // Google'in ses motoru varsa onu kullan (telefonun kendi motoru Turkcede genelde kotu)
            val google = "com.google.android.tts"
            val hasGoogle = runCatching { ctx.packageManager.getPackageInfo(google, 0) }.isSuccess
            val init = TextToSpeech.OnInitListener { st ->
                if (st != TextToSpeech.SUCCESS) { stop("Ses motoru yok"); return@OnInitListener }
                pickVoice()
                // Gorusme ses yolu: telefonun yanki gidericisi KAM'in sesini mikrofondan siler -> "sus" duyulur
                tts?.setAudioAttributes(android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build())
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String?) { startBargeIn() }
                    override fun onDone(id: String?) {
                        stopBargeIn()
                        if (interrupted) return
                        if (id == "bitir") main.post { stop("Gorusmek uzere") } else main.post { listen() }
                    }
                    @Deprecated("eski") override fun onError(id: String?) { main.post { listen() } }
                })
                if (opening != null) turn(JSONObject().put("metin", opening)) else listen()
            }
            tts = if (hasGoogle) TextToSpeech(ctx, init, google) else TextToSpeech(ctx, init)
        }
    }

    /** En iyi Turkce sesi sec: yuksek kalite, internetli (daha dogal), kurulu. */
    private fun pickVoice() {
        val t = tts ?: return
        t.language = Locale("tr", "TR")
        val voices = runCatching { t.voices }.getOrNull().orEmpty().filter { it.locale.language == "tr" }
        val usable = voices.filter { !it.features.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) }
        val pref = ctx.getSharedPreferences("kam", Context.MODE_PRIVATE).getString("tts_voice", null)
        val best = usable.firstOrNull { it.name == pref }
            ?: usable.sortedWith(compareByDescending<android.speech.tts.Voice> { it.quality }
                .thenByDescending { it.isNetworkConnectionRequired }).firstOrNull()
        best?.let { t.voice = it }
        t.setSpeechRate(1.05f)
        if (!voicesLogged) {
            voicesLogged = true
            Api.log(ctx, "tts motor=${t.defaultEngine} secilen=${best?.name} kalite=${best?.quality} " +
                "turkce sesler=" + voices.joinToString { "${it.name}(${it.quality}${if (it.isNetworkConnectionRequired) ",net" else ""}" +
                    "${if (it.features.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)) ",yok" else ""})" })
        }
    }

    override fun stop(reason: String) {
        if (!running.getAndSet(false)) return
        stopBargeIn()
        main.post { routeComm(false) }
        main.postDelayed({   // sessize alinan akislar kesin geri acilsin
            val am = ctx.getSystemService(android.media.AudioManager::class.java)
            intArrayOf(android.media.AudioManager.STREAM_MUSIC, android.media.AudioManager.STREAM_NOTIFICATION,
                android.media.AudioManager.STREAM_SYSTEM).forEach {
                runCatching { am.adjustStreamVolume(it, android.media.AudioManager.ADJUST_UNMUTE, 0) } }
        }, 900)
        main.post {
            runCatching { rec?.destroy() }; rec = null
            runCatching { tts?.stop(); tts?.shutdown() }; tts = null
        }
        io.shutdownNow()
        listener.onEnded(reason)
    }

    // ------------------------------------------------------------------ dinleme
    private fun recognizer(): SpeechRecognizer =
        if (onDevice && android.os.Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(ctx))
            SpeechRecognizer.createOnDeviceSpeechRecognizer(ctx)
        else SpeechRecognizer.createSpeechRecognizer(ctx)

    private fun listen() {
        if (!running.get()) return
        if (first) { first = false; beep() }
        runCatching { rec?.destroy() }
        val r = recognizer().also { rec = it }
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(p: Bundle?) { listener.onStatus("Dinliyorum…") }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(v: Float) {}
            override fun onBufferReceived(b: ByteArray?) {}
            override fun onEndOfSpeech() { muteRecognizerBeep(); listener.onStatus("Dusunuyorum…") }
            override fun onPartialResults(b: Bundle?) {}
            override fun onEvent(t: Int, b: Bundle?) {}
            override fun onError(err: Int) {
                muteRecognizerBeep()
                if (!running.get()) return
                when (err) {
                    SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> if (onDevice) {
                        Api.log(ctx, "cihaz ici Turkce yok ($err), Google tanimaya geciyorum")
                        onDevice = false; main.postDelayed({ listen() }, 200); return
                    }
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                        // Kullanici dusunuyor olabilir (ornek: mesaj metni): 3 sessizlikte kapat
                        if (++misses >= 3) { stop("Sessizlik, kapattim"); return }
                        main.postDelayed({ listen() }, 200); return
                    }
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> { main.postDelayed({ listen() }, 600); return }
                }
                // Gecici kopma (11 baglanti koptu, 5 istemci, 4/2/1 ag, 3 ses): yeniden baglan, konusma surer
                fails++
                Api.log(ctx, "ses tanima hatasi $err (ardisik $fails), yeniden baglaniyorum")
                if (onDevice) {
                    onDevice = false
                    prefs.edit().putBoolean("stt_cihaz_ici", false).apply()
                    Api.log(ctx, "cihaz ici tanima calismiyor ($err): kalici olarak Google tanimaya gectim")
                }
                if (fails >= 5) { stop("Ses tanima calismiyor ($err)"); return }
                main.postDelayed({ listen() }, 500L * fails)
            }
            override fun onResults(b: Bundle?) {
                val all = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty().map { it.trim() }.filter { it.isNotEmpty() }
                val conf = b?.getFloatArray(SpeechRecognizer.CONFIDENCE_SCORES)
                val text = all.firstOrNull().orEmpty()
                if (text.isEmpty()) { onError(SpeechRecognizer.ERROR_NO_MATCH); return }
                misses = 0; fails = 0
                listener.onUser(text)
                Api.transcript(ctx, "sen", text)
                // Ses tanima bazen yanlis duyar: diger tahminleri ve guveni de gonder, model anlamli olani secsin
                val req = JSONObject().put("metin", text)
                if (all.size > 1) req.put("alternatifler", org.json.JSONArray(all.drop(1).take(3)))
                conf?.firstOrNull()?.let { if (it > 0f) req.put("guven", it.toDouble()) }
                turn(req)
            }
        })
        muteRecognizerBeep()
        r.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "tr-TR")
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 4)
            .apply {
                if (android.os.Build.VERSION.SDK_INT >= 33) putStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS, arrayListOf(
                    "saat kaç", "hava nasıl", "alarm kur", "fener aç", "fener kapat", "mesaj at", "ara", "WhatsApp",
                    "Claude", "deftere yaz", "hatırlat", "evet", "hayır", "onaylıyorum", "görüşürüz", "tamam",
                    "koyun", "kuzu", "keçi", "oğlak", "koç", "sürü", "koyun bakımı", "kuzulama", "tasma", "yem", "saman",
                    "kuluçka", "yumurta", "tavuk", "aşı", "parazit", "tarla", "sus", "dur"))
            }
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 800L)
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 700L))
    }

    // ------------------------------------------------------------------ sunucu turu
    private fun turn(req: JSONObject) {
        listener.onStatus("Dusunuyorum…")
        io.execute {
            try {
                var body = req.put("sid", sid).put("kilitli", locked).put("telefon_araclari", Api.phoneDecls(locked))
                var out = Api.voiceTurn(ctx, body)
                var guard = 0
                while (out.has("telefon") && running.get() && guard++ < 6) {
                    val calls = out.getJSONArray("telefon")
                    val res = JSONArray()
                    for (i in 0 until calls.length()) {
                        val c = calls.getJSONObject(i)
                        val name = c.getString("name")
                        listener.onStatus("🔧 $name")
                        Api.transcript(ctx, "arac", "$name ${c.optJSONObject("args")}")
                        val r = PhoneTools.run(ctx, name, c.optJSONObject("args") ?: JSONObject())
                        res.put(JSONObject().put("id", c.optString("id")).put("name", name).put("response", r))
                    }
                    body = JSONObject().put("sid", sid).put("sonuclar", res)
                    out = Api.voiceTurn(ctx, body)
                }
                val say = out.optString("soyle")
                val end = out.optBoolean("bitir")
                if (say.isNotBlank()) { listener.onKam(say); Api.transcript(ctx, "kam", say) }
                main.post { speak(say, end) }
            } catch (e: Exception) {
                Api.log(ctx, "ucuz tur hatasi: $e")
                main.post { speak("Sunucuya ulasamadim efendim.", true) }
            }
        }
    }

    private fun routeComm(on: Boolean) {
        val am = ctx.getSystemService(android.media.AudioManager::class.java)
        runCatching {
            if (on) {
                am.mode = android.media.AudioManager.MODE_IN_COMMUNICATION
                if (android.os.Build.VERSION.SDK_INT >= 31) {
                    val devs = am.availableCommunicationDevices
                    val pick = devs.firstOrNull { it.type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
                        ?: devs.firstOrNull { it.type == android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET }
                        ?: devs.firstOrNull { it.type == android.media.AudioDeviceInfo.TYPE_USB_HEADSET }
                        ?: devs.firstOrNull { it.type == android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                    pick?.let { am.setCommunicationDevice(it) }
                } else @Suppress("DEPRECATION") { am.isSpeakerphoneOn = true }
                val max = am.getStreamMaxVolume(android.media.AudioManager.STREAM_VOICE_CALL)
                if (am.getStreamVolume(android.media.AudioManager.STREAM_VOICE_CALL) < max * 7 / 10)
                    am.setStreamVolume(android.media.AudioManager.STREAM_VOICE_CALL, max * 7 / 10, 0)
            } else {
                if (android.os.Build.VERSION.SDK_INT >= 31) am.clearCommunicationDevice()
                else @Suppress("DEPRECATION") { am.isSpeakerphoneOn = false }
                am.mode = android.media.AudioManager.MODE_NORMAL
            }
        }.onFailure { Api.log(ctx, "ses yolu hatasi: $it") }
    }

    // ------------------------------------------------------------------ soz kesme
    // KAM konusurken mikrofon acik kalir (yanki giderici ile). Kullanicinin sesi hoparlordeki sesten belirgin yuksekse
    // KAM susar ve dinlemeye gecer ("sus", "dur", ya da dogrudan yeni istek).
    @Volatile private var interrupted = false
    @Volatile private var bargeThread: Thread? = null
    @Volatile private var bargeRec: android.media.AudioRecord? = null

    @android.annotation.SuppressLint("MissingPermission")
    private fun startBargeIn() {
        interrupted = false
        if (bargeThread != null) return
        bargeThread = Thread {
            val rec = runCatching {
                android.media.AudioRecord(android.media.MediaRecorder.AudioSource.VOICE_COMMUNICATION, 16000,
                    android.media.AudioFormat.CHANNEL_IN_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT, 64000)
            }.getOrNull() ?: return@Thread
            bargeRec = rec
            val voiceprint = SpeakerId.enrolled(ctx)
            val ring = ShortArray(16000)   // son 1 sn ses (ses izi kontrolu icin)
            var ringPos = 0; var ringFill = 0
            var lastCheck = 0L; var maxSim = -1f; var checks = 0; val sims = StringBuilder()
            val aec = if (android.media.audiofx.AcousticEchoCanceler.isAvailable())
                runCatching { android.media.audiofx.AcousticEchoCanceler.create(rec.audioSessionId)?.apply { enabled = true } }.getOrNull() else null
            var frames = 0; var maxRms = 0.0; var echoLog = 0.0; var peakRun = 0
            val state = rec.state
            try {
                rec.startRecording()
                val buf = ShortArray(1280)
                val base = ArrayList<Double>()
                var loud = 0
                while (!Thread.currentThread().isInterrupted && running.get()) {
                    val n = rec.read(buf, 0, buf.size)
                    if (n <= 0) break
                    var sum = 0.0
                    for (i in 0 until n) sum += buf[i].toDouble() * buf[i]
                    val rms = kotlin.math.sqrt(sum / n)
                    frames++
                    for (i in 0 until n) { ring[ringPos] = buf[i]; ringPos = (ringPos + 1) % ring.size }
                    ringFill = minOf(ring.size, ringFill + n)
                    if (base.size < 6) { base += rms; continue }   // ilk ~0.5 sn: hoparlor yankisinin seviyesi
                    val echo = base.sorted()[base.size * 3 / 4]
                    echoLog = echo
                    if (rms > maxRms) maxRms = rms
                    var hit = false
                    if (voiceprint != null) {
                        // Hoparlor yuksekken ses seviyesi yetmez: son 1 sn'de KULLANICININ sesi var mi, ses iziyle bak
                        val now = System.currentTimeMillis()
                        if (rms > 300.0 && ringFill == ring.size && now - lastCheck > 450) {
                            lastCheck = now
                            val win = ShortArray(ring.size) { ring[(ringPos + it) % ring.size] }
                            val sim = runCatching { SpeakerId.cosine(voiceprint, SpeakerId.embed(ctx, win)) }.getOrDefault(-1f)
                            checks++; if (sim > maxSim) maxSim = sim
                            if (sims.length < 300) sims.append("%.2f ".format(sim))
                            if (sim >= 0.35f) hit = true
                        }
                        if (rms > maxOf(450.0, echo * 2.5)) { if (++peakRun >= 3) hit = true } else peakRun = 0
                    } else {
                        loud = if (rms > maxOf(450.0, echo * 3.0)) loud + 1 else 0
                        if (loud > peakRun) peakRun = loud
                        if (loud >= 3) hit = true
                    }
                    if (hit) {   // kullanici konusuyor
                        interrupted = true
                        Api.log(ctx, "soz kesildi (ses ${rms.toInt()}, yanki ${echo.toInt()}, benzerlik ${"%.2f".format(maxSim)}, onceki $sims)")
                        main.post { tts?.stop() }
                        break
                    }
                }
            } catch (e: Exception) {
                Api.log(ctx, "soz kesme hata: ${e.message}")
            } finally {
                runCatching { rec.stop() }; runCatching { rec.release() }; aec?.release()
                bargeRec = null
                if (bargeThread === Thread.currentThread()) bargeThread = null
                // mikrofon birakildiktan SONRA dinlemeye gec (yoksa ses tanima "hata 11" ile kopuyor)
                if (interrupted) main.postDelayed({ listen() }, 150)
                if (!interrupted && frames > 12)
                    Api.log(ctx, "soz kesme olcum: durum=$state aec=${aec != null} kare=$frames yanki=${echoLog.toInt()} " +
                        "enyuksek=${maxRms.toInt()} kontrol=$checks enbenzer=${"%.2f".format(maxSim)} benzerlikler=$sims")
            }
        }.apply { isDaemon = true; start() }
    }

    /** Soz kesme mikrofonunu HEMEN birak ve bitmesini bekle; ardindan ses tanima mikrofonu temiz alir. */
    private fun stopBargeIn() {
        val t = bargeThread ?: return
        t.interrupt()
        runCatching { bargeRec?.stop() }
        if (t !== Thread.currentThread()) runCatching { t.join(500) }
        bargeThread = null
    }

    private fun speak(text: String, end: Boolean) {
        if (!running.get()) return
        val t = tts ?: return
        if (text.isBlank()) { if (end) stop("Gorusmek uzere") else listen(); return }
        listener.onStatus("Konusuyor…")
        t.speak(text, TextToSpeech.QUEUE_FLUSH, null, if (end) "bitir" else "s")
    }

    /** Google tanima her baslangicta "ding" caliyor; yeniden dinlerken yeni uyanma gibi duyulmasin diye kisa sure sustur. */
    @Volatile private var muteUntil = 0L
    private fun muteRecognizerBeep() {
        val am = ctx.getSystemService(android.media.AudioManager::class.java)
        val streams = intArrayOf(android.media.AudioManager.STREAM_MUSIC, android.media.AudioManager.STREAM_NOTIFICATION,
            android.media.AudioManager.STREAM_SYSTEM)
        streams.forEach { runCatching { am.adjustStreamVolume(it, android.media.AudioManager.ADJUST_MUTE, 0) } }
        muteUntil = System.currentTimeMillis() + 800
        main.postDelayed({
            if (System.currentTimeMillis() >= muteUntil - 20)
                streams.forEach { runCatching { am.adjustStreamVolume(it, android.media.AudioManager.ADJUST_UNMUTE, 0) } }
        }, 800)
    }

    private fun beep() = runCatching {
        ToneGenerator(AudioManager.STREAM_MUSIC, 70).startTone(ToneGenerator.TONE_PROP_ACK, 150)
    }
}
