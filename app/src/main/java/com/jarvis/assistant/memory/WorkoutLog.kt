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

    /** Removes one logged entry (matched by its date, exercise and weight). */
    fun remove(entry: Entry) {
        val keep = all().filterNot { it.date == entry.date && it.exercise == entry.exercise && it.kg == entry.kg }
        val arr = JSONArray()
        keep.forEach { arr.put(JSONObject().put("d", it.date).put("e", it.exercise).put("kg", it.kg).apply { it.reps?.let { r -> put("r", r) } }) }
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

        private val LEADING = Regex("^(?:and |also |then |today |yesterday |this morning |tonight |i |did |put |lifted |lift |lifting |added |add |log |logged |record |my |workout |gym |on |the |a |an |some |did |do |done |completed |finished )+")
        private val UNIT = "(?:kg|kgs|kilo|kilos|kilogram|kilograms|kilogramme|kilogrammes|k g|lb|lbs|pound|pounds)"
        // "bench press 40 kg", "bench press with 40 kg", "bench press at forty kilos"
        private val FORWARD = Regex("""([a-z][a-z \-]{2,30}?)\s+(?:with |at |of |for |using |is |was |did |put |lifted )*(\d+(?:\.\d+)?)\s*($UNIT)\b(?:\s*(?:for|x)?\s*(\d+)\s*reps?)?""")
        // "40 kg on bench press", "40 kilos for deadlift"
        private val BACKWARD = Regex("""(\d+(?:\.\d+)?)\s*($UNIT)\s+(?:(?:on|for|in|of|at|with|during)\s+)?(?:the\s+|a\s+|an\s+)?([a-z][a-z \-]{2,30}?)(?=\s+(?:and|then|also|for|with|reps?|sets?|today|yesterday)\b|[,.;]|$)""")
        private val KNOWN = listOf("incline bench press", "bench press", "deadlift", "squat", "overhead press", "shoulder press", "military press", "barbell row", "lat pulldown",
            "pull up", "bicep curl", "tricep extension", "tricep pushdown", "leg press", "leg curl", "leg extension", "calf raise", "chest fly", "dumbbell press", "hip thrust",
            "chest press", "lunge", "dip", "push up", "curl", "row", "snatch", "clean and jerk")
        private val ONES = mapOf("zero" to 0, "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9, "ten" to 10,
            "eleven" to 11, "twelve" to 12, "thirteen" to 13, "fourteen" to 14, "fifteen" to 15, "sixteen" to 16, "seventeen" to 17, "eighteen" to 18, "nineteen" to 19)
        private val TENS = mapOf("twenty" to 20, "thirty" to 30, "forty" to 40, "fifty" to 50, "sixty" to 60, "seventy" to 70, "eighty" to 80, "ninety" to 90)

        /** The number starting at [words][i], as digits, and how many words it used: "forty five" -> ("45", 2), "a hundred and ten" -> ("110", 5). */
        private fun numberAt(words: List<String>, i: Int): Pair<String, Int>? {
            fun w(k: Int) = words.getOrNull(k)?.trim(',', ';', '.')
            var k = i
            var total = 0
            var found = false
            if ((w(k) == "a" || w(k) == "one") && w(k + 1) == "hundred") { total = 100; k += 2; found = true; if (w(k) == "and") k++ }
            else if (w(k) == "hundred") { total = 100; k += 1; found = true; if (w(k) == "and") k++ } // "hundred kilos"
            val tens = TENS[w(k)]
            val ones = ONES[w(k)]
            when {
                tens != null -> { total += tens; k++; found = true; ONES[w(k)]?.takeIf { it in 1..9 }?.let { total += it; k++ } }
                ones != null && (found || w(i) != "a") -> { total += ones; k++; found = true }
            }
            if (!found) return null
            var text = total.toString()
            if (w(k) == "point") {
                val frac = ONES[w(k + 1)]
                if (frac != null && frac in 0..9) { text += ".$frac"; k += 2 }
            }
            return text to (k - i)
        }

        /** "forty five" -> "45", "a hundred and ten" -> "110", "forty two point five" -> "42.5". Digits are left alone. */
        fun numberWordsToDigits(text: String): String {
            val words = text.split(' ')
            val out = ArrayList<String>()
            var i = 0
            while (i < words.size) {
                val n = numberAt(words, i)
                if (n != null) { out += n.first; i += n.second } else { out += words[i]; i++ }
            }
            return out.joinToString(" ")
        }

        /** "today I did bench press 40 kg and deadlift 100 kg" -> two entries. Empty if the sentence has no weights. */
        fun parse(text: String, now: Long = System.currentTimeMillis()): List<Entry> {
            val (when0, withoutDate) = extractDate(text.lowercase(), now)
            val stamp = when0 ?: now
            return parseWeights(withoutDate, stamp)
        }

        private val MONTHS = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
        private val DAYS = listOf("sunday", "monday", "tuesday", "wednesday", "thursday", "friday", "saturday")

        /** Finds a date in what was said ("30.11.2026", "30th November", "yesterday", "last Monday"): when it was, and the text without it. */
        fun extractDate(text: String, now: Long): Pair<Long?, String> {
            val cal = java.util.Calendar.getInstance().apply { timeInMillis = now; set(java.util.Calendar.HOUR_OF_DAY, 12); set(java.util.Calendar.MINUTE, 0); set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0) }
            fun fix(day: Int, month: Int, year: Int?): Long? {
                if (day !in 1..31 || month !in 0..11) return null
                val c = java.util.Calendar.getInstance().apply { timeInMillis = cal.timeInMillis; set(java.util.Calendar.DAY_OF_MONTH, 1); set(java.util.Calendar.MONTH, month); set(java.util.Calendar.DAY_OF_MONTH, day) }
                if (year != null) c.set(java.util.Calendar.YEAR, if (year < 100) 2000 + year else year)
                else if (c.timeInMillis > now + 7 * 86_400_000L) c.add(java.util.Calendar.YEAR, -1) // "30 November" said in January means last year
                return c.timeInMillis
            }
            // 30.11.2026, 30/11/2026, 30-11-26 (day first)
            Regex("""\b(?:on |dated )?(\d{1,2})[./-](\d{1,2})[./-](\d{2,4})\b""").find(text)?.let { m ->
                var d = m.groupValues[1].toInt(); var mo = m.groupValues[2].toInt()
                if (mo > 12 && d <= 12) { val x = d; d = mo; mo = x }
                fix(d, mo - 1, m.groupValues[3].toInt())?.let { return it to text.removeRange(m.range) }
            }
            val monthPattern = MONTHS.joinToString("|") { "$it[a-z]*" }
            Regex("""\b(?:on |dated )?(\d{1,2})(?:st|nd|rd|th)?(?: of)? ($monthPattern)\b(?:,? (\d{4}))?""").find(text)?.let { m ->
                val mo = MONTHS.indexOfFirst { m.groupValues[2].startsWith(it) }
                fix(m.groupValues[1].toInt(), mo, m.groupValues[3].toIntOrNull())?.let { return it to text.removeRange(m.range) }
            }
            Regex("""\b(?:on )?($monthPattern) (\d{1,2})(?:st|nd|rd|th)?\b(?:,? (\d{4}))?""").find(text)?.let { m ->
                val mo = MONTHS.indexOfFirst { m.groupValues[1].startsWith(it) }
                fix(m.groupValues[2].toInt(), mo, m.groupValues[3].toIntOrNull())?.let { return it to text.removeRange(m.range) }
            }
            Regex("""\bday before yesterday\b""").find(text)?.let { m -> cal.add(java.util.Calendar.DAY_OF_YEAR, -2); return cal.timeInMillis to text.removeRange(m.range) }
            Regex("""\byesterday\b""").find(text)?.let { m -> cal.add(java.util.Calendar.DAY_OF_YEAR, -1); return cal.timeInMillis to text.removeRange(m.range) }
            Regex("""\b(?:last|on|this past) (${DAYS.joinToString("|")})\b""").find(text)?.let { m ->
                val target = DAYS.indexOf(m.groupValues[1]) + 1
                var back = (cal.get(java.util.Calendar.DAY_OF_WEEK) - target + 7) % 7
                if (back == 0) back = 7
                cal.add(java.util.Calendar.DAY_OF_YEAR, -back)
                return cal.timeInMillis to text.removeRange(m.range)
            }
            return null to text
        }

        private fun parseWeights(text: String, now: Long): List<Entry> {
            val t = numberWordsToDigits(text.lowercase().replace(Regex("[,;]| and "), " | ").replace('|', ' ').replace(Regex("\\s+"), " "))
            val found = ArrayList<Entry>()
            fun kg(value: String, unit: String): Double = value.toDouble().let { if (unit.startsWith("lb") || unit.startsWith("pound")) Math.round(it / 2.20462 * 2) / 2.0 else it }
            fun clean(raw: String): String? {
                var name = raw.trim().replace(Regex("\\s+(with|at|of|for|on|using|did|put|lifted|is|was)$"), "")
                name = LEADING.replace(name, "").trim()
                KNOWN.firstOrNull { name.endsWith(it) || name.contains(it) }?.let { name = it }
                name = name.replace(Regex("^bench$"), "bench press").replace("benchpress", "bench press").replace("dead lift", "deadlift").replace("pull ups", "pull up").replace("squats", "squat")
                return if (name.length < 3) null else normalize(name)
            }
            val used = ArrayList<IntRange>()
            for (m in FORWARD.findAll(t)) {
                val name = clean(m.groupValues[1]) ?: continue
                found += Entry(now, name, kg(m.groupValues[2], m.groupValues[3]), m.groupValues[4].toIntOrNull())
                used += m.range
            }
            for (m in BACKWARD.findAll(t)) {
                if (used.any { it.first <= m.range.last && m.range.first <= it.last }) continue // overlaps one already read
                val name = clean(m.groupValues[3]) ?: continue
                if (found.any { it.exercise == name && it.kg == kg(m.groupValues[1], m.groupValues[2]) }) continue
                found += Entry(now, name, kg(m.groupValues[1], m.groupValues[2]), null)
            }
            return found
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
