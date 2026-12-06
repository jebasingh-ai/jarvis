package com.jarvis.assistant.util

import android.content.Context
import android.content.Intent
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * A short log of what Jarvis heard and did (wake-ups, what the recogniser said, which route it took, how unlocking and the
 * switches went), kept only on this phone. "Share diagnostic log" in Settings sends it, so a problem can be found and fixed.
 */
object DiagLog {
    private const val FILE = "jarvis-diagnostics.log"
    private const val MAX_BYTES = 120_000
    private val format = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US)

    @Volatile private var dir: File? = null

    fun init(context: Context) { dir = context.applicationContext.filesDir }

    @Synchronized
    fun add(tag: String, message: String) {
        val d = dir ?: return
        runCatching {
            val f = File(d, FILE)
            if (f.length() > MAX_BYTES) f.writeText(f.readText().takeLast(MAX_BYTES / 2))
            f.appendText("${format.format(Date())} [$tag] ${message.replace('\n', ' ').take(400)}\n")
        }
    }

    @Synchronized
    fun read(context: Context): String =
        runCatching { File(context.applicationContext.filesDir, FILE).takeIf { it.isFile }?.readText()?.takeLast(60_000) }.getOrNull().orEmpty()

    @Synchronized
    fun clear(context: Context) { runCatching { File(context.applicationContext.filesDir, FILE).delete() } }

    /** Opens Android's share sheet with the log as text. */
    fun share(context: Context) {
        val text = "STATUS\n" + runCatching { com.jarvis.assistant.accessibility.PhoneControl.report(context) }.getOrDefault("(no status)") + "\nLOG\n" + read(context).ifBlank { "The log is empty." }
        val send = Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, "Jarvis diagnostic log").putExtra(Intent.EXTRA_TEXT, text)
        context.startActivity(Intent.createChooser(send, "Share diagnostic log").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
