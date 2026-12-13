package com.kam.asistan

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.request.AggregateRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Health Connect'ten sadece okuma: bugunku/dunku adim ve son gecenin uykusu. Veri telefondan sadece kullanicinin sunucusuna gider. */
object Health {
    val PERMS = setOf(
        HealthPermission.getReadPermission(StepsRecord::class),
        HealthPermission.getReadPermission(SleepSessionRecord::class),
        "android.permission.health.READ_HEALTH_DATA_IN_BACKGROUND",
    )
    const val REQ = 4711

    fun available(ctx: Context) = HealthConnectClient.getSdkStatus(ctx) == HealthConnectClient.SDK_AVAILABLE

    fun granted(ctx: Context): Boolean = available(ctx) && runCatching {
        runBlocking { HealthConnectClient.getOrCreate(ctx).permissionController.getGrantedPermissions() }
            .containsAll(PERMS.take(2))
    }.getOrDefault(false)

    fun permissionIntent(ctx: Context) =
        PermissionController.createRequestPermissionResultContract().createIntent(ctx, PERMS)

    fun summary(ctx: Context): JSONObject {
        if (!available(ctx)) return JSONObject().put("hata", "Health Connect bu telefonda yok")
        if (!granted(ctx)) return JSONObject().put("hata", "Health Connect izni verilmedi. Kullaniciya KAM uygulamasindaki " +
            "'Saglik verisi' dugmesinden izin vermesini soyle.")
        val c = HealthConnectClient.getOrCreate(ctx)
        val z = ZoneId.systemDefault()
        val now = Instant.now()
        val today = LocalDate.now(z).atStartOfDay(z).toInstant()
        val yesterday = today.minus(Duration.ofDays(1))
        val hm = DateTimeFormatter.ofPattern("HH:mm").withZone(z)
        return runBlocking {
            suspend fun steps(a: Instant, b: Instant) = c.aggregate(AggregateRequest(setOf(StepsRecord.COUNT_TOTAL),
                TimeRangeFilter.between(a, b)))[StepsRecord.COUNT_TOTAL] ?: 0L
            val out = JSONObject()
            out.put("bugun_adim", runCatching { steps(today, now) }.getOrDefault(-1))
            out.put("dun_adim", runCatching { steps(yesterday, today) }.getOrDefault(-1))
            // son gece: dun 18:00 - simdi arasindaki uyku oturumlari
            val sleeps = runCatching {
                c.readRecords(ReadRecordsRequest(SleepSessionRecord::class,
                    TimeRangeFilter.between(today.minus(Duration.ofHours(6)), now))).records
            }.getOrDefault(emptyList())
            if (sleeps.isNotEmpty()) {
                val start = sleeps.minOf { it.startTime }
                val end = sleeps.maxOf { it.endTime }
                val total = sleeps.sumOf { Duration.between(it.startTime, it.endTime).toMinutes() }
                val awake = sleeps.sumOf { s -> s.stages.filter { it.stage == SleepSessionRecord.STAGE_TYPE_AWAKE }
                    .sumOf { Duration.between(it.startTime, it.endTime).toMinutes() } }
                val deep = sleeps.sumOf { s -> s.stages.filter { it.stage == SleepSessionRecord.STAGE_TYPE_DEEP }
                    .sumOf { Duration.between(it.startTime, it.endTime).toMinutes() } }
                out.put("uyku", JSONObject().put("yatis", hm.format(start)).put("kalkis", hm.format(end))
                    .put("sure_dk", total - awake).put("derin_dk", deep).put("kaynak",
                        sleeps.map { it.metadata.dataOrigin.packageName }.distinct().joinToString()))
            } else out.put("uyku", "kayit yok")
            out.put("zaman", now.toString())
            out
        }
    }
}
