package com.kam.asistan

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.util.Base64
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Konusmaci tanima (telefonda, internetsiz): CAM++ (3D-Speaker, VoxCeleb) 512 boyutlu ses izi.
 * Ozellik cikarimi sherpa-onnx/kaldi fbank ile birebir (Mac'te dogrulandi, benzerlik 1.0000):
 * 25 ms pencere, 10 ms kayma, snip_edges=false, DC cikar, on vurgu 0.97, povey penceresi, 512 FFT,
 * 80 mel (20 Hz - 7600 Hz), log; sonra zaman ekseninde ortalama cikar. Ornekler [-1, 1].
 */
object SpeakerId {
    private const val L = 400
    private const val SH = 160
    private const val NFFT = 512
    private const val NMEL = 80
    const val THRESHOLD = 0.40f

    private var session: OrtSession? = null
    private val env by lazy { OrtEnvironment.getEnvironment() }
    private val window = DoubleArray(L) { (0.5 - 0.5 * cos(2 * PI * it / (L - 1))).pow(0.85) }
    private val banks: Array<DoubleArray> by lazy { melBanks() }

    private fun model(ctx: Context): OrtSession = session ?: synchronized(this) {
        session ?: env.createSession(ctx.assets.open("campplus.onnx").use { it.readBytes() },
            OrtSession.SessionOptions().apply { setIntraOpNumThreads(2) }).also { session = it }
    }

    private fun mel(f: Double) = 1127.0 * ln(1.0 + f / 700.0)

    private fun melBanks(): Array<DoubleArray> {
        val lo = mel(20.0); val hi = mel(8000.0 - 400.0)
        val d = (hi - lo) / (NMEL + 1)
        return Array(NMEL) { m ->
            val l = lo + m * d; val c = lo + (m + 1) * d; val r = lo + (m + 2) * d
            DoubleArray(NFFT / 2 + 1) { k ->
                if (k >= NFFT / 2) 0.0 else {
                    val mf = mel(16000.0 * k / NFFT)
                    if (mf > l && mf < r) (if (mf <= c) (mf - l) / (c - l) else (r - mf) / (r - c)) else 0.0
                }
            }
        }
    }

    /** Yerinde karmasik FFT (n = 2^k). */
    private fun fft(re: DoubleArray, im: DoubleArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) { var t = re[i]; re[i] = re[j]; re[j] = t; t = im[i]; im[i] = im[j]; im[j] = t }
        }
        var len = 2
        while (len <= n) {
            val ang = -2 * PI / len
            val wr = cos(ang); val wi = kotlin.math.sin(ang)
            var i = 0
            while (i < n) {
                var cr = 1.0; var ci = 0.0
                for (k in 0 until len / 2) {
                    val ar = re[i + k + len / 2] * cr - im[i + k + len / 2] * ci
                    val ai = re[i + k + len / 2] * ci + im[i + k + len / 2] * cr
                    re[i + k + len / 2] = re[i + k] - ar; im[i + k + len / 2] = im[i + k] - ai
                    re[i + k] += ar; im[i + k] += ai
                    val ncr = cr * wr - ci * wi; ci = cr * wi + ci * wr; cr = ncr
                }
                i += len
            }
            len = len shl 1
        }
    }

    fun fbank(x: FloatArray): Array<FloatArray> {
        val n = x.size
        val nf = (n + SH / 2) / SH
        val eps = 1.1920929e-07
        val out = Array(nf) { FloatArray(NMEL) }
        val f = DoubleArray(L)
        val re = DoubleArray(NFFT); val im = DoubleArray(NFFT)
        for (i in 0 until nf) {
            val st = i * SH + SH / 2 - L / 2
            var mean = 0.0
            for (t in 0 until L) {
                var idx = st + t
                if (idx < 0) idx = -idx - 1
                if (idx >= n) idx = 2 * n - idx - 1
                f[t] = x[idx.coerceIn(0, n - 1)].toDouble(); mean += f[t]
            }
            mean /= L
            for (t in 0 until L) f[t] -= mean
            for (t in L - 1 downTo 1) f[t] -= 0.97 * f[t - 1]
            f[0] -= 0.97 * f[0]
            re.fill(0.0); im.fill(0.0)
            for (t in 0 until L) re[t] = f[t] * window[t]
            fft(re, im)
            for (m in 0 until NMEL) {
                var e = 0.0
                val b = banks[m]
                for (k in 0..NFFT / 2) if (b[k] != 0.0) e += b[k] * (re[k] * re[k] + im[k] * im[k])
                out[i][m] = ln(max(e, eps)).toFloat()
            }
        }
        // global ortalama cikar
        for (m in 0 until NMEL) {
            var s = 0.0
            for (i in 0 until nf) s += out[i][m]
            val mu = (s / max(nf, 1)).toFloat()
            for (i in 0 until nf) out[i][m] -= mu
        }
        return out
    }

    /** 16 kHz PCM -> birim uzunlukta 512'lik ses izi. */
    fun embed(ctx: Context, pcm: ShortArray): FloatArray {
        val x = FloatArray(pcm.size) { pcm[it] / 32768f }
        val feats = fbank(x)
        val flat = FloatArray(feats.size * NMEL)
        feats.forEachIndexed { i, row -> System.arraycopy(row, 0, flat, i * NMEL, NMEL) }
        val m = model(ctx)
        OnnxTensor.createTensor(env, FloatBuffer.wrap(flat), longArrayOf(1, feats.size.toLong(), NMEL.toLong())).use { t ->
            m.run(mapOf(m.inputNames.first() to t)).use { r ->
                @Suppress("UNCHECKED_CAST")
                return normalize((r[0].value as Array<FloatArray>)[0])
            }
        }
    }

    private fun normalize(v: FloatArray): FloatArray {
        var s = 0.0; for (a in v) s += a * a
        val n = sqrt(s).toFloat().coerceAtLeast(1e-9f)
        return FloatArray(v.size) { v[it] / n }
    }

    fun cosine(a: FloatArray, b: FloatArray): Float { var s = 0f; for (i in a.indices) s += a[i] * b[i]; return s }

    /** Sesli kismi kirp: enerjisi esigin ustundeki 80 ms parcalarin ilkinden sonuncusuna. */
    fun trim(pcm: ShortArray): ShortArray {
        val c = 1280
        val rms = (0 until pcm.size / c).map { k ->
            var s = 0.0; for (i in k * c until (k + 1) * c) s += pcm[i].toDouble() * pcm[i]; sqrt(s / c)
        }
        if (rms.isEmpty()) return pcm
        val thr = max(300.0, (rms.maxOrNull() ?: 0.0) * 0.12)
        val a = rms.indexOfFirst { it > thr }; val b = rms.indexOfLast { it > thr }
        if (a < 0) return pcm
        val s = max(0, (a - 2) * c); val e = minOf(pcm.size, (b + 3) * c)
        return pcm.copyOfRange(s, e)
    }

    // ------------------------------------------------------------ kayitli ses izi
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("kam", Context.MODE_PRIVATE)

    fun enrolled(ctx: Context): FloatArray? {
        val b = prefs(ctx).getString("voiceprint", null) ?: return null
        val bb = ByteBuffer.wrap(Base64.decode(b, Base64.DEFAULT)).order(ByteOrder.LITTLE_ENDIAN)
        return FloatArray(bb.remaining() / 4) { bb.float }
    }

    fun save(ctx: Context, embs: List<FloatArray>) {
        val mean = FloatArray(embs[0].size)
        for (e in embs) for (i in e.indices) mean[i] += e[i] / embs.size
        val v = normalize(mean)
        val bb = ByteBuffer.allocate(v.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        v.forEach { bb.putFloat(it) }
        prefs(ctx).edit().putString("voiceprint", Base64.encodeToString(bb.array(), Base64.NO_WRAP)).apply()
    }

    fun clear(ctx: Context) = prefs(ctx).edit().remove("voiceprint").apply()

    /** null: kayit yok. Yoksa benzerlik (0..1). */
    fun score(ctx: Context, pcm: ShortArray): Float? {
        val ref = enrolled(ctx) ?: return null
        return cosine(ref, embed(ctx, trim(pcm)))
    }
}
