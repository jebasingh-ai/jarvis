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

    private fun names(context: Context) = listOf(
        "${context.packageName}/${JarvisAccessibilityService::class.java.name}",
        "${context.packageName}/.accessibility.JarvisAccessibilityService",
    )

    /** Whether Jarvis was given the one-time permission that lets it switch its own phone control off and on again (see the guide). */
    fun canRepair(context: Context): Boolean =
        context.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS) == android.content.pm.PackageManager.PERMISSION_GRANTED

    /**
     * Switches Jarvis's phone control off and on again in Android's settings, which makes Android connect it afresh. This is what a person
     * does by hand when it is "On" but not working (it often happens after the app is updated). Needs the one-time permission; false if
     * Jarvis doesn't have it. Call from a background thread.
     */
    fun repair(context: Context, alsoEnable: Boolean = false): Boolean {
        if (!canRepair(context)) return false
        return runCatching {
            val cr = context.contentResolver
            val mine = names(context)
            val all = Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty().split(':').filter { it.isNotBlank() }
            val others = all.filterNot { c -> mine.any { it.equals(c, ignoreCase = true) } }
            val wasOn = all.size != others.size
            if (wasOn) {
                Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, others.joinToString(":"))
                Thread.sleep(800)
            }
            if (wasOn || alsoEnable) {
                Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, (others + mine.first()).joinToString(":"))
                Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
            }
            com.jarvis.assistant.util.DiagLog.add("a11y", "repaired phone control (was on=$wasOn)")
            true
        }.getOrElse { com.jarvis.assistant.util.DiagLog.add("a11y", "repair failed: ${it.javaClass.simpleName}"); false }
    }

    /** A plain-text status for the "Test" button and the diagnostic log: what Android says, and how the app has been exiting. */
    fun report(context: Context): String {
        val sb = StringBuilder()
        sb.append("Phone control switched on in Android: ").append(if (enabledInAndroid(context)) "yes" else "no").append('\n')
        sb.append("Phone control connected to Jarvis: ").append(if (connected) "yes" else "NO").append('\n')
        sb.append("Self-repair permission (WRITE_SECURE_SETTINGS): ").append(if (canRepair(context)) "granted" else "not granted").append('\n')
        sb.append("Show over other apps: ").append(if (Settings.canDrawOverlays(context)) "yes" else "no").append('\n')
        sb.append("Phone: ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}, Android ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT})\n")
        sb.append("App: ").append(runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull()).append('\n')
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            val exits = runCatching {
                context.getSystemService(android.app.ActivityManager::class.java).getHistoricalProcessExitReasons(context.packageName, 0, 6)
            }.getOrNull().orEmpty()
            if (exits.isNotEmpty()) {
                sb.append("How Jarvis last stopped (newest first):\n")
                val fmt = java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.US)
                exits.forEach { e ->
                    sb.append("  ${fmt.format(java.util.Date(e.timestamp))} ${reasonName(e.reason)} ${e.description.orEmpty().take(80)}\n")
                    if (e.reason == android.app.ApplicationExitInfo.REASON_CRASH_NATIVE) nativeHint(e)?.let { sb.append("    native: ").append(it).append('\n') }
                }
            }
        }
        com.jarvis.assistant.CrashReporter.pending(context)?.let { sb.append("\nLast crash:\n").append(it.take(2500)).append('\n') }
        return sb.toString()
    }

    /** The readable parts of a native crash report (library names, functions, the abort message): enough to tell which library crashed. */
    private fun nativeHint(e: android.app.ApplicationExitInfo): String? = runCatching {
        val bytes = e.traceInputStream?.use { it.readBytes() } ?: return null
        val runs = Regex("[ -~]{8,}").findAll(String(bytes, Charsets.ISO_8859_1)).map { it.value.trim() }
            .filter { it.contains(".so") || it.contains("::") || it.contains("Java_") || it.contains("abort", true) || it.contains("SIGSEGV") || it.contains("sherpa", true) || it.contains("llama", true) || it.contains("onnx", true) }
            .distinct().take(10).toList()
        if (runs.isEmpty()) null else runs.joinToString(" ; ").take(900)
    }.getOrNull()

    private fun reasonName(r: Int) = when (r) {
        android.app.ApplicationExitInfo.REASON_CRASH -> "CRASH"
        android.app.ApplicationExitInfo.REASON_CRASH_NATIVE -> "NATIVE CRASH"
        android.app.ApplicationExitInfo.REASON_ANR -> "NOT RESPONDING"
        android.app.ApplicationExitInfo.REASON_LOW_MEMORY -> "low memory"
        android.app.ApplicationExitInfo.REASON_USER_REQUESTED -> "stopped by user"
        android.app.ApplicationExitInfo.REASON_USER_STOPPED -> "force-stopped"
        android.app.ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "excessive resource use"
        android.app.ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "dependency died"
        android.app.ApplicationExitInfo.REASON_SIGNALED -> "killed"
        android.app.ApplicationExitInfo.REASON_PACKAGE_UPDATED -> "app updated"
        android.app.ApplicationExitInfo.REASON_OTHER -> "other"
        else -> "reason $r"
    }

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
