package com.jarvis.assistant.ui

import android.content.Context
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.ViewGroup
import android.widget.Button
import android.widget.Switch
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.jarvis.assistant.R
import com.jarvis.assistant.Settings
import com.jarvis.assistant.service.JarvisService
import com.jarvis.assistant.util.DiagLog

/** "Teach Jarvis my voice" (so the wake word works with your own pronunciation) and the diagnostic log. */
object VoiceCard {
    private fun dp(context: Context, v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), context.resources.displayMetrics).toInt()

    fun addTo(parent: LinearLayout, context: Context, settings: Settings) {
        fun label(value: String, size: Float, color: Int, top: Int) = TextView(context).apply {
            text = value
            setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
            setTextColor(color)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(context, top) }
        }
        val dim = context.getColor(R.color.text_dim)
        parent.addView(label(context.getString(R.string.voice_title), 13f, context.getColor(R.color.accent), 24))
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(context, 16), dp(context, 14), dp(context, 16), dp(context, 14))
            setBackgroundResource(R.drawable.bg_unlock_card)
        }
        parent.addView(box, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(context, 8) })
        box.addView(label(context.getString(R.string.voice_hint), 12f, dim, 0))
        val status = label("", 13f, context.getColor(R.color.text), 10)
        fun refresh() {
            val recorded = java.io.File(context.filesDir, "wake_templates.bin").exists()
            val n = settings.learnedWakePhrases.size
            status.text = if (!recorded && n == 0) context.getString(R.string.voice_none) else context.getString(R.string.voice_learned, if (recorded) 6 else 0, n)
        }
        refresh()
        box.addView(status)

        fun startTeaching(count: Int) {
            run {
                if (!settings.switchedOn) { Toast.makeText(context, R.string.voice_turn_on, Toast.LENGTH_LONG).show(); return }
                JarvisService.enrollStatus = context.getString(R.string.voice_starting)
                JarvisService.enrollFinished = false
                JarvisService.start(context, JarvisService.ACTION_ENROLL, count.toString())
                val message = TextView(context).apply {
                    setPadding(dp(context, 24), dp(context, 20), dp(context, 24), dp(context, 8))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
                    setTextColor(Color.WHITE)
                }
                val dialog = AlertDialog.Builder(context).setTitle(R.string.voice_teach).setView(message)
                    .setNegativeButton(android.R.string.cancel) { _, _ -> JarvisService.start(context, JarvisService.ACTION_ENROLL_CANCEL) }
                    .setCancelable(false).create()
                dialog.show()
                val main = Handler(Looper.getMainLooper())
                val poll = object : Runnable {
                    override fun run() {
                        message.text = JarvisService.enrollStatus
                        if (JarvisService.enrollFinished) {
                            dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.text = context.getString(android.R.string.ok)
                            refresh()
                            return
                        }
                        main.postDelayed(this, 300)
                    }
                }
                main.postDelayed(poll, 400)
            }
        }
        for ((count, label) in listOf(10 to R.string.voice_teach_quick, 30 to R.string.voice_teach_thorough, 50 to R.string.voice_teach_max)) {
            box.addView(Button(context).apply {
                text = context.getString(label)
                setOnClickListener { startTeaching(count) }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(context, 6) })
        }
        // The record of how the recogniser has heard the wake word from this person.
        val heardAs = label("", 12f, dim, 10)
        fun showHeard() {
            val phrases = settings.learnedWakePhrases.toList().takeLast(14)
            heardAs.text = if (phrases.isEmpty()) "" else context.getString(R.string.voice_heard_as, phrases.joinToString(", ") { "“$it”" })
        }
        showHeard()
        box.addView(heardAs)

        val forget = Button(context).apply {
            text = context.getString(R.string.voice_forget)
            setOnClickListener { settings.learnedWakePhrases = emptySet(); JarvisService.start(context, JarvisService.ACTION_FORGET_VOICE); refresh() }
        }
        box.addView(forget)

        val gemini = android.widget.Switch(context).apply {
            text = context.getString(R.string.wake_gemini)
            setTextColor(context.getColor(R.color.text))
            isChecked = settings.wakeOpensGemini
            setOnCheckedChangeListener { _, checked -> settings.wakeOpensGemini = checked }
        }
        box.addView(gemini, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(context, 14) })
        // How Gemini is started. If one way does nothing on this phone, try the next; "Test" does it now so you can see.
        val methods = listOf("key" to R.string.gemini_method_key, "intent" to R.string.gemini_method_intent, "app" to R.string.gemini_method_app)
        val methodButton = Button(context)
        fun showMethod() { methodButton.text = context.getString(R.string.gemini_method, context.getString(methods.first { it.first == settings.geminiMethod }.second)) }
        showMethod()
        methodButton.setOnClickListener {
            val next = methods[(methods.indexOfFirst { it.first == settings.geminiMethod } + 1) % methods.size].first
            settings.geminiMethod = next
            showMethod()
        }
        box.addView(methodButton)
        box.addView(Button(context).apply {
            text = context.getString(R.string.gemini_test)
            setOnClickListener { JarvisService.start(context, JarvisService.ACTION_TEST_GEMINI) }
        })

        // Google's offline recogniser as a second pair of ears for the wake word. Switched on by the test, so it is only used where it works.
        box.addView(label(context.getString(R.string.gwake_hint), 12f, dim, 14))
        box.addView(Button(context).apply {
            text = context.getString(R.string.gwake_test)
            setOnClickListener {
                if (!settings.switchedOn) { Toast.makeText(context, R.string.voice_turn_on, Toast.LENGTH_LONG).show(); return@setOnClickListener }
                JarvisService.enrollStatus = context.getString(R.string.voice_starting)
                JarvisService.enrollFinished = false
                JarvisService.start(context, JarvisService.ACTION_TEST_GOOGLE_WAKE)
                val message = TextView(context).apply {
                    setPadding(dp(context, 24), dp(context, 20), dp(context, 24), dp(context, 8))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
                    setTextColor(Color.WHITE)
                }
                val dialog = AlertDialog.Builder(context).setTitle(R.string.gwake_test).setView(message).setNegativeButton(android.R.string.ok, null).setCancelable(false).create()
                dialog.show()
                val main = Handler(Looper.getMainLooper())
                val poll = object : Runnable {
                    override fun run() {
                        message.text = JarvisService.enrollStatus
                        if (!JarvisService.enrollFinished) main.postDelayed(this, 300)
                    }
                }
                main.postDelayed(poll, 400)
            }
        })
        box.addView(Switch(context).apply {
            text = context.getString(R.string.gwake_switch)
            setTextColor(context.getColor(R.color.text))
            isChecked = settings.googleWake
            setOnCheckedChangeListener { _, checked -> settings.googleWake = checked }
        })

        box.addView(label(context.getString(R.string.diag_hint), 12f, dim, 16))
        val share = Button(context).apply {
            text = context.getString(R.string.diag_share)
            setOnClickListener { DiagLog.share(context) }
        }
        box.addView(share, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(context, 6) })
        val clear = Button(context).apply {
            text = context.getString(R.string.diag_clear)
            setOnClickListener { DiagLog.clear(context); Toast.makeText(context, R.string.diag_cleared, Toast.LENGTH_SHORT).show() }
        }
        box.addView(clear)
    }
}
