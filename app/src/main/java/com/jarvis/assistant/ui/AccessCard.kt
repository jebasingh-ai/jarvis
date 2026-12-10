package com.jarvis.assistant.ui

import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.util.TypedValue
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.jarvis.assistant.R
import com.jarvis.assistant.accessibility.JarvisAccessibilityService

/**
 * Shows which of the permissions Jarvis needs are on, with a button for each one that is off. Most "it didn't work" problems (no pop-up
 * on the lock screen, can't unlock, "I can't control the phone yet") are one of these being off, so they are all in one place.
 */
object AccessCard {
    private class Row(val title: Int, val ok: () -> Boolean, val waiting: () -> Boolean = { false }, val fix: (Context) -> Intent)

    private fun dp(context: Context, v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), context.resources.displayMetrics).toInt()

    /** Adds the card to [parent]; the returned function re-checks the permissions (call it when the screen comes back). */
    fun addTo(parent: LinearLayout, context: Context): () -> Unit {
        val rows = buildList {
            add(Row(R.string.acc_phone_control, { JarvisAccessibilityService.instance != null }, waiting = { com.jarvis.assistant.accessibility.PhoneControl.enabledInAndroid(context) }) {
                Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            })
            add(Row(R.string.acc_overlay, { Settings.canDrawOverlays(context) }) {
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${it.packageName}"))
            })
            if (Build.VERSION.SDK_INT >= 34) add(Row(R.string.acc_fullscreen, { context.getSystemService(NotificationManager::class.java).canUseFullScreenIntent() }) {
                Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:${it.packageName}"))
            })
            if (Build.VERSION.SDK_INT >= 31) add(Row(R.string.acc_alarms, { context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms() }) {
                Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${it.packageName}"))
            })
            add(Row(R.string.acc_battery, { context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName) }) {
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${it.packageName}"))
            })
        }

        parent.addView(TextView(context).apply {
            text = context.getString(R.string.acc_title)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(context.getColor(R.color.accent))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(context, 24) }
        })
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(context, 16), dp(context, 12), dp(context, 16), dp(context, 12))
            setBackgroundResource(R.drawable.bg_unlock_card)
        }
        parent.addView(box, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(context, 8) })
        box.addView(TextView(context).apply {
            text = context.getString(R.string.acc_hint)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(context.getColor(R.color.text_dim))
        })

        val refreshers = rows.map { row ->
            val line = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL }
            val label = TextView(context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTextColor(context.getColor(R.color.text))
            }
            val button = Button(context).apply {
                text = context.getString(R.string.acc_allow)
                setOnClickListener { runCatching { context.startActivity(row.fix(context).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
            }
            line.addView(label, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            line.addView(button)
            box.addView(line, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(context, 8) })
            val refresh = {
                val on = runCatching { row.ok() }.getOrDefault(false)
                // On in Android's list but not connected yet: say so (it usually connects within a few seconds by itself).
                val enabledNotConnected = !on && runCatching { row.waiting() }.getOrDefault(false)
                label.text = context.getString(row.title) + "  " + when {
                    on -> context.getString(R.string.acc_on)
                    enabledNotConnected -> context.getString(R.string.acc_connecting)
                    else -> context.getString(R.string.acc_off)
                }
                button.text = context.getString(if (enabledNotConnected) R.string.acc_fix else R.string.acc_allow)
                button.visibility = if (on) android.view.View.GONE else android.view.View.VISIBLE
            }
            refresh()
            refresh
        }
        box.addView(Button(context).apply {
            text = context.getString(R.string.sched_open)
            setOnClickListener { context.startActivity(Intent(context, ScheduleActivity::class.java)) }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(context, 12) })
        box.addView(Button(context).apply {
            text = context.getString(R.string.notes_open)
            setOnClickListener { context.startActivity(Intent(context, NotesActivity::class.java)) }
        })
        // A button that shows exactly what Android and Jarvis each think, which is what is needed to find out why phone control isn't working.
        box.addView(Button(context).apply {
            text = context.getString(R.string.acc_test)
            setOnClickListener {
                val report = com.jarvis.assistant.accessibility.PhoneControl.report(context)
                AlertDialog.Builder(context).setTitle(R.string.acc_test).setMessage(report)
                    .setPositiveButton(android.R.string.ok, null)
                    .setNeutralButton(R.string.acc_copy) { _, _ ->
                        context.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText("Jarvis status", report))
                    }.show()
            }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(context, 12) })
        box.addView(Button(context).apply {
            text = context.getString(R.string.acc_repair_setup)
            setOnClickListener {
                val command = "adb shell pm grant ${context.packageName} android.permission.WRITE_SECURE_SETTINGS"
                val state = context.getString(if (com.jarvis.assistant.accessibility.PhoneControl.canRepair(context)) R.string.acc_repair_on else R.string.acc_repair_off)
                AlertDialog.Builder(context).setTitle(R.string.acc_repair_setup)
                    .setMessage(context.getString(R.string.acc_repair_explain, state, command))
                    .setPositiveButton(android.R.string.ok, null)
                    .setNeutralButton(R.string.acc_copy) { _, _ ->
                        context.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText("adb command", command))
                    }.show()
            }
        })

        val all = { refreshers.forEach { it() } }
        // Re-check every second while the screen is showing, so a permission switched on a moment ago shows up without leaving the screen.
        val tick = object : Runnable {
            override fun run() {
                all()
                if (parent.isAttachedToWindow) parent.postDelayed(this, 1000)
            }
        }
        parent.postDelayed(tick, 1000)
        return all
    }
}
