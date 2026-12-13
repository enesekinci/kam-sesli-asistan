package com.kam.asistan

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.util.Base64
import android.util.Log
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Gemini Live ile canli sesli sohbet (sunucunun verdigi tek kullanimlik anahtarla).
 * Mikrofon 16 kHz PCM -> realtimeInput; model sesi 24 kHz PCM -> AudioTrack.
 * Arac cagrilari sunucuya (/tools/call) iletilir. Yanki engelleme: VOICE_COMMUNICATION kaynagi + AEC.
 */
class LiveSession(
    private val ctx: Context,
    private val opening: String?,
    private val listener: Listener,
    private val locked: Boolean = false,
) : Talk {
    interface Listener {
        fun onStatus(text: String)
        fun onUser(text: String)
        fun onKam(text: String)
        fun onEnded(reason: String)
    }

    companion object {
        private const val TAG = "KAM"
        private const val IN_RATE = 16000
        private const val OUT_RATE = 24000
        private const val IDLE_MS = 15000L
        private const val WS = "wss://generativelanguage.googleapis.com/ws/" +
            "google.ai.generativelanguage.v1alpha.GenerativeService.BidiGenerateContentConstrained"
    }

    private val running = AtomicBoolean(false)
    private val ending = AtomicBoolean(false)
    private val lastActivity = AtomicLong(System.currentTimeMillis())
    private val io = Executors.newCachedThreadPool()
    private var ws: WebSocket? = null
    private var recorder: AudioRecord? = null
    private var track: AudioTrack? = null
    private val kamText = StringBuilder()
    private val userText = StringBuilder()
    @Volatile private var playingUntil = 0L
    // "Sus" duyulunca modelin sesini telefon tarafinda keser; kullanici yeni bir sey soyleyene kadar ses calinmaz
    @Volatile private var muted = false
    private val stopWords = setOf("sus", "söz", "soz", "süz", "sos", "dur", "yeter", "kes", "sustur", "susun", "stop", "kapat", "kapa", "kapan", "sessiz", "vafat", "rafat", "kapak", "kaput", "kapad")
    private fun words(t: String) = t.lowercase().split(Regex("[^\\p{L}]+")).filter { it.isNotEmpty() }
    private fun isStop(t: String): Boolean {
        val w = words(t)
        return w.isNotEmpty() && ("sus" in w || (w.size <= 3 && w[0] in stopWords))
    }
    private val player = Executors.newSingleThreadExecutor()
    private val rxBytes = AtomicLong(0)
    private val txChunks = AtomicLong(0)
    private var micPeak = 0
    private fun dbg(m: String) = Api.log(ctx, m)

    override fun start() {
        if (!running.compareAndSet(false, true)) return
        listener.onStatus("Baglaniyor…")
        io.execute {
            try {
                val tok = Api.liveToken(ctx, locked)
                val url = "$WS?access_token=${tok.getString("token")}"
                ws = Api.http.newWebSocket(Request.Builder().url(url).build(), Socket(tok.getString("model")))
            } catch (e: Exception) {
                dbg("token hatasi: $e")
                stop("Sunucuya ulasilamadi (Tailscale acik mi?)")
            }
        }
    }

    private val usage = JSONObject()
    private val t0 = System.currentTimeMillis()

    override fun stop(reason: String) {
        if (!running.getAndSet(false)) return
        dbg("bitti: $reason | gelen ses ${rxBytes.get() / 1024} KB, giden ${txChunks.get()} parca, mik tepe $micPeak")
        runCatching { ws?.close(1000, null) }
        runCatching { recorder?.stop(); recorder?.release() }
        runCatching { track?.stop(); track?.release() }
        recorder = null; track = null
        restoreRouting()
        if (usage.length() > 0) Api.usage(ctx, usage.put("tur", "canli").put("sure_sn", (System.currentTimeMillis() - t0) / 1000))
        io.shutdownNow(); player.shutdownNow()
        listener.onEnded(reason)
    }

    private inner class Socket(private val model: String) : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            dbg("ws acildi")
            webSocket.send(JSONObject().put("setup", JSONObject().put("model", model)).toString())
        }

        override fun onMessage(webSocket: WebSocket, text: String) = safe(text)

        override fun onMessage(webSocket: WebSocket, bytes: okio.ByteString) = safe(bytes.utf8())

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            Log.w(TAG, "ws hata", t)
            dbg("ws hata: $t http=${response?.code}")
            stop("Baglanti koptu")
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            dbg("ws kapaniyor: $code $reason")
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = stop("Bitti ($code)")
    }

    private fun safe(raw: String) {
        try { handle(raw) } catch (e: Exception) {
            dbg("isleme hatasi: $e")
            stop("Hata: ${e.message}")
        }
    }

    private fun handle(raw: String) {
        val m = runCatching { JSONObject(raw) }.getOrNull() ?: return
        if (m.has("setupComplete")) {
            dbg("setupComplete")
            startAudio()
            listener.onStatus("Dinliyorum…")
            opening?.let {
                ws?.send(JSONObject().put("clientContent", JSONObject()
                    .put("turns", JSONArray().put(JSONObject().put("role", "user")
                        .put("parts", JSONArray().put(JSONObject().put("text", it)))))
                    .put("turnComplete", true)).toString())
            }
        }
        // Maliyet takibi: modele giden/gelen jetonlar (ses/metin ayri)
        m.optJSONObject("usageMetadata")?.let { u ->
            fun add(key: String, out: Boolean) = u.optJSONArray(key)?.let { a ->
                for (k in 0 until a.length()) {
                    val d = a.getJSONObject(k); val n = d.optLong("tokenCount")
                    val audio = d.optString("modality") == "AUDIO"
                    val tag = (if (out) "cikan_" else "giren_") + (if (audio) "ses" else "metin")
                    usage.put(tag, usage.optLong(tag) + n)
                }
            }
            add("promptTokensDetails", false); add("responseTokensDetails", true)
            usage.put("son_toplam", u.optLong("totalTokenCount"))
        }
        m.optJSONObject("serverContent")?.let { sc ->
            sc.optJSONObject("modelTurn")?.optJSONArray("parts")?.let { parts ->
                for (i in 0 until parts.length()) {
                    val d = parts.getJSONObject(i).optJSONObject("inlineData") ?: continue
                    play(Base64.decode(d.getString("data"), Base64.DEFAULT))
                }
            }
            if (sc.optBoolean("interrupted")) {
                track?.let { it.pause(); it.flush(); it.play() }
                playingUntil = 0
            }
            sc.optJSONObject("inputTranscription")?.optString("text")?.let {
                if (it.isNotBlank()) {
                    if (userText.isEmpty()) dbg("model sesini duydu (yazi geldi)")
                    userText.append(it); touch()
                    val heard = userText.toString()
                    if (isStop(heard)) {
                        if (!muted) {
                            muted = true
                            dbg("sus algilandi (\"${heard.trim()}\"), ses kesildi")
                            track?.let { t -> t.pause(); t.flush(); t.play() }
                            playingUntil = 0
                            ending.set(true)  // sus = konusma biter, uyanma sozune donulur
                            // 10 dk boyunca otomatik duyuru (Claude Code vb.) soylenmez; hatirlaticilar soylenir
                            ctx.getSharedPreferences("kam", Context.MODE_PRIVATE).edit()
                                .putLong("kapat_at", System.currentTimeMillis()).apply()
                        }
                    } else if (muted && words(heard).size >= 2) {
                        muted = false
                        dbg("yeni istek, ses acildi")
                    }
                }
            }
            sc.optJSONObject("outputTranscription")?.optString("text")?.let { kamText.append(it) }
            if (sc.optBoolean("turnComplete")) {
                if (muted && userText.isNotBlank() && !isStop(userText.toString())) {
                    muted = false; dbg("yeni istek, ses acildi")
                }
                if (userText.isNotBlank()) {
                    listener.onUser(userText.toString().trim()); Api.transcript(ctx, "sen", userText.toString().trim())
                }
                if (kamText.isNotBlank()) {
                    listener.onKam(kamText.toString().trim()); Api.transcript(ctx, "kam", kamText.toString().trim())
                }
                userText.clear(); kamText.clear()
            }
        }
        m.optJSONObject("toolCall")?.optJSONArray("functionCalls")?.let { calls ->
            io.execute { runTools(calls) }
        }
    }

    private fun runTools(calls: JSONArray) {
        val responses = JSONArray()
        for (i in 0 until calls.length()) {
            val fc = calls.getJSONObject(i)
            val name = fc.getString("name")
            val args = fc.optJSONObject("args") ?: JSONObject()
            listener.onStatus("🔧 $name")
            Api.transcript(ctx, "arac", "$name $args")
            val out = if (name == "end_conversation") {
                ending.set(true); JSONObject().put("result", "ok")
            } else if (name in PhoneTools.names) PhoneTools.run(ctx, name, args)
            else Api.callTool(ctx, name, args)
            responses.put(JSONObject().put("id", fc.optString("id")).put("name", name)
                .put("response", out).put("scheduling", "WHEN_IDLE"))
            touch()
        }
        ws?.send(JSONObject().put("toolResponse", JSONObject().put("functionResponses", responses)).toString())
        listener.onStatus("Dinliyorum…")
    }

    private fun touch() = lastActivity.set(System.currentTimeMillis())

    private fun play(pcm: ByteArray) {
        val t = track ?: return
        if (muted) return
        if (rxBytes.getAndAdd(pcm.size.toLong()) == 0L) {
            dbg("ilk ses geldi; track durum=${t.playState} ses=${volInfo()}")
            listener.onStatus("Konusuyor…")
        }
        val ms = pcm.size / 2 * 1000L / OUT_RATE
        playingUntil = maxOf(playingUntil, System.currentTimeMillis()) + ms
        touch()
        // Yazma bloklar; websocket okuyucusunu tikamasin diye ayri is parcacigi
        player.execute { runCatching { t.write(pcm, 0, pcm.size) } }
    }

    private fun volInfo(): String {
        val am = ctx.getSystemService(AudioManager::class.java)
        val vc = am.getStreamVolume(AudioManager.STREAM_VOICE_CALL)
        val vm = am.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL)
        val dev = if (android.os.Build.VERSION.SDK_INT >= 31) am.communicationDevice?.type?.toString() ?: "yok" else "-"
        return "arama $vc/$vm, mod ${am.mode}, cihaz $dev"
    }

    /** Baska bir uygulama ayni anda mikrofonu kullaniyor mu? (paket adi gizli; sadece oturum sayisina bakilir) */
    private fun otherAppRecording(mySession: Int): Boolean = runCatching {
        val am = ctx.getSystemService(AudioManager::class.java)
        val cfgs = am.activeRecordingConfigurations
        dbg("mikrofon kullananlar: " + cfgs.joinToString { "${it.clientAudioSessionId}${if (it.isClientSilenced) "(susturulmus)" else ""}" })
        cfgs.any { it.clientAudioSessionId != mySession } || cfgs.any { it.clientAudioSessionId == mySession && it.isClientSilenced }
    }.getOrDefault(false)

    private fun routeToSpeaker(am: AudioManager) {
        am.mode = AudioManager.MODE_IN_COMMUNICATION
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            val devs = am.availableCommunicationDevices
            val pick = devs.firstOrNull { it.type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
                ?: devs.firstOrNull { it.type == android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET }
                ?: devs.firstOrNull { it.type == android.media.AudioDeviceInfo.TYPE_USB_HEADSET }
                ?: devs.firstOrNull { it.type == android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
            val ok = pick?.let { am.setCommunicationDevice(it) } ?: false
            dbg("ses cikisi: ${pick?.type} ayarlandi=$ok")
        } else {
            @Suppress("DEPRECATION")
            am.isSpeakerphoneOn = !am.isWiredHeadsetOn && !am.isBluetoothA2dpOn
        }
        // Arama ses seviyesi cok dusukse en az %70'e cek
        val max = am.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL)
        if (am.getStreamVolume(AudioManager.STREAM_VOICE_CALL) < max * 7 / 10) {
            runCatching { am.setStreamVolume(AudioManager.STREAM_VOICE_CALL, max * 7 / 10, 0) }
        }
    }

    private fun restoreRouting() {
        val am = ctx.getSystemService(AudioManager::class.java)
        runCatching {
            if (android.os.Build.VERSION.SDK_INT >= 31) am.clearCommunicationDevice()
            else @Suppress("DEPRECATION") { am.isSpeakerphoneOn = false }
            am.mode = AudioManager.MODE_NORMAL
        }
    }

    @SuppressLint("MissingPermission")
    private fun startAudio() {
        val am = ctx.getSystemService(AudioManager::class.java)
        routeToSpeaker(am)

        val outMin = AudioTrack.getMinBufferSize(OUT_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(OUT_RATE)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setBufferSizeInBytes(maxOf(outMin, OUT_RATE)) // ~0.5 sn tampon: takilma olmasin
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build().also { it.play() }
        dbg("hoparlor hazir: ${volInfo()}")

        val chunk = IN_RATE / 10 * 2 // 100 ms
        val inMin = AudioRecord.getMinBufferSize(IN_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, IN_RATE,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(inMin, chunk * 4))
        if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(rec.audioSessionId)?.enabled = true
        if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(rec.audioSessionId)?.enabled = true
        recorder = rec
        rec.startRecording()
        dbg("mikrofon durum=${rec.recordingState} (3=kayitta)")
        touch()

        io.execute {
            val buf = ByteArray(chunk)
            while (running.get()) {
                val n = rec.read(buf, 0, buf.size)
                if (n <= 0) { Thread.sleep(20); continue }
                var pk = 0
                var j = 0
                while (j + 1 < n) { val v = kotlin.math.abs((buf[j].toInt() and 0xff) or (buf[j + 1].toInt() shl 8)); if (v > pk) pk = v; j += 2 }
                if (pk > micPeak) micPeak = pk
                val sent = txChunks.incrementAndGet()
                if (sent == 30L) dbg("3 sn mikrofon gitti, tepe $micPeak")
                if (sent == 60L && micPeak < 1500 && opening == null && otherAppRecording(rec.audioSessionId)) {
                    // ~6 sn'dir mikrofondan ses gelmiyor: baska uygulama (cogunlukla takili kalan WhatsApp) mikrofonu tutuyor
                    dbg("mikrofon sessiz (tepe $micPeak): kullaniciya uyari")
                    ws?.send(JSONObject().put("clientContent", JSONObject()
                        .put("turns", JSONArray().put(JSONObject().put("role", "user")
                            .put("parts", JSONArray().put(JSONObject().put("text",
                                "SISTEM NOTU (kullanici soylemedi): Telefonun mikrofonundan hic ses gelmiyor. Kullaniciya sadece su cumleyi " +
                                "soyle: 'Efendim, sizi duyamiyorum; mikrofonu baska bir uygulama tutuyor olabilir. WhatsApp'i kapatip, " +
                                "olmazsa telefonu yeniden baslatip tekrar deneyin.'")))))
                        .put("turnComplete", true)).toString())
                }
                val msg = JSONObject().put("realtimeInput", JSONObject().put("audio", JSONObject()
                    .put("data", Base64.encodeToString(buf, 0, n, Base64.NO_WRAP))
                    .put("mimeType", "audio/pcm;rate=$IN_RATE"))).toString()
                ws?.send(msg)
                val now = System.currentTimeMillis()
                val speaking = now < playingUntil
                if (ending.get() && !speaking) { Thread.sleep(400); stop("Gorusmek uzere"); break }
                if (!speaking && now - maxOf(lastActivity.get(), playingUntil) > IDLE_MS) {
                    stop("Sessizlik, kapattim"); break
                }
            }
        }
    }
}
