package com.jarvis.assistant.routines

import android.content.Context
import com.jarvis.assistant.router.FastCommandRouter
import com.jarvis.assistant.router.Lexicon
import org.json.JSONArray
import org.json.JSONObject

/**
 * Your own voice commands: a phrase and a web address. Saying the phrase makes Jarvis open the address, which is how smart-home
 * gadgets are switched ("turn on the fan" -> a Home Assistant, IFTTT or other webhook link). A link to a device on your home network
 * works without internet.
 */
object CustomCommands {
    data class Item(val phrase: String, val url: String)

    private const val PREFS = "jarvis_custom_commands"

    fun all(context: Context): List<Item> = runCatching {
        val arr = JSONArray(context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("items", "[]"))
        (0 until arr.length()).map { arr.getJSONObject(it).let { o -> Item(o.getString("p"), o.getString("u")) } }
    }.getOrDefault(emptyList())

    private fun save(context: Context, items: List<Item>) {
        val arr = JSONArray()
        items.forEach { arr.put(JSONObject().put("p", it.phrase).put("u", it.url)) }
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("items", arr.toString()).apply()
        load(context)
    }

    fun add(context: Context, phrase: String, url: String): Boolean {
        val p = phrase.trim()
        val u = url.trim()
        if (p.length < 3 || !(u.startsWith("http://") || u.startsWith("https://"))) return false
        save(context, all(context).filterNot { it.phrase.equals(p, ignoreCase = true) } + Item(p, u))
        return true
    }

    fun remove(context: Context, phrase: String) = save(context, all(context).filterNot { it.phrase == phrase })

    /** Tells the command matcher about the current phrases. Call once at start and after changes. */
    fun load(context: Context) {
        FastCommandRouter.customPhrases = all(context).associate { Lexicon.clean(it.phrase) to it.url }.filterKeys { it.isNotBlank() }
    }
}
