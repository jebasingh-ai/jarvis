package com.jarvis.assistant.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.PowerManager
import android.graphics.Rect
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.app.KeyguardManager
import com.jarvis.assistant.apps.ScreenItem
import com.jarvis.assistant.apps.YouTubeAction
import com.jarvis.assistant.agent.SensitiveActions
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.annotation.RequiresApi
import com.jarvis.assistant.Settings
import com.jarvis.assistant.service.JarvisService
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The agent's hands and eyes. Android only lets an accessibility service read other apps'
 * screens and inject taps, so every phone action goes through here.
 */
class JarvisAccessibilityService : AccessibilityService() {

    @Volatile private var snapshot: ScreenSnapshot? = null

    private data class ReviewedClick(val node: AccessibilityNodeInfo, val clicked: CountDownLatch = CountDownLatch(1))
    @Volatile private var review: ReviewedClick? = null

    /** The task island shown at the top of the screen while Jarvis works. */
    val island by lazy { com.jarvis.assistant.ui.TaskIsland(this) }

    override fun onServiceConnected() {
        instance = this
        com.jarvis.assistant.util.DiagLog.add("a11y", "phone control connected")
        // An enabled accessibility service is a good moment to make sure the listener is running.
        if (Settings(this).wakeWordEnabled) runCatching { JarvisService.startIfSwitchedOn(this) }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pending = review ?: return
        if (event?.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED &&
            event.windowId == pending.node.windowId && event.source == pending.node) pending.clicked.countDown()
    }
    override fun onInterrupt() = Unit

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        com.jarvis.assistant.util.DiagLog.add("a11y", "phone control disconnected")
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        runCatching { island.hide() }
        if (instance === this) instance = null
        super.onDestroy()
    }

    // ---- Observation ----

    private fun requireUnlocked() {
        check(!getSystemService(KeyguardManager::class.java).isKeyguardLocked) { "Unlock the device to continue." }
    }

    fun readScreen(maxElements: Int = 300): ScreenSnapshot {
        requireUnlocked()
        return ScreenReader.capture(this, maxElements).also { snapshot = it }
    }

    private fun element(id: Int): AccessibilityNodeInfo {
        requireUnlocked()
        val seen = snapshot ?: error("Read the screen again.")
        val node = seen.elements[id] ?: error("Element unavailable.")
        check(node.refresh() && node.isVisibleToUser && node.isEnabled &&
            node.windowId == seen.windowId && rootInActiveWindow?.windowId == node.windowId) { "The screen changed." }
        return node
    }

    /** Screenshot as JPEG, scaled so its width is at most [maxWidth]. Returns bytes and the scale used. */
    @RequiresApi(34)
    fun screenshot(maxWidth: Int = 720): Pair<ByteArray, Float> {
        val latch = CountDownLatch(1)
        var result: Pair<ByteArray, Float>? = null
        var error: String? = null
        val before = readScreen()
        val window = before.windowId ?: error("Window unavailable.")
        check(Settings(this).allowScreenshots)
        takeScreenshotOfWindow(window, mainExecutor, object : TakeScreenshotCallback {
            override fun onSuccess(shot: ScreenshotResult) {
                val hw = Bitmap.wrapHardwareBuffer(shot.hardwareBuffer, shot.colorSpace)
                val full = hw?.copy(Bitmap.Config.ARGB_8888, false)
                shot.hardwareBuffer.close()
                if (full == null) { error = "could not decode screenshot"; latch.countDown(); return }
                val scale = (maxWidth.toFloat() / full.width).coerceAtMost(1f)
                val scaled = Bitmap.createScaledBitmap(full, (full.width * scale).toInt(), (full.height * scale).toInt(), true)
                val bytes = ByteArrayOutputStream().also { scaled.compress(Bitmap.CompressFormat.JPEG, 70, it) }.toByteArray()
                result = bytes to scale
                latch.countDown()
            }

            override fun onFailure(errorCode: Int) {
                error = "screenshot failed (code $errorCode)"
                latch.countDown()
            }
        })
        latch.await(5, TimeUnit.SECONDS)
        val after = readScreen()
        check(before.windowId == after.windowId && before.text == after.text && Settings(this).allowScreenshots) { "Window changed during capture." }
        return result ?: throw IllegalStateException(error ?: "screenshot timed out")
    }

    // ---- Actions ----

    fun tap(id: Int, canAct: () -> Boolean): String {
        val node = element(id)
        val label = labelOf(node)
        if (!canAct()) return "Task stopped."
        if (node.isEditable) {
            return if (node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)) "Tapped text field." else "Could not focus field."
        }
        // Sending, paying, deleting and similar: the person makes the final tap themselves.
        if (SensitiveActions.needsConfirmation(label) || idLooksSensitive(node)) return waitForUserTap(node, label, canAct)
        // Everything else (camera shutter, record button, tabs, toggles...) is tapped directly.
        return clickElement(node)
    }

    private fun clickElement(node: AccessibilityNodeInfo): String {
        var target: AccessibilityNodeInfo? = node
        while (target != null && !target.isClickable) target = target.parent
        if (target != null && target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return "Tapped control."
        // Custom views (camera shutters, canvas-drawn buttons) ignore ACTION_CLICK: tap the spot instead.
        val b = Rect().also { node.getBoundsInScreen(it) }
        return if (gestureTap(b.centerX().toFloat(), b.centerY().toFloat(), 50)) "Tapped control." else "Tap failed."
    }

    /** The label of element [id] if tapping it sends, pays, deletes or similar (see SensitiveActions); otherwise null. */
    fun sensitiveLabel(id: Int): String? {
        val node = element(id)
        val label = labelOf(node)
        return if (SensitiveActions.needsConfirmation(label) || idLooksSensitive(node)) label.ifBlank { "send" } else null
    }

    /** Taps a sensitive control after the person said yes aloud. */
    fun tapConfirmed(id: Int, canAct: () -> Boolean): String {
        val node = element(id)
        if (!canAct()) return "Task stopped."
        return clickElement(node)
    }

    private fun labelOf(node: AccessibilityNodeInfo): String =
        node.text?.toString()?.ifBlank { null } ?: node.contentDescription?.toString().orEmpty()

    private fun idLooksSensitive(node: AccessibilityNodeInfo): Boolean =
        node.viewIdResourceName?.substringAfter(":id/")?.lowercase()?.let { SENSITIVE_ID.containsMatchIn(it) } == true

    /** Locks the screen. Unlike pressKey("lock") this works (and is harmless) when the phone is already locked. */
    fun lockNow(): Boolean = runCatching {
        if (android.os.Build.VERSION.SDK_INT >= 28) performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN) else false
    }.getOrDefault(false)

    // ---- Phone calls ----

    /** Taps the first on-screen control whose text or description is one of [labels] (for example "Speaker", "End call"). */
    fun clickByLabels(vararg labels: String): Boolean {
        val wanted = labels.map { it.lowercase() }
        val roots = (windows.mapNotNull { it.root } + listOfNotNull(rootInActiveWindow)).distinct()
        for (root in roots) {
            val queue = ArrayDeque<AccessibilityNodeInfo>().apply { add(root) }
            var seen = 0
            while (queue.isNotEmpty() && seen++ < 500) {
                val n = queue.removeFirst()
                val l = (n.contentDescription?.toString() ?: n.text?.toString()).orEmpty().lowercase()
                if (l in wanted || wanted.any { l.startsWith("$it,") }) return clickNodeOrCenter(n)
                for (i in 0 until n.childCount) n.getChild(i)?.let { queue.addLast(it) }
            }
        }
        return false
    }

    /** True when the call screen shows a running timer such as 00:07, which is how a connected call looks. */
    fun callTimerVisible(): Boolean {
        val timer = Regex("""^\d{1,2}:\d{2}$""")
        val roots = (windows.mapNotNull { it.root } + listOfNotNull(rootInActiveWindow)).distinct()
        for (root in roots) {
            val queue = ArrayDeque<AccessibilityNodeInfo>().apply { add(root) }
            var seen = 0
            while (queue.isNotEmpty() && seen++ < 400) {
                val n = queue.removeFirst()
                if (n.text?.toString()?.trim()?.let { timer.matches(it) } == true) return true
                for (i in 0 until n.childCount) n.getChild(i)?.let { queue.addLast(it) }
            }
        }
        return false
    }

    // ---- Lock screen ----

    /** Lights the screen and shows Jarvis's pop-up over the lock screen. */
    @Suppress("DEPRECATION")
    fun showHud(): Boolean = try {
        getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "jarvis:hud").acquire(4000)
        startActivity(Intent(this, com.jarvis.assistant.ui.HudActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        true
    } catch (_: RuntimeException) {
        false
    }

    /** Wakes the screen and brings up the lock screen's unlock step (nothing for a plain swipe lock, the PIN pad for a PIN). Works while locked. */
    @Suppress("DEPRECATION")
    fun showUnlockScreen(): Boolean = try {
        getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "jarvis:unlock").acquire(5000)
        startActivity(
            Intent(this, com.jarvis.assistant.ui.UnlockActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_NO_HISTORY),
        )
        true
    } catch (_: RuntimeException) {
        false
    }

    /**
     * Types [pin] on the lock screen's number pad by tapping its keys, then presses Enter if there is an Enter key.
     * The digits only ever go from the phone's encrypted store to the pad; they are never logged or sent anywhere.
     */
    fun enterPin(pin: String): Boolean {
        if (pin.isEmpty() || !pin.all(Char::isDigit)) return false
        val deadline = SystemClock.elapsedRealtime() + 4000
        while (SystemClock.elapsedRealtime() < deadline && findKey("1") == null) Thread.sleep(150)
        for (digit in pin) {
            val key = findKey(digit.toString()) ?: return false
            if (!clickNodeOrCenter(key)) return false
            Thread.sleep(110)
        }
        // Many phones submit by themselves after the last digit; the rest need Enter.
        Thread.sleep(150)
        (findKey("Enter") ?: findKey("OK"))?.let { clickNodeOrCenter(it) }
        return true
    }

    /** A key of the lock screen's pad: a node whose text or description is exactly [label], in any window. */
    private fun findKey(label: String): AccessibilityNodeInfo? {
        val roots = (windows.mapNotNull { it.root } + listOfNotNull(rootInActiveWindow)).distinct()
        for (root in roots) {
            val exact = root.findAccessibilityNodeInfosByText(label).firstOrNull {
                it.text?.toString() == label || it.contentDescription?.toString().equals(label, ignoreCase = true)
            }
            if (exact != null) return exact
        }
        return null
    }

    /** Clicks [node] (or its nearest clickable parent); if Android ignores that, taps the middle of it. Must not be called on the main thread. */
    fun clickNodeOrCenter(node: AccessibilityNodeInfo): Boolean {
        var target: AccessibilityNodeInfo? = node
        while (target != null && !target.isClickable) target = target.parent
        if (target != null && target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        val b = Rect().also { node.getBoundsInScreen(it) }
        return gestureTap(b.centerX().toFloat(), b.centerY().toFloat(), 50)
    }

    /** Swipes left across the upper part of the screen, to reach the next page of quick-settings tiles. */
    fun swipeAcross(): String {
        val m = resources.displayMetrics
        val y = (m.heightPixels * 0.3).toInt()
        return swipe((m.widthPixels * 0.8).toInt(), y, (m.widthPixels * 0.2).toInt(), y, 300)
    }

    /** Long-press an element (for example, hold a button or open a context menu). */
    fun longPress(id: Int): String {
        val node = element(id)
        if (SensitiveActions.needsConfirmation(labelOf(node)) || idLooksSensitive(node)) return SensitiveActions.MANUAL
        var target: AccessibilityNodeInfo? = node
        while (target != null && !target.isLongClickable) target = target.parent
        if (target != null && target.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)) return "Long-pressed control."
        val b = Rect().also { node.getBoundsInScreen(it) }
        return if (gestureTap(b.centerX().toFloat(), b.centerY().toFloat(), 700)) "Long-pressed control." else "Long press failed."
    }

    /** Tap a screen coordinate, for controls that are not in the element list (some camera shutters, game-style UIs). */
    fun tapPoint(x: Int, y: Int): String {
        requireUnlocked()
        val m = resources.displayMetrics
        if (x !in 0 until m.widthPixels || y !in 0 until m.heightPixels) return "That point is off the screen (${m.widthPixels}x${m.heightPixels})."
        // Don't let a coordinate tap get around the confirmation for Send, Pay, Delete and the like.
        val under = snapshot?.elements?.values?.firstOrNull { n ->
            Rect().also { n.getBoundsInScreen(it) }.contains(x, y) && (SensitiveActions.needsConfirmation(labelOf(n)) || idLooksSensitive(n))
        }
        if (under != null) return SensitiveActions.MANUAL
        return if (gestureTap(x.toFloat(), y.toFloat(), 50)) "Tapped point ($x,$y)." else "Tap failed."
    }

    /** Swipe between two points, e.g. to switch camera modes or pull a slider. */
    fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long = 350): String {
        requireUnlocked()
        val m = resources.displayMetrics
        fun ok(x: Int, y: Int) = x in 0 until m.widthPixels && y in 0 until m.heightPixels
        if (!ok(x1, y1) || !ok(x2, y2)) return "A swipe point is off the screen (${m.widthPixels}x${m.heightPixels})."
        val path = Path().apply { moveTo(x1.toFloat(), y1.toFloat()); lineTo(x2.toFloat(), y2.toFloat()) }
        return if (dispatch(path, durationMs.coerceIn(100, 1500))) "Swiped." else "Swipe failed."
    }

    private fun gestureTap(x: Float, y: Float, durationMs: Long): Boolean =
        dispatch(Path().apply { moveTo(x, y) }, durationMs)

    /** Performs a gesture and waits for it to finish. Must not be called on the main thread. */
    private fun dispatch(path: Path, durationMs: Long): Boolean {
        val latch = CountDownLatch(1)
        var done = false
        val gesture = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, durationMs)).build()
        val accepted = dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(g: GestureDescription?) { done = true; latch.countDown() }
            override fun onCancelled(g: GestureDescription?) { latch.countDown() }
        }, null)
        if (!accepted) return false
        latch.await(durationMs + 2000, TimeUnit.MILLISECONDS)
        return done
    }

    /** The person performs the final click. A matching event resumes observation exactly once. */
    private fun waitForUserTap(node: AccessibilityNodeInfo, label: String, canAct: () -> Boolean): String {
        var target = node
        while (!target.isClickable) target = target.parent ?: return SensitiveActions.MANUAL
        val pending = ReviewedClick(target)
        review = pending
        try {
            android.os.Handler(mainLooper).post {
                if (canAct() && review === pending) android.widget.Toast.makeText(this,
                    "Review the screen and tap ${label.take(60).ifBlank { "the control" }} to continue.", android.widget.Toast.LENGTH_LONG).show()
            }
            val end = SystemClock.elapsedRealtime() + 30_000
            while (canAct() && SystemClock.elapsedRealtime() < end) {
                requireUnlocked()
                if (pending.clicked.await(150, TimeUnit.MILLISECONDS)) return "Tapped by you."
                if (rootInActiveWindow?.windowId != node.windowId) break
            }
            return SensitiveActions.MANUAL
        } finally {
            review = null
        }
    }

    fun tapVideoResult(id: Int, title: String): String {
        val node = element(id)
        val item = ScreenItem(id, (node.contentDescription ?: node.text)?.toString().orEmpty(), node.isClickable)
        check(node.packageName == YouTubeAction.packageName && YouTubeAction.pickResult(listOf(item)) == item &&
            YouTubeAction.titleOf(item) == title) { "Video result changed." }
        return if (node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) "Tapped video." else "Tap failed."
    }

    fun typeText(id: Int?, text: String, submit: Boolean): String {
        if (submit) return SensitiveActions.MANUAL
        val seen = snapshot
        val fresh = readScreen()
        check(fresh.foregroundPackage != null && (id == null || seen?.text == fresh.text)) { "Read the field again." }
        val target = id ?: fresh.elements.entries.firstOrNull { it.value.isFocused && it.value.isEditable }?.key
            ?: error("No text field is focused.")
        val node = element(target)
        check(node.isEditable) { "Select an editable field." }
        if (!node.isFocused) node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        if (!node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return "Could not type into that element (is it a text field?)."
        return "Typed text."
    }

    /**
     * Scrolls in a direction. Uses the direction-specific scroll actions, so "scroll down" is only ever done by something that can scroll
     * down. (The old way, "forward", also moved horizontal tab pagers, which switched the tab instead of scrolling the page.)
     */
    fun scroll(id: Int?, direction: String): String {
        val dir = direction.lowercase()
        val wanted = when (dir) {
            "down" -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN
            "up" -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP
            "left" -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT
            "right" -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT
            else -> null
        }
        fun canDo(n: AccessibilityNodeInfo) = wanted != null && n.isScrollable && n.actionList.contains(wanted)
        // 1. The control that was named, or the scrollable around it, if it can move that way.
        if (wanted != null && id != null) {
            var target: AccessibilityNodeInfo? = element(id)
            while (target != null && !canDo(target)) target = target.parent
            if (target != null && target.performAction(wanted.id)) return "Scrolled $direction."
        }
        // 2. Otherwise the biggest thing on screen that can scroll that way (the page, not a small strip or a tab pager).
        if (wanted != null) {
            val biggest = readScreen().elements.values.filter { canDo(it) }.maxByOrNull { n ->
                val r = Rect().also { n.getBoundsInScreen(it) }
                r.width().toLong() * r.height()
            }
            if (biggest != null && biggest.performAction(wanted.id)) return "Scrolled $direction."
        }
        // 3. Nothing offers that action: swipe across the middle of the screen, like a finger would.
        val m = resources.displayMetrics
        val cx = m.widthPixels / 2
        val cy = m.heightPixels / 2
        val dy = (m.heightPixels * 0.25).toInt()
        val dx = (m.widthPixels * 0.3).toInt()
        val swiped = when (dir) {
            "down" -> swipe(cx, cy + dy, cx, cy - dy)
            "up" -> swipe(cx, cy - dy, cx, cy + dy)
            "left" -> swipe(cx - dx, cy, cx + dx, cy)
            "right" -> swipe(cx + dx, cy, cx - dx, cy)
            else -> "failed"
        }
        return if (swiped.contains("failed", ignoreCase = true) || swiped.contains("off the screen")) "Scroll unavailable." else "Scrolled $direction."
    }

    fun pressKey(key: String): String {
        requireUnlocked()
        val action = when (key) {
            "back" -> GLOBAL_ACTION_BACK
            "home" -> GLOBAL_ACTION_HOME
            "recents" -> GLOBAL_ACTION_RECENTS
            "notifications" -> GLOBAL_ACTION_NOTIFICATIONS
            "quick_settings" -> GLOBAL_ACTION_QUICK_SETTINGS
            "screenshot" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) GLOBAL_ACTION_TAKE_SCREENSHOT else return "Screenshots by voice need Android 9 or newer."
            "lock" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) GLOBAL_ACTION_LOCK_SCREEN else return "Locking by voice needs Android 9 or newer."
            else -> return "Unknown key '$key'."
        }
        return if (performGlobalAction(action)) "Pressed $key." else "Could not press $key."
    }

    /** Launches the best-matching installed app by its visible name (or package name). */
    fun openApp(name: String): String {
        requireUnlocked()
        val pm = packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(launcher, PackageManager.MATCH_ALL)
            .map { it.loadLabel(pm).toString() to it.activityInfo.packageName }
            .distinctBy { it.second }
        val q = name.trim().lowercase()
        // Same matcher the voice shortcuts use: well-known names ("voice recorder", "selfie camera"), spelling slips, sound-alikes.
        val entries = apps.map { com.jarvis.assistant.router.AppEntry(it.first, it.second) }
        val smart = com.jarvis.assistant.router.AppMatcher.match(name, entries).app?.let { hit -> apps.firstOrNull { it.second == hit.packageName } }
        // Last resort: share a meaningful word with the label ("voice recording app" -> "Recorder", "Voice Memos").
        val words = q.split(Regex("[^a-z0-9]+")).filter { it.length >= 5 }.map { it.removeSuffix("ing").removeSuffix("er") }
        val byWord = words.firstNotNullOfOrNull { w -> apps.firstOrNull { it.first.lowercase().contains(w) } }
        val match = smart
            ?: apps.firstOrNull { it.first.lowercase() == q || it.second.lowercase() == q }
            ?: apps.firstOrNull { it.first.lowercase().startsWith(q) }
            ?: apps.firstOrNull { it.first.lowercase().contains(q) || q.contains(it.first.lowercase()) }
            ?: byWord
            ?: return "No installed app matches '$name'. Installed apps include: " +
                apps.map { it.first }.sorted().take(80).joinToString(", ")
        val intent = pm.getLaunchIntentForPackage(match.second)
            ?: return "'${match.first}' has no launch screen."
        // Accessibility services are allowed to start activities from the background.
        startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED))
        return "Opened ${match.first} (${match.second})."
    }

    /** Starts [intent] from the background (accessibility services are allowed to). False if nothing can handle it. */
    fun launch(intent: Intent): Boolean = try {
        requireUnlocked()
        startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    } catch (_: RuntimeException) {
        false
    }

    /**
     * Launches an app. Uses its launcher activity when that is known (works for apps without a default launch intent,
     * cloned apps and some manufacturer apps), otherwise the package's default launch intent.
     * True if Android accepted the launch (see [waitForForeground] to confirm).
     */
    fun openPackage(packageName: String, activity: String? = null): Boolean {
        if (activity != null) {
            val direct = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                .setClassName(packageName, activity).addFlags(Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            if (launch(direct)) return true
        }
        val intent = packageManager.getLaunchIntentForPackage(packageName) ?: return false
        return launch(intent.addFlags(Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED))
    }

    /** Waits until [packageName] is the app in front, up to [timeoutMs]. Must not be called on the main thread. */
    fun waitForForeground(packageName: String, timeoutMs: Long): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (rootInActiveWindow?.packageName?.toString() == packageName) return true
            Thread.sleep(150)
        }
        return false
    }

    /** Taps the visible element whose text or description is [text]. */
    fun tapByText(text: String, canAct: () -> Boolean): String {
        val seen = readScreen()
        val matches = seen.elements.filterValues { (it.text ?: it.contentDescription)?.toString().equals(text, ignoreCase = true) }
        val id = matches.keys.singleOrNull() ?: return "Choose the control on your phone."
        return tap(id, canAct)
    }

    companion object {
        /** View ids of controls that send, pay or delete: the person taps these themselves. */
        private val SENSITIVE_ID = Regex("(^|_)(send|pay|payment|purchase|buy|checkout|delete|remove_account|submit|place_order|transfer|confirm_pay)(_|$)")
        @Volatile var instance: JarvisAccessibilityService? = null
            private set
    }
}
