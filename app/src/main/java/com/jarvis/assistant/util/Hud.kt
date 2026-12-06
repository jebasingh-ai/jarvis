package com.jarvis.assistant.util

import android.os.Handler
import android.os.Looper

/** What the pop-up (also shown over the lock screen) displays. The service writes it; the screen reads it. */
object Hud {
    @Volatile var active = false
        private set
    @Volatile var title = ""
        private set
    @Volatile var heard = ""
        private set
    @Volatile var reply = ""
        private set
    @Volatile var listener: (() -> Unit)? = null
    private val main = Handler(Looper.getMainLooper())

    private fun changed() { main.post { listener?.invoke() } }

    fun show(title: String) { active = true; this.title = title; heard = ""; reply = ""; changed() }
    fun status(title: String) { this.title = title; changed() }
    /** The words as they are being spoken (the live caption). */
    fun caption(text: String) { if (text != heard) { heard = text; changed() } }
    fun heard(text: String) { heard = text; title = "Working…"; changed() }
    fun reply(text: String) { reply = text; title = "Jarvis"; changed() }
    fun hide() { active = false; changed() }
}
