package com.jarvis.assistant.accessibility

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Switches Wi-Fi, mobile data, Bluetooth, airplane mode and similar on or off without any AI model and without internet.
 * Android does not let apps flip these directly, so Jarvis does what a person would: opens the quick-settings panel (or the
 * internet panel for Wi-Fi and mobile data), finds the switch by its label and taps it, then checks that it changed.
 * Call from a background thread, with the phone unlocked.
 */
object SystemToggles {
    class Outcome(val handled: Boolean, val ok: Boolean, val message: String)

    private val TILES = mapOf(
        "bluetooth" to listOf("bluetooth"),
        "airplane" to listOf("airplane mode", "flight mode", "aeroplane mode", "airplane"),
        "hotspot" to listOf("hotspot", "mobile hotspot"),
        "location" to listOf("location"),
        "dnd" to listOf("do not disturb", "don't disturb", "dnd"),
        "rotate" to listOf("auto-rotate", "auto rotate", "rotation"),
        "batterysaver" to listOf("battery saver", "power saving"),
        "dark" to listOf("dark theme", "dark mode"),
        "nfc" to listOf("nfc"),
        "data" to listOf("mobile data", "cellular data", "data saver"),
    )
    private val PANEL_ROWS = mapOf(
        "wifi" to listOf("Wi-Fi", "WiFi", "Wi‑Fi"),
        "data" to listOf("Mobile data", "Cellular data", "Mobile network"),
    )
    private val NAMES = mapOf(
        "wifi" to "Wi-Fi", "data" to "Mobile data", "bluetooth" to "Bluetooth", "airplane" to "Airplane mode", "hotspot" to "Hotspot",
        "location" to "Location", "dnd" to "Do Not Disturb", "rotate" to "Auto-rotate", "batterysaver" to "Battery Saver",
        "dark" to "Dark theme", "nfc" to "NFC",
    )

    fun supports(page: String) = page in TILES || page in PANEL_ROWS

    /** Turns [page] on or off ([on] = null flips it). Never throws: any problem is logged and reported as "not handled". */
    fun set(svc: JarvisAccessibilityService, page: String, on: Boolean?): Outcome {
        val name = NAMES[page] ?: page
        val result = try {
            waitUnlocked(svc, 4000)
            var r = if (page in PANEL_ROWS) viaPanel(svc, page, on) else viaQuickSettings(svc, page, on)
            // Newer phones show the SIM's name instead of "Mobile data" in the internet panel: look in the SIM settings, then the tiles.
            if (r == Result.NOT_FOUND && page == "data") r = viaSimSettings(svc, on)
            if (r == Result.NOT_FOUND && page == "data") r = viaQuickSettings(svc, page, on)
            r
        } catch (e: Exception) {
            com.jarvis.assistant.util.DiagLog.add("toggle", "$page failed: ${e.javaClass.simpleName}: ${e.message}")
            Result.NOT_FOUND
        }
        com.jarvis.assistant.util.DiagLog.add("toggle", "$page -> $result")
        return when (result) {
            Result.ALREADY -> Outcome(true, true, "$name is already ${if (on == false) "off" else "on"}.")
            Result.CHANGED -> Outcome(true, true, "$name is now ${if (on == false) "off" else if (on == true) "on" else "switched"}.")
            Result.NOT_FOUND -> Outcome(false, false, "")
            Result.FAILED -> Outcome(true, false, "I tapped $name but it didn't change. Android may need you to confirm it.")
        }
    }

    /** After unlocking, Android takes a moment to report the phone as unlocked; wait for it (the tap helpers refuse to act on a locked phone). */
    private fun waitUnlocked(svc: JarvisAccessibilityService, timeoutMs: Long) {
        val km = svc.getSystemService(android.app.KeyguardManager::class.java)
        val end = SystemClock.elapsedRealtime() + timeoutMs
        while (km.isKeyguardLocked && SystemClock.elapsedRealtime() < end) Thread.sleep(150)
        Thread.sleep(300)
    }

