package com.kam.asistan

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import android.speech.RecognitionService
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/** Telefonun varsayilan asistani olunca sistem bunu baglar (guc tusuna uzun basma / kose kaydirma). */
class KamInteractionService : VoiceInteractionService()

class KamSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession = KamSession(this)
}

/** Sistem bir tanima servisi ister; KAM kendi sesini Gemini Live ile isledigi icin bos. */
class KamRecognitionService : RecognitionService() {
    override fun onStartListening(recognizerIntent: Intent?, listener: Callback?) {
        runCatching { listener?.error(android.speech.SpeechRecognizer.ERROR_CLIENT) }
    }
    override fun onCancel(listener: Callback?) {}
    override fun onStopListening(listener: Callback?) {}
}

/** Ekranin altinda kucuk KAM paneli; konusma VoiceService'te surer (panel kapansa da). */
class KamSession(private val svc: KamSessionService) : VoiceInteractionSession(svc), LiveSession.Listener {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var status: TextView
    private lateinit var last: TextView

    override fun onCreateContentView(): View {
        val d = context.resources.displayMetrics.density
        val pad = (16 * d).toInt()
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            setBackgroundColor(Color.parseColor("#F00B1220"))
        }
        status = TextView(context).apply {
            textSize = 20f; setTextColor(Color.parseColor("#38BDF8")); gravity = Gravity.CENTER
        }
        last = TextView(context).apply {
            textSize = 16f; setTextColor(Color.parseColor("#E0F2FE")); gravity = Gravity.CENTER
            maxLines = 4
        }
        val stop = Button(context).apply {
            text = "Bitir"
            setOnClickListener { VoiceService.stop(context); hide() }
        }
        panel.addView(status); panel.addView(last); panel.addView(stop)
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.BOTTOM
            addView(View(context).apply { setOnClickListener { hide() } }, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(panel, LinearLayout.LayoutParams(-1, -2))
        }
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        VoiceService.ui = this
        if (VoiceService.active) { onStatus("Dinliyorum…"); return }
        onStatus("KAM")
        last.text = ""
        val ok = runCatching { VoiceService.start(context) }
        if (ok.isFailure) {
            // Arka plandan baslatma reddedilirse uygulamayi asistan olarak ac
            Api.log(context, "asistan: servis baslamadi ${ok.exceptionOrNull()}")
            startAssistantActivity(Intent(context, MainActivity::class.java)
                .setAction(Intent.ACTION_ASSIST).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            hide()
        }
    }

    override fun onHide() {
        super.onHide()
        if (VoiceService.ui === this) VoiceService.ui = null
    }

    override fun onStatus(text: String) { main.post { status.text = text } }
    override fun onUser(text: String) { main.post { last.text = "🗣 $text" } }
    override fun onKam(text: String) { main.post { last.text = text } }
    override fun onEnded(reason: String) {
        main.post { status.text = reason; main.postDelayed({ hide() }, 1200) }
    }
}
