package com.kam.asistan

import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.Color
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.concurrent.thread
import kotlin.random.Random

/**
 * Alarm ekrani. Dugmeyle susmaz: ya 30 adim yuru (adim sensoru), ya da islemi coz.
 * Susunca sunucuya "uyandi" bildirilir ve KAM gunaydin diyerek konusmaya baslar.
 */
class AlarmActivity : Activity(), SensorEventListener {

    private val needSteps = 30
    private var steps = 0
    private var done = false
    private lateinit var stepView: TextView
    private val a = Random.nextInt(12, 49)
    private val b = Random.nextInt(12, 49)
    private val c = Random.nextInt(3, 9)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val pad = (24 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(pad, pad, pad, pad)
            setBackgroundColor(Color.parseColor("#0B1220"))
        }
        fun text(s: String, size: Float, color: String = "#E0F2FE") = TextView(this).apply {
            this.text = s; textSize = size; setTextColor(Color.parseColor(color)); gravity = Gravity.CENTER
            setPadding(0, pad / 3, 0, pad / 3)
        }
        root.addView(text("⏰", 64f))
        root.addView(text(AlarmService.currentText ?: "Uyanma vakti", 28f))
        root.addView(text("Susturmak icin uyandigini kanitla", 16f, "#94A3B8"))
        stepView = text("👣 $needSteps adim yuru: 0/$needSteps", 22f, "#38BDF8")
        root.addView(stepView)
        root.addView(text("ya da coz:  $a + $b × $c = ?", 22f))
        val answer = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setTextColor(Color.WHITE); textSize = 24f; gravity = Gravity.CENTER
            hint = "cevap"; setHintTextColor(Color.GRAY)
        }
        root.addView(answer)
        root.addView(Button(this).apply {
            text = "Uyandim"
            textSize = 20f
            setOnClickListener {
                if (answer.text.toString().trim() == (a + b * c).toString()) finishAlarm("islem")
                else { answer.setText(""); answer.hint = "yanlis, tekrar" }
            }
        })
        setContentView(root)

        val sm = getSystemService(SensorManager::class.java)
        val hasPerm = checkSelfPermission(android.Manifest.permission.ACTIVITY_RECOGNITION) ==
            PackageManager.PERMISSION_GRANTED
        val sensor = sm.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR)
        if (hasPerm && sensor != null) sm.registerListener(this, sensor, SensorManager.SENSOR_DELAY_FASTEST)
        else stepView.text = "👣 adim sensoru yok/izin yok: islemi coz"
    }

    override fun onSensorChanged(e: SensorEvent) {
        steps++
        stepView.text = "👣 $needSteps adim yuru: $steps/$needSteps"
        if (steps >= needSteps) finishAlarm("adim")
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    private fun finishAlarm(method: String) {
        if (done) return
        done = true
        getSystemService(SensorManager::class.java).unregisterListener(this)
        val id = AlarmService.currentId ?: ""
        AlarmService.stop(this)
        val app = applicationContext
        val h = runCatching { Health.summary(app) }.getOrNull()?.takeIf { !it.has("hata") }
        thread { Api.ackAlarm(app, id, method, h) }
        AlarmSync.syncAsync(app)
        VoiceService.start(app,
            "[OTOMATIK: Kullanici alarmla uyandi ve uyandigini kanitladi ($method). Ona enerjik ama sakin " +
                "bir gunaydin de; get_current_time ile saati, hava_durumu ile Bursa'nin havasini (don/yagis " +
                "varsa ozellikle belirt), hatirlaticilarini kisaca soyle. Sonra gune nasil baslamak istedigini " +
                "tek cumleyle sor.]")
        finish()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() { /* geri tusuyla kacmak yok */ }
}
