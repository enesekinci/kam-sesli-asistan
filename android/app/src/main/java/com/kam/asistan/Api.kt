package com.kam.asistan

import android.content.Context
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** KAM sunucusu (Tailscale icinden). Anahtar ve adres derleme aninda kam.properties'ten gelir. */
object Api {
    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    private val JSON = "application/json".toMediaType()

    fun baseUrl(ctx: Context): String =
        ctx.getSharedPreferences("kam", Context.MODE_PRIVATE)
            .getString("server_url", null)?.takeIf { it.isNotBlank() }?.trimEnd('/')
            ?: BuildConfig.KAM_URL

    private fun req(ctx: Context, path: String): Request.Builder =
        Request.Builder().url(baseUrl(ctx) + path)
            .header("Authorization", "Bearer ${BuildConfig.KAM_TOKEN}")

    private fun exec(r: Request): String =
        http.newCall(r).execute().use { resp ->
            val body = resp.body.string()
            if (!resp.isSuccessful) throw RuntimeException("sunucu ${resp.code}")
            body
        }

    fun liveToken(ctx: Context, locked: Boolean = false): JSONObject =
        JSONObject(exec(req(ctx, "/live/token")
            .post(JSONObject().put("kilitli", locked).put("telefon_araclari", phoneDecls(locked))
                .toString().toRequestBody(JSON)).build()))

    fun phoneDecls(locked: Boolean): JSONArray {
        val all = PhoneTools.declarations
        if (!locked) return all
        return JSONArray((0 until all.length()).map { all.getJSONObject(it) }
            .filter { it.getString("name") in PhoneTools.LOCKED_OK })
    }

    fun callTool(ctx: Context, name: String, args: JSONObject): JSONObject {
        val body = JSONObject().put("name", name).put("args", args).toString().toRequestBody(JSON)
        return try {
            JSONObject(exec(req(ctx, "/tools/call").post(body).build()))
        } catch (e: Exception) {
            JSONObject().put("error", "sunucuya ulasilamadi: ${e.message}")
        }
    }

    fun alarms(ctx: Context): JSONArray = JSONArray(exec(req(ctx, "/alarms").get().build()))

    fun ackAlarm(ctx: Context, id: String, method: String, saglik: JSONObject? = null) {
        val body = JSONObject().put("id", id).put("yontem", method).apply { saglik?.let { put("saglik", it) } }
            .toString().toRequestBody(JSON)
        runCatching { exec(req(ctx, "/alarms/ack").post(body).build()) }
    }

    fun voiceTurn(ctx: Context, body: JSONObject): JSONObject =
        JSONObject(exec(req(ctx, "/voice/turn").post(body.toString().toRequestBody(JSON)).build()))

    fun events(ctx: Context, since: Double): JSONArray =
        JSONArray(exec(req(ctx, "/events?since=$since").get().build()))

    /** Konusma yazisi sunucuda saklanir (KAM'in hafizasi; sadece kullanicinin sunucusu). */
    fun transcript(ctx: Context, who: String, text: String) {
        val body = JSONObject().put("kim", who).put("metin", text).toString().toRequestBody(JSON)
        http.newCall(req(ctx, "/app/transcript").post(body).build()).enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {}
            override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) { response.close() }
        })
    }

    /** Teshis: olayi sunucu gunlugune yaz (arka planda, hata yutulur). */
    /** Saglik ozetini sunucuya birak (sabah ozeti icin). */
    fun health(ctx: Context, h: JSONObject) {
        if (h.has("hata")) return
        http.newCall(req(ctx, "/app/saglik").post(h.toString().toRequestBody(JSON)).build()).enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {}
            override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) { response.close() }
        })
    }

    fun movement(ctx: Context, j: JSONObject) {
        runCatching { http.newCall(req(ctx, "/app/hareket").post(j.toString().toRequestBody(JSON)).build()).execute().close() }
    }

    fun usage(ctx: Context, u: JSONObject) {
        http.newCall(req(ctx, "/app/usage").post(u.toString().toRequestBody(JSON)).build()).enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {}
            override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) { response.close() }
        })
    }

    fun log(ctx: Context, msg: String) {
        android.util.Log.i("KAM", msg)
        val body = JSONObject().put("m", "${android.os.Build.MODEL}/A${android.os.Build.VERSION.SDK_INT}: $msg")
            .toString().toRequestBody(JSON)
        http.newCall(req(ctx, "/app/log").post(body).build()).enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {}
            override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) { response.close() }
        })
    }

    /** Yakalanmamis hatayi cokmeden once sunucuya yaz (teshis). */
    fun installCrashLogger(ctx: Context) {
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        if (prev is CrashLogger) return
        Thread.setDefaultUncaughtExceptionHandler(CrashLogger(ctx.applicationContext, prev))
    }

    private class CrashLogger(val ctx: Context, val prev: Thread.UncaughtExceptionHandler?) :
        Thread.UncaughtExceptionHandler {
        override fun uncaughtException(t: Thread, e: Throwable) {
            val trace = android.util.Log.getStackTraceString(e).lines().take(8).joinToString(" | ")
            val th = Thread {
                runCatching {
                    val body = JSONObject().put("m", "${android.os.Build.MODEL}: COKME [${t.name}] $trace")
                        .toString().toRequestBody(JSON)
                    http.newCall(req(ctx, "/app/log").post(body).build()).execute().close()
                }
            }
            th.start(); th.join(3000)
            prev?.uncaughtException(t, e)
        }
    }

    fun health(ctx: Context): Boolean =
        runCatching { exec(Request.Builder().url(baseUrl(ctx) + "/health").build()).contains("ok") }
            .getOrDefault(false)
}
