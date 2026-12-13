package com.kam.asistan

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.request.AggregateRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import java.time.Duration
import java.time.Instant
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * Hareket takibi (uzun oturma uyarisi icin): 5 dk'da bir son 60 dk'nin adimlarini sunucuya yollar.
 * Iki kaynak: saat (Mi Fitness -> Health Connect, gecikmeli) ve telefonun kendi adim sensoru (anlik, telefon cebindeyse).
 * Sadece sayilar gider; konum vs. yok.
 */
object Movement : SensorEventListener {
    private var exec: ScheduledExecutorService? = null
    private var sm: SensorManager? = null
    @Volatile private var lastCount = -1f
    private val samples = ArrayDeque<Pair<Long, Float>>()   // (zaman, toplam sayac)

    fun start(ctx: Context) {
        if (exec != null) return
        val app = ctx.applicationContext
        sm = app.getSystemService(SensorManager::class.java)
        sm?.getDefaultSensor(Sensor.TYPE_STEP_COUNTER)?.let {
            sm?.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL, 60_000_000)
        }
        exec = Executors.newSingleThreadScheduledExecutor().also {
            it.scheduleWithFixedDelay({ runCatching { report(app) } }, 1, 5, TimeUnit.MINUTES)
        }
    }

    fun stop() {
        runCatching { sm?.unregisterListener(this) }
        exec?.shutdownNow(); exec = null
    }

    override fun onSensorChanged(e: SensorEvent) { lastCount = e.values[0] }
    override fun onAccuracyChanged(s: Sensor?, a: Int) {}

    private fun phoneSteps60(): Long? {
        val now = System.currentTimeMillis()
        if (lastCount < 0) return null
        synchronized(samples) {
            samples.addLast(now to lastCount)
            while (samples.size > 1 && now - samples[1].first >= 60 * 60_000) samples.removeFirst()
            val first = samples.first()
            if (now - first.first < 55 * 60_000) return null       // henuz 1 saatlik veri yok
            return (lastCount - first.second).toLong().coerceAtLeast(0)
        }
    }

    private fun report(ctx: Context) {
        val out = JSONObject().put("zaman", System.currentTimeMillis() / 1000.0)
        phoneSteps60()?.let { out.put("telefon_son60", it) }
        if (Health.granted(ctx)) {
            val c = HealthConnectClient.getOrCreate(ctx)
            val now = Instant.now()
            runCatching {
                runBlocking {
                    val n = c.aggregate(AggregateRequest(setOf(StepsRecord.COUNT_TOTAL),
                        TimeRangeFilter.between(now.minus(Duration.ofMinutes(60)), now)))[StepsRecord.COUNT_TOTAL] ?: 0L
                    out.put("saat_son60", n)
                    val recs = c.readRecords(ReadRecordsRequest(StepsRecord::class,
                        TimeRangeFilter.between(now.minus(Duration.ofHours(6)), now))).records
                    recs.maxOfOrNull { it.endTime }?.let { out.put("saat_son_kayit", it.epochSecond) }
                }
            }.onFailure { out.put("saat_hata", it.javaClass.simpleName) }
        }
        Api.movement(ctx, out)
    }
}
