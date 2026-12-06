package com.jarvis.assistant.memory

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The gym log: what weight was lifted for each exercise and when, so Jarvis can say what you did last time and when to add weight. */
class WorkoutLog(context: Context) {
    data class Entry(val date: Long, val exercise: String, val kg: Double, val reps: Int?)

    private val prefs = context.applicationContext.getSharedPreferences("jarvis_workouts", Context.MODE_PRIVATE)

    fun all(): List<Entry> = runCatching {
        val arr = JSONArray(prefs.getString("entries", "[]"))
        (0 until arr.length()).map { arr.getJSONObject(it).let { o -> Entry(o.getLong("d"), o.getString("e"), o.getDouble("kg"), if (o.has("r")) o.getInt("r") else null) } }
    }.getOrDefault(emptyList())

    fun add(entries: List<Entry>) {
        val arr = JSONArray()
        (all() + entries).takeLast(2000).forEach { arr.put(JSONObject().put("d", it.date).put("e", it.exercise).put("kg", it.kg).apply { it.reps?.let { r -> put("r", r) } }) }
        prefs.edit().putString("entries", arr.toString()).apply()
    }

    fun exercises(): List<String> = all().map { it.exercise }.distinct()

    private fun fmt(kg: Double) = if (kg % 1.0 == 0.0) kg.toInt().toString() else kg.toString()
    private fun day(ms: Long) = SimpleDateFormat("d MMM", Locale.getDefault()).format(Date(ms))

    /** What was lifted last time for [exercise], how long it has stayed at that weight, and what to try next. */
    fun report(exercise: String, now: Long = System.currentTimeMillis()): String = report(exercise, all(), now)

    fun summary(): String {
        val ex = exercises()
        if (ex.isEmpty()) return "Your workout log is empty. Tell me, for example: today I did bench press 40 kg and deadlift 100 kg."
        return ex.joinToString(" ") { report(it) }
    }

    companion object {
        private fun fmtKg(kg: Double) = if (kg % 1.0 == 0.0) kg.toInt().toString() else kg.toString()
        private fun dayOf(ms: Long) = SimpleDateFormat("d MMM", Locale.getDefault()).format(Date(ms))

        /** The advice for [exercise] from [entries]: the last weight, how long it has stayed there, and what to add. Pure, so it can be tested. */
        fun report(exercise: String, entries: List<Entry>, now: Long): String {
            val history = entries.filter { it.exercise == exercise }.sortedBy { it.date }
            if (history.isEmpty()) return "I don't have any $exercise in your log yet."
            val last = history.last()
            var since = last.date
            for (e in history.dropLast(1).reversed()) { if (e.kg == last.kg) since = e.date else break }
            // Days at this weight, counting up to now: three sessions a week apart at the same weight is two weeks.
            val days = ((last.date - since) / 86_400_000L).toInt()
            val weeks = (days + 3) / 7
            val sb = StringBuilder("You put ${fmtKg(last.kg)} kg on $exercise on ${dayOf(last.date)}")
            val previous = history.dropLast(1).lastOrNull { it.kg != last.kg }
            if (weeks >= 1) sb.append(", and it has been ${fmtKg(last.kg)} kg for ${if (weeks == 1) "a week" else "$weeks weeks"}")
            else if (previous != null) sb.append(if (last.kg > previous.kg) ", up from ${fmtKg(previous.kg)} kg on ${dayOf(previous.date)}" else ", after ${fmtKg(previous.kg)} kg on ${dayOf(previous.date)}")
            sb.append(". ")
            val lower = Regex("deadlift|squat|leg|calf|lunge|hip").containsMatchIn(exercise)
            val sinceLast = (now - last.date) / 86_400_000L
            when {
                weeks >= 2 -> sb.append("So this week, increase it: try ${fmtKg(last.kg + if (lower) 10.0 else 5.0)} kg.")
                weeks == 1 || sinceLast >= 7 -> sb.append("Try ${fmtKg(last.kg + if (lower) 5.0 else 2.5)} kg this week if it felt easy.")
                else -> sb.append("Keep it at ${fmtKg(last.kg)} kg until it feels easy, then add ${fmtKg(if (lower) 5.0 else 2.5)} kg.")
            }
            return sb.toString()
        }

        private val LEADING = Regex("^(?:and |also |then |today |yesterday |i |did |put |lifted |lift |added |add |log |logged |record |my |workout |gym |on |the )+")
        private val ITEM = Regex("""([a-z][a-z \-]{2,30}?)\s+(\d+(?:\.\d+)?)\s*(?:kg|kgs|kilo|kilos|kilogram|kilograms)\b(?:\s*(?:for|x)?\s*(\d+)\s*reps?)?""")
        private val KNOWN = listOf("bench press", "incline bench press", "deadlift", "squat", "overhead press", "shoulder press", "barbell row", "lat pulldown",
            "pull up", "bicep curl", "tricep extension", "leg press", "leg curl", "leg extension", "calf raise", "chest fly", "dumbbell press", "hip thrust")

        /** "today I did bench press 40 kg, deadlift 100 kg" -> two entries. Empty if the sentence has no weights. */
        fun parse(text: String, now: Long = System.currentTimeMillis()): List<Entry> {
            val t = text.lowercase().replace(Regex("[,;]| and "), " | ").replace('|', ' ')
            return ITEM.findAll(t).mapNotNull { m ->
                var name = m.groupValues[1].trim()
                name = LEADING.replace(name, "").trim()
                KNOWN.firstOrNull { name.endsWith(it) }?.let { name = it }
                name = name.replace("bench", "bench press").replace("press press", "press").replace("benchpress", "bench press")
                if (name.length < 3) null else Entry(now, normalize(name), m.groupValues[2].toDouble(), m.groupValues[3].toIntOrNull())
            }.toList()
        }

        fun normalize(name: String): String {
            val n = name.trim()
            // "bench presses" -> "bench press", but "press" and "glutes" stay as they are
            return if (n.endsWith("es") && n.removeSuffix("es").endsWith("ss")) n.removeSuffix("es") else n
        }

        /** Which logged exercise a question is about ("how much bench press last time" -> "bench press"). */
        fun mentioned(text: String, logged: List<String>): String? {
            val t = text.lowercase()
            return logged.firstOrNull { t.contains(it) } ?: KNOWN.firstOrNull { t.contains(it) }?.let { normalize(it) }
                ?: logged.firstOrNull { e -> e.split(' ').any { it.length > 3 && t.contains(it) } }
        }
    }
}
