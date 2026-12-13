package com.kam.asistan

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * WhatsApp'ta gonder tusuna basar; SADECE KAM bir mesaji sesli onayla hazirladiysa (60 sn icinde, bir kez).
 * Ayrica kullanici sesle isterse o anki ekrani okur / bir dugmeye basar / yazar (tehlikeli dugmeler onayla).
 */
class KamAccessibility : AccessibilityService() {

    companion object {
        private const val WINDOW_MS = 60_000L
        @Volatile var instance: KamAccessibility? = null

        /** Tehlikeli dugmeler: bunlara basmak icin kullanicinin sesli onayi gerekir. */
        val RISKY = Regex("(?i)g[oö]nder|send|sil|delete|kald[iı]r|remove|[oö]de|pay|sat[iı]n|buy|sipari[sş]|order|" +
            "onayla|confirm|payla[sş]|share|yay[iı]nla|post|abone|subscribe|transfer|havale|eft|[cç][iı]k[iı][sş]|logout|" +
            "sign out|engelle|block|bildir|report|ara$|call")

        private fun svc() = instance ?: throw IllegalStateException(
            "Erisilebilirlik izni kapali. Kullaniciya: KAM uygulamasinda 'WhatsApp otomatik gonder / ekran kontrolu' dugmesinden acmasini soyle.")

        private fun ok(m: String) = org.json.JSONObject().put("sonuc", m)

        fun readScreen(): org.json.JSONObject {
            val s = svc()
            val root = s.rootInActiveWindow ?: return ok("Ekran okunamadi")
            val lines = ArrayList<String>()
            fun walk(n: AccessibilityNodeInfo, depth: Int) {
                if (depth > 40 || lines.size > 150) return
                if (!n.isVisibleToUser) return
                val t = (n.text ?: n.contentDescription)?.toString()?.trim().orEmpty()
                if (t.isNotEmpty() && t.length < 400) {
                    val mark = when { n.isEditable -> "[yazi alani] "; n.isClickable -> "[dugme] "; else -> "" }
                    val line = mark + t.replace('\n', ' ')
                    if (lines.lastOrNull() != line) lines += line
                }
                for (i in 0 until n.childCount) n.getChild(i)?.let { walk(it, depth + 1) }
            }
            walk(root, 0)
            return org.json.JSONObject().put("uygulama", root.packageName?.toString())
                .put("ekran", lines.joinToString("\n").take(4000))
        }

        private fun clickable(n: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            var c = n; var k = 0
            while (c != null && !c.isClickable && k++ < 6) c = c.parent
            return c
        }

        fun click(label: String, approved: Boolean): org.json.JSONObject {
            val s = svc()
            if (RISKY.containsMatchIn(label) && !approved)
                return ok("ENGELLENDI: '$label' tehlikeli bir dugme. Kullaniciya ne olacagini soyle, 'evet' derse onaylandi=true ile tekrar cagir.")
            val root = s.rootInActiveWindow ?: return ok("Ekran okunamadi")
            val want = label.trim().lowercase()
            var best: AccessibilityNodeInfo? = null; var bestScore = 0
            fun walk(n: AccessibilityNodeInfo, d: Int) {
                if (d > 40 || !n.isVisibleToUser) return
                val t = (n.text ?: n.contentDescription)?.toString()?.trim()?.lowercase().orEmpty()
                val sc = when { t.isEmpty() -> 0; t == want -> 3; t.startsWith(want) -> 2; t.contains(want) -> 1; else -> 0 }
                if (sc > bestScore) { best = n; bestScore = sc }
                for (i in 0 until n.childCount) n.getChild(i)?.let { walk(it, d + 1) }
            }
            walk(root, 0)
            val target = clickable(best) ?: return ok("Ekranda '$label' bulunamadi. Once ekrani_oku ile neler oldugunu bak.")
            val hit = (target.text ?: target.contentDescription ?: best?.text ?: label).toString()
            if (RISKY.containsMatchIn(hit) && !approved)
                return ok("ENGELLENDI: bulunan dugme '$hit' tehlikeli. Kullaniciya sor, evet derse onaylandi=true ile tekrar cagir.")
            return ok(if (target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) "'$hit' tiklandi" else "Tiklanamadi")
        }

        fun type(text: String): org.json.JSONObject {
            val s = svc()
            val root = s.rootInActiveWindow ?: return ok("Ekran okunamadi")
            val field = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable }
                ?: run {
                    var f: AccessibilityNodeInfo? = null
                    fun walk(n: AccessibilityNodeInfo, d: Int) {
                        if (f != null || d > 40) return
                        if (n.isEditable && n.isVisibleToUser) { f = n; return }
                        for (i in 0 until n.childCount) n.getChild(i)?.let { walk(it, d + 1) }
                    }
                    walk(root, 0); f
                } ?: return ok("Ekranda yazi alani yok")
            val b = android.os.Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
            field.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            return ok(if (field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b)) "Yazildi (henuz gonderilmedi)" else "Yazilamadi")
        }

        fun nav(action: String): org.json.JSONObject {
            val s = svc()
            val done = when (action) {
                "geri" -> s.performGlobalAction(GLOBAL_ACTION_BACK)
                "ana_ekran" -> s.performGlobalAction(GLOBAL_ACTION_HOME)
                "son_uygulamalar" -> s.performGlobalAction(GLOBAL_ACTION_RECENTS)
                "asagi", "yukari" -> {
                    val root = s.rootInActiveWindow
                    var sc: AccessibilityNodeInfo? = null
                    fun walk(n: AccessibilityNodeInfo, d: Int) {
                        if (sc != null || d > 40) return
                        if (n.isScrollable && n.isVisibleToUser) { sc = n; return }
                        for (i in 0 until n.childCount) n.getChild(i)?.let { walk(it, d + 1) }
                    }
                    root?.let { walk(it, 0) }
                    sc?.performAction(if (action == "asagi") AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                        else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) ?: false
                }
                else -> false
            }
            return ok(if (done) "Tamam" else "Yapilamadi")
        }

        fun armSend(ctx: Context, text: String) {
            ctx.getSharedPreferences("kam", Context.MODE_PRIVATE).edit()
                .putLong("wa_send_at", System.currentTimeMillis()).putString("wa_send_text", text).apply()
        }

        fun enabled(ctx: Context): Boolean {
            val s = android.provider.Settings.Secure.getString(ctx.contentResolver,
                android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
            return s.contains("${ctx.packageName}/") && s.contains("KamAccessibility")
        }
    }

    override fun onServiceConnected() { instance = this }
    override fun onUnbind(intent: android.content.Intent?): Boolean { instance = null; return super.onUnbind(intent) }

    override fun onAccessibilityEvent(e: AccessibilityEvent?) {
        val p = getSharedPreferences("kam", MODE_PRIVATE)
        val at = p.getLong("wa_send_at", 0)
        if (at == 0L) return
        if (System.currentTimeMillis() - at > WINDOW_MS) { p.edit().remove("wa_send_at").apply(); return }
        val root = rootInActiveWindow ?: return
        val pkg = root.packageName?.toString() ?: return
        if (!pkg.startsWith("com.whatsapp")) return
        val want = p.getString("wa_send_text", "").orEmpty().trim()
        // Mesaj kutusunda bizim metnimiz var mi? (yanlis sohbete/yanlis metne basmayalim)
        val entry = root.findAccessibilityNodeInfosByViewId("$pkg:id/entry").firstOrNull()
        val typed = entry?.text?.toString()?.trim().orEmpty()
        if (want.isNotEmpty() && typed != want) return
        val send = root.findAccessibilityNodeInfosByViewId("$pkg:id/send").firstOrNull()
            ?: findByDesc(root, listOf("Gönder", "Send"))
            ?: return
        if (send.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            p.edit().remove("wa_send_at").remove("wa_send_text").apply()
            Api.log(this, "WhatsApp mesaji gonderildi (erisilebilirlik)")
        }
    }

    private fun findByDesc(n: AccessibilityNodeInfo, labels: List<String>): AccessibilityNodeInfo? {
        if (n.isClickable && labels.any { n.contentDescription?.toString()?.equals(it, true) == true }) return n
        for (i in 0 until n.childCount) n.getChild(i)?.let { c -> findByDesc(c, labels)?.let { return it } }
        return null
    }

    override fun onInterrupt() {}
}
