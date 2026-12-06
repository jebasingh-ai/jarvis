package com.jarvis.assistant.accessibility

import android.content.Context
import android.os.SystemClock
import android.provider.Settings

/** Whether Jarvis can control the phone right now: switched on in Android's Accessibility settings, and actually connected. */
object PhoneControl {
    /** The switch in Android's Accessibility settings is on for Jarvis (the service may still be a moment away from connecting). */
    fun enabledInAndroid(context: Context): Boolean = runCatching {
        val list = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
        val full = "${context.packageName}/${JarvisAccessibilityService::class.java.name}"
        val short = "${context.packageName}/.accessibility.JarvisAccessibilityService"
        list.split(':').any { it.equals(full, ignoreCase = true) || it.equals(short, ignoreCase = true) }
    }.getOrDefault(false)

    /** Connected and ready to use. */
    val connected: Boolean get() = JarvisAccessibilityService.instance != null

    /** Waits up to [timeoutMs] for the service to connect (it can take a second or two after being switched on or after the app starts). */
    fun await(timeoutMs: Long): JarvisAccessibilityService? {
        val end = SystemClock.elapsedRealtime() + timeoutMs
        while (true) {
            JarvisAccessibilityService.instance?.let { return it }
            if (SystemClock.elapsedRealtime() >= end) return null
            Thread.sleep(150)
        }
    }
}
