package com.jarvis.assistant.ui

import android.app.Activity
import android.app.KeyguardManager
import android.os.Bundle

/**
 * An invisible screen that asks Android to dismiss the lock screen. For a plain swipe lock that unlocks the phone; for a PIN it
 * shows the PIN pad (which Jarvis then types on, if the person saved their PIN, or the person types themselves).
 */
class UnlockActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        getSystemService(android.app.NotificationManager::class.java).cancel(com.jarvis.assistant.service.JarvisService.WAKE_NOTIFICATION_ID)
        if (android.os.Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        }
        val keyguard = getSystemService(KeyguardManager::class.java)
        keyguard.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
            override fun onDismissSucceeded() = finish()
            override fun onDismissCancelled() = finish()
            override fun onDismissError() = finish()
        })
    }
}
