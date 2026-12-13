package com.kam.asistan

import android.app.Activity
import android.app.KeyguardManager
import android.os.Bundle

/** Kilit ekraninin ustunde acilir, sistemden kilit acma ister (parmak izi/yuz/PIN). */
class UnlockActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        val km = getSystemService(KeyguardManager::class.java)
        if (!km.isKeyguardLocked) { WakeService.instance?.onUnlocked(); finish(); return }
        km.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
            override fun onDismissSucceeded() { WakeService.instance?.onUnlocked(); finish() }
            override fun onDismissCancelled() { finish() }
            override fun onDismissError() { finish() }
        })
    }
}