    /** Writes what is on the screen (text, description, whether it is a switch, and its state) to the diagnostic log, to learn a phone's layout. */
    private fun dump(svc: JarvisAccessibilityService, where: String) {
        val lines = roots(svc).flatMap { descendants(it, 120) }.mapNotNull { n ->
            val t = (n.text ?: n.contentDescription)?.toString()?.take(40)
            if (t.isNullOrBlank() && !n.isCheckable) null else "${t.orEmpty()}${if (n.isCheckable) "[switch ${if (n.isChecked) "on" else "off"}]" else ""}${if (n.isClickable) "*" else ""}"
        }
        com.jarvis.assistant.util.DiagLog.add("toggle", "screen at $where: " + lines.take(45).joinToString(" | "))
    }

    /** A switch in the internet panel that is not the Wi-Fi one (so it is the mobile data one), found by what is around it. */
    private fun nonWifiSwitch(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val switches = descendants(root).filter { it.isCheckable }
        for (sw in switches) {
            var row: AccessibilityNodeInfo? = sw
            var context = ""
            repeat(3) { row = row?.parent; context = row?.let { r -> descendants(r, 30).mapNotNull { n -> (n.text ?: n.contentDescription)?.toString() }.joinToString(" ").lowercase() }.orEmpty() }
            if (!Regex("wi-?fi|wlan|hotspot|bluetooth|airplane").containsMatchIn(context)) return sw
        }
        return null
    }

