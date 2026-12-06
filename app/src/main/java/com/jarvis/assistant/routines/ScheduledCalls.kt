package com.jarvis.assistant.routines

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import com.jarvis.assistant.service.JarvisService
import org.json.JSONArray
import org.json.JSONObject

/** Calls Jarvis was asked to make later ("call Rahul tomorrow at 5 pm and tell him..."), kept on the phone and set as alarms. */
object ScheduledCalls {
    /** [kind] is "call" ([name] and [message]), "task" ([message] is the instruction) or "reminder" ([message] is what to remind). */
    data class Item(val id: Long, val name: String, val at: Long, val message: String, val kind: String = "call", val repeatDaily: Boolean = false)

    private const val PREFS = "jarvis_scheduled_calls"
    private const val KEY = "items"
    const val ACTION_FIRE = "com.jarvis.assistant.SCHEDULED_CALL"
    const val EXTRA_ID = "id"

    fun all(context: Context): List<Item> = runCatching {
        val arr = JSONArray(context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "[]"))
        (0 until arr.length()).map { i -> arr.getJSONObject(i).let { Item(it.getLong("id"), it.getString("name"), it.getLong("at"), it.optString("message"), it.optString("kind", "call"), it.optBoolean("daily", false)) } }
    }.getOrDefault(emptyList())

    private fun save(context: Context, items: List<Item>) {
        val arr = JSONArray()
        items.forEach { arr.put(JSONObject().put("id", it.id).put("name", it.name).put("at", it.at).put("message", it.message).put("kind", it.kind).put("daily", it.repeatDaily)) }
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, arr.toString()).apply()
    }

    /** Stores the call and sets the alarm. Returns true if the alarm is exact; false if Android only allows an approximate time. */
    fun add(context: Context, name: String, at: Long, message: String, kind: String = "call", repeatDaily: Boolean = false): Boolean {
        val item = Item(System.nanoTime() / 1000, name, at, message, kind, repeatDaily)
        save(context, all(context) + item)
        return arm(context, item)
    }

    /** What is waiting, soonest first, for "what's scheduled?". */
    fun upcoming(context: Context): List<Item> = all(context).sortedBy { it.at }

    /** After a daily job ran: set it again for tomorrow, same time. */
    fun reschedule(context: Context, item: Item) {
        if (item.repeatDaily) add(context, item.name, item.at + 24 * 3_600_000L, item.message, item.kind, true)
    }

    fun remove(context: Context, id: Long) {
        save(context, all(context).filter { it.id != id })
        val am = context.getSystemService(AlarmManager::class.java)
        am.cancel(pending(context, id))
    }

    /** Sets the alarms again, for example after the phone restarted. Calls that are over an hour late are dropped. */
    fun rearm(context: Context) {
        val now = System.currentTimeMillis()
        val keep = all(context).filter { it.at > now - 3_600_000L }
        save(context, keep)
        keep.forEach { arm(context, it) }
    }

    private fun pending(context: Context, id: Long): PendingIntent =
        PendingIntent.getBroadcast(
            context, (id % Int.MAX_VALUE).toInt(),
            Intent(context, Receiver::class.java).setAction(ACTION_FIRE).putExtra(EXTRA_ID, id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    private fun arm(context: Context, item: Item): Boolean {
        val am = context.getSystemService(AlarmManager::class.java)
        val pi = pending(context, item.id)
        val exact = Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
        runCatching {
            if (exact) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, item.at, pi)
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, item.at, pi)
        }
        return exact
    }

    /** Receives the alarm (and the phone's restart) and hands the call to Jarvis. */
    class Receiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                ACTION_FIRE -> JarvisService.start(context, JarvisService.ACTION_RUN_SCHEDULED_CALL, intent.getLongExtra(EXTRA_ID, 0L).toString())
                Intent.ACTION_BOOT_COMPLETED -> rearm(context)
            }
        }
    }
}
