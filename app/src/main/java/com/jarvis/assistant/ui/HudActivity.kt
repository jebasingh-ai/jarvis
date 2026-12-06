package com.jarvis.assistant.ui

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.jarvis.assistant.service.JarvisService
import com.jarvis.assistant.util.Hud

/**
 * The pop-up that appears when Jarvis is woken while the phone is locked or the screen is off: it lights the screen and shows
 * what Jarvis is doing, over the lock screen. It closes by itself a moment after Jarvis finishes.
 */
class HudActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var title: TextView
    private lateinit var heard: TextView
    private lateinit var reply: TextView
    private val closeLater = Runnable { finish() }

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        getSystemService(android.app.NotificationManager::class.java).cancel(com.jarvis.assistant.service.JarvisService.WAKE_NOTIFICATION_ID)
        if (android.os.Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val accent = Color.parseColor("#7DF9FF")
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(20), dp(22), dp(18))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F2000000"))
                cornerRadius = dp(26).toFloat()
                setStroke(dp(1), Color.parseColor("#887DF9FF"))
            }
        }
        val orb = ArcReactorView(this).apply { mode = ArcReactorView.Mode.LISTENING }
        card.addView(orb, LinearLayout.LayoutParams(dp(84), dp(84)).apply { gravity = Gravity.CENTER_HORIZONTAL })
        title = TextView(this).apply {
            setTextColor(accent); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); letterSpacing = 0.25f; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            gravity = Gravity.CENTER; isAllCaps = true
        }
        card.addView(title, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
        heard = TextView(this).apply { setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f); gravity = Gravity.CENTER }
        card.addView(heard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })
        reply = TextView(this).apply { setTextColor(Color.parseColor("#B8C7CB")); setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f); gravity = Gravity.CENTER }
        card.addView(reply, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        val stop = Button(this).apply {
            text = "Stop"; setTextColor(accent); isAllCaps = true
            background = GradientDrawable().apply { setColor(Color.TRANSPARENT); cornerRadius = dp(22).toFloat(); setStroke(dp(1), accent) }
            setOnClickListener { JarvisService.start(this@HudActivity, JarvisService.ACTION_STOP_TASK); finish() }
        }
        card.addView(stop, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46)).apply { topMargin = dp(16) })

        val root = FrameLayout(this).apply { setBackgroundColor(Color.parseColor("#B3000000")) }
        root.addView(card, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP)
            .apply { setMargins(dp(14), dp(56), dp(14), 0) })
        setContentView(root)
        render()
    }

    private fun render() {
        title.text = Hud.title
        heard.text = Hud.heard
        reply.text = Hud.reply
        main.removeCallbacks(closeLater)
        if (!Hud.active) main.postDelayed(closeLater, 1800) // finished: stay a moment so the answer can be read
    }

    override fun onResume() { super.onResume(); Hud.listener = { render() }; render() }
    override fun onPause() { super.onPause(); if (Hud.listener != null) Hud.listener = null }
    override fun onDestroy() { main.removeCallbacks(closeLater); super.onDestroy() }
}