    /** Settings > Network > SIMs: open it, step into the SIM if needed, and flip "Mobile data". */
    private fun viaSimSettings(svc: JarvisAccessibilityService, on: Boolean?): Result {
        val opened = runCatching { svc.launch(Intent(Settings.ACTION_NETWORK_OPERATOR_SETTINGS)) }.getOrDefault(false) ||
            runCatching { svc.launch(Intent(Settings.ACTION_WIRELESS_SETTINGS)) }.getOrDefault(false)
        if (!opened) return Result.NOT_FOUND
        val labels = listOf("Mobile data", "Cellular data", "Use mobile data", "Data")
        repeat(3) {
            val sw = waitFor(2500) { roots(svc).firstNotNullOfOrNull { switchForLabel(it, labels.take(3)) } }
            if (sw != null) {
                val out = flip(svc, sw, on)
                Thread.sleep(250)
                svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                return out
            }
            // not on this page: step into the SIM or mobile network entry
            val entry = roots(svc).firstNotNullOfOrNull { r ->
                descendants(r).firstOrNull { n ->
                    val l = label(n)
                    n.isClickable && Regex("^(sims?|mobile network|cellular network|sim cards?)\\b").containsMatchIn(l)
                } ?: descendants(r).firstOrNull { n -> n.isClickable && Regex("jio|airtel|vodafone|vi\\b|bsnl|idea|sim").containsMatchIn(label(n)) }
            }
            if (entry == null) { dump(svc, "SIM settings"); svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK); return Result.NOT_FOUND }
            svc.clickNodeOrCenter(entry)
            Thread.sleep(900)
        }
        dump(svc, "SIM settings (after steps)")
        svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
        return Result.NOT_FOUND
    }

    private enum class Result { ALREADY, CHANGED, NOT_FOUND, FAILED }

    // ---- Wi-Fi and mobile data: Android's internet panel ----

    private fun viaPanel(svc: JarvisAccessibilityService, page: String, on: Boolean?): Result {
        if (Build.VERSION.SDK_INT < 29) return Result.NOT_FOUND // the internet panel starts with Android 10
        val labels = PANEL_ROWS.getValue(page)
        val opened = svc.launch(Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY))
        if (!opened) return Result.NOT_FOUND
        val switch = waitFor(4000) { roots(svc).firstNotNullOfOrNull { switchForLabel(it, labels) ?: if (page == "data") nonWifiSwitch(it) else null } } ?: run {
            dump(svc, "internet panel")
            svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
            return Result.NOT_FOUND
        }
        val outcome = flip(svc, switch, on)
        Thread.sleep(300)
        svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
        return outcome
    }

    // ---- Everything else: quick-settings tiles ----

    private fun viaQuickSettings(svc: JarvisAccessibilityService, page: String, on: Boolean?): Result {
        val labels = TILES[page] ?: return Result.NOT_FOUND
        if (!svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS)) return Result.NOT_FOUND
        Thread.sleep(500)
        var tile: AccessibilityNodeInfo? = null
        for (attempt in 0..2) {
            tile = waitFor(if (attempt == 0) 2500 else 900) { roots(svc).firstNotNullOfOrNull { tileForLabel(it, labels) } }
            if (tile != null) break
            svc.swipeAcross() // the tile may be on the next page
        }
        if (tile == null) {
            svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
            return Result.NOT_FOUND
        }
        val outcome = flip(svc, tile, on)
        Thread.sleep(250)
        svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
        return outcome
    }

    /** Taps [node] unless it is already in the wanted state, then checks the state again. */
    private fun flip(svc: JarvisAccessibilityService, node: AccessibilityNodeInfo, on: Boolean?): Result {
        val before = stateOf(node)
        if (on != null && before == on) return Result.ALREADY
        if (!svc.clickNodeOrCenter(node)) return Result.FAILED
        if (on == null || before == null) return Result.CHANGED
        Thread.sleep(700)
        node.refresh()
        val after = stateOf(node)
        // Some switches report their state late: a tap that Android accepted is counted as done when the state can't be read.
        return if (after == null || after == on) Result.CHANGED else Result.FAILED
    }

    /** true = on, false = off, null = can't tell. */
    private fun stateOf(node: AccessibilityNodeInfo): Boolean? {
        if (node.isCheckable) return node.isChecked
        val described = buildString {
            if (Build.VERSION.SDK_INT >= 30) append(node.stateDescription ?: "")
            append(' ').append(node.contentDescription ?: "").append(' ').append(node.text ?: "")
        }.lowercase()
        val words = described.split(Regex("[^a-z]+")).toSet()
        return when {
            "off" in words || "disabled" in words -> false
            "on" in words || "enabled" in words -> true
            else -> null
        }
    }

    // ---- Finding things on screen ----

    private fun roots(svc: JarvisAccessibilityService): List<AccessibilityNodeInfo> =
        (svc.windows.mapNotNull { it.root } + listOfNotNull(svc.rootInActiveWindow)).distinct()

    private fun waitFor(timeoutMs: Long, find: () -> AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        val end = SystemClock.elapsedRealtime() + timeoutMs
        while (true) {
            find()?.let { return it }
            if (SystemClock.elapsedRealtime() >= end) return null
            Thread.sleep(150)
        }
    }

    private fun descendants(root: AccessibilityNodeInfo, limit: Int = 600): List<AccessibilityNodeInfo> {
        val out = ArrayList<AccessibilityNodeInfo>()
        val queue = ArrayDeque<AccessibilityNodeInfo>().apply { add(root) }
        while (queue.isNotEmpty() && out.size < limit) {
            val n = queue.removeFirst()
            out += n
            for (i in 0 until n.childCount) n.getChild(i)?.let { queue.addLast(it) }
        }
        return out
    }

    private fun label(n: AccessibilityNodeInfo) = (n.text ?: n.contentDescription)?.toString()?.lowercase().orEmpty()

    /** A quick-settings tile: its description starts with the label ("Bluetooth, Off") and it can be tapped. */
    private fun tileForLabel(root: AccessibilityNodeInfo, labels: List<String>): AccessibilityNodeInfo? =
        descendants(root).firstOrNull { n ->
            val text = (n.contentDescription?.toString() ?: n.text?.toString()).orEmpty().lowercase()
            (n.isClickable || n.isCheckable) && labels.any { text == it || text.startsWith("$it,") || text.startsWith("$it.") || text.startsWith("$it ") }
        }

    /** The on/off switch in the row titled with one of [labels]: the title itself if it is the switch, otherwise one near it. */
    private fun switchForLabel(root: AccessibilityNodeInfo, labels: List<String>): AccessibilityNodeInfo? {
        val title = descendants(root).firstOrNull { n ->
            val l = label(n)
            labels.any { it.lowercase() == l }
        } ?: return null
        if (title.isCheckable) return title
        var row: AccessibilityNodeInfo? = title
        repeat(4) {
            row = row?.parent ?: return null
            descendants(row!!, 40).firstOrNull { it.isCheckable }?.let { return it }
        }
        return null
    }
}
