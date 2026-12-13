package com.kam.asistan

import android.content.Context

/** Sesli konusma: ucuz mod (telefon ses tanima + metin modeli + telefon sesi) ya da canli mod (Gemini Live). */
interface Talk {
    fun start()
    fun stop(reason: String = "Bitti")

    companion object {
        fun live(ctx: Context) = ctx.getSharedPreferences("kam", Context.MODE_PRIVATE).getString("mode", "ucuz") == "canli"
        fun setLive(ctx: Context, on: Boolean) =
            ctx.getSharedPreferences("kam", Context.MODE_PRIVATE).edit().putString("mode", if (on) "canli" else "ucuz").apply()

        fun create(ctx: Context, opening: String?, l: LiveSession.Listener, locked: Boolean = false): Talk =
            if (live(ctx)) LiveSession(ctx, opening, l, locked) else CheapSession(ctx, opening, l, locked)
    }
}
