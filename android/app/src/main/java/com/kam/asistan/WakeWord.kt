package com.kam.asistan

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import java.nio.FloatBuffer

/**
 * openWakeWord "hey jarvis" (telefonda, internetsiz). Mac'teki Python surumuyle birebir ayni akis:
 * 80 ms (1280 ornek) parca -> mel (son 1760 ornek, /10+2) -> son 76 mel karesi -> 96'lik gomme
 * -> son 16 gomme -> skor 0..1.
 */
class WakeWord(ctx: Context) : AutoCloseable {
    companion object {
        const val CHUNK = 1280; private const val RAW = 1760
        /** Kullaniciya gosterilen uyanma sozu ve modeli ("Hey KAM" modeli egitilince ikisi birlikte degisir). */
        const val PHRASE = "Hey Jarvis"
        const val MODEL = "hey_jarvis_v0.1.onnx"
    }

    private val env = OrtEnvironment.getEnvironment()
    private fun load(ctx: Context, name: String): OrtSession {
        val opts = OrtSession.SessionOptions().apply { setIntraOpNumThreads(1); setInterOpNumThreads(1) }
        return env.createSession(ctx.assets.open(name).use { it.readBytes() }, opts)
    }
    private val mel = load(ctx, "melspectrogram.onnx")
    private val emb = load(ctx, "embedding_model.onnx")
    private val ww = load(ctx, MODEL)

    private val raw = ShortArray(RAW)
    private var rawFill = 0
    private val melBuf = Array(76) { FloatArray(32) { 1f } }
    private val feats = ArrayDeque<FloatArray>()

    fun reset() {
        rawFill = 0
        for (r in melBuf) r.fill(1f)
        feats.clear()
    }

    /** chunk: tam 1280 ornek 16 kHz PCM. Donus: skor (ilk ~1.3 sn 0). */
    fun step(chunk: ShortArray): Float {
        // ham tampon: son 1760 ornek
        System.arraycopy(raw, CHUNK, raw, 0, RAW - CHUNK)
        System.arraycopy(chunk, 0, raw, RAW - CHUNK, CHUNK)
        rawFill = minOf(RAW, rawFill + CHUNK)
        val n = rawFill
        val input = FloatArray(n) { raw[RAW - n + it].toFloat() }

        OnnxTensor.createTensor(env, FloatBuffer.wrap(input), longArrayOf(1, n.toLong())).use { t ->
            mel.run(mapOf(mel.inputNames.first() to t)).use { r ->
                @Suppress("UNCHECKED_CAST")
                val out = (r[0].value as Array<Array<Array<FloatArray>>>)[0][0] // [kare][32]
                for (frame in out) {
                    for (i in 0 until 75) System.arraycopy(melBuf[i + 1], 0, melBuf[i], 0, 32)
                    for (j in 0 until 32) melBuf[75][j] = frame[j] / 10f + 2f
                }
            }
        }

        val flat = FloatArray(76 * 32)
        for (i in 0 until 76) System.arraycopy(melBuf[i], 0, flat, i * 32, 32)
        OnnxTensor.createTensor(env, FloatBuffer.wrap(flat), longArrayOf(1, 76, 32, 1)).use { t ->
            emb.run(mapOf(emb.inputNames.first() to t)).use { r ->
                @Suppress("UNCHECKED_CAST")
                val e = (r[0].value as Array<Array<Array<FloatArray>>>)[0][0][0]
                feats.addLast(e.copyOf())
                if (feats.size > 16) feats.removeFirst()
            }
        }
        if (feats.size < 16) return 0f

        val f = FloatArray(16 * 96)
        feats.forEachIndexed { i, v -> System.arraycopy(v, 0, f, i * 96, 96) }
        OnnxTensor.createTensor(env, FloatBuffer.wrap(f), longArrayOf(1, 16, 96)).use { t ->
            ww.run(mapOf(ww.inputNames.first() to t)).use { r ->
                @Suppress("UNCHECKED_CAST")
                return (r[0].value as Array<FloatArray>)[0][0]
            }
        }
    }

    override fun close() {
        runCatching { mel.close(); emb.close(); ww.close() }
    }
}
