package com.jarvis.assistant.router

import java.util.Calendar

/** Finds a day and time in a sentence ("tomorrow at 5 pm", "in 20 minutes", "on 10th at 6:30 am"). Pure logic, unit-tested. */
object WhenParser {
    class Found(val atMillis: Long, val start: Int, val end: Int)

    private val UNITS = mapOf("zero" to 0, "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9,
        "ten" to 10, "eleven" to 11, "twelve" to 12, "thirteen" to 13, "fourteen" to 14, "fifteen" to 15, "sixteen" to 16, "seventeen" to 17,
        "eighteen" to 18, "nineteen" to 19)
    private val TENS = mapOf("twenty" to 20, "thirty" to 30, "forty" to 40, "fifty" to 50, "sixty" to 60, "seventy" to 70, "eighty" to 80, "ninety" to 90)
    private const val NUMBER_PATTERN = """\d+|a couple of|a few|an?|half an?|(?:twenty|thirty|forty|fifty|sixty|seventy|eighty|ninety)(?:[ -](?:one|two|three|four|five|six|seven|eight|nine))?|""" +
        """one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|thirteen|fourteen|fifteen|sixteen|seventeen|eighteen|nineteen|hundred"""

    /** "30", "thirty", "forty five", "a", "half a" -> a number of units (1.0 for "a", 0.5 for "half a"). */
    private fun amount(text: String): Double? {
        val t = text.trim().lowercase().replace('-', ' ')
        t.toDoubleOrNull()?.let { return it }
        return when {
            t == "a" || t == "an" -> 1.0
            t.startsWith("half") -> 0.5
            t == "a couple of" -> 2.0
            t == "a few" -> 3.0
            t == "hundred" -> 100.0
            else -> {
                val parts = t.split(' ')
                val ten = TENS[parts[0]]
                if (ten != null) ten + (parts.getOrNull(1)?.let { UNITS[it] } ?: 0).toDouble() else UNITS[t]?.toDouble()
            }
        }
    }

    private val WEEKDAYS = listOf("sunday", "monday", "tuesday", "wednesday", "thursday", "friday", "saturday")
    private val MONTHS = listOf("january", "february", "march", "april", "may", "june", "july", "august", "september", "october", "november", "december")

    private val RELATIVE = Regex("""\b(?:in|after|within|for the next) ($NUMBER_PATTERN)(?: and a half)? (seconds?|secs?|minutes?|mins?|hours?|hrs?)\b""")
    private val RELATIVE_HALF = Regex("""\b(?:in|after) (half an hour|an hour and a half|a quarter of an hour|a minute|an hour)\b""")
    private val CLOCK = Regex("""\bat (\d{1,2})(?:[: ](\d{2}))?\s*(a\.?m\.?|p\.?m\.?)?(?=\s|$)|\bat (noon|midnight)\b""")
    private val DAY_NUMBER = Regex("""\bon (?:the )?(\d{1,2})(?:st|nd|rd|th)?(?: of)?(?: (${MONTHS.joinToString("|")}))?\b""")
    private val DAY_WORD = Regex("""\b(tomorrow|today|tonight|${WEEKDAYS.joinToString("|")})\b""")

    fun find(text: String, now: Long = System.currentTimeMillis()): Found? {
        val t = text.lowercase()
        RELATIVE_HALF.find(t)?.let { m ->
            val minutes = when (m.groupValues[1]) { "half an hour" -> 30.0; "an hour and a half" -> 90.0; "a quarter of an hour" -> 15.0; "a minute" -> 1.0; else -> 60.0 }
            return Found(now + (minutes * 60_000).toLong(), m.range.first, m.range.last + 1)
        }
        RELATIVE.find(t)?.let { m ->
            var n = amount(m.groupValues[1]) ?: return@let
            if (m.value.contains("and a half")) n += 0.5
            val unitMs = when {
                m.groupValues[2].startsWith("s") -> 1_000L
                m.groupValues[2].startsWith("h") -> 3_600_000L
                else -> 60_000L
            }
            return Found(now + (n * unitMs).toLong(), m.range.first, m.range.last + 1)
        }
        val cal = Calendar.getInstance().apply { timeInMillis = now; set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }
        var start = Int.MAX_VALUE
        var end = 0
        var dayGiven = false
        fun mark(r: IntRange) { start = minOf(start, r.first); end = maxOf(end, r.last + 1) }

        DAY_WORD.find(t)?.let { m ->
            mark(m.range); dayGiven = true
            when (val w = m.groupValues[1]) {
                "tomorrow" -> cal.add(Calendar.DAY_OF_YEAR, 1)
                "today", "tonight" -> Unit
                else -> {
                    val target = WEEKDAYS.indexOf(w) + 1
                    var add = (target - cal.get(Calendar.DAY_OF_WEEK) + 7) % 7
                    if (add == 0) add = 7
                    cal.add(Calendar.DAY_OF_YEAR, add)
                }
            }
        }
        DAY_NUMBER.find(t)?.let { m ->
            val day = m.groupValues[1].toInt()
            if (day in 1..31) {
                mark(m.range); dayGiven = true
                val monthName = m.groupValues[2]
                if (monthName.isNotEmpty()) cal.set(Calendar.MONTH, MONTHS.indexOf(monthName))
                cal.set(Calendar.DAY_OF_MONTH, day)
                if (cal.timeInMillis < now && monthName.isEmpty()) cal.add(Calendar.MONTH, 1) // "on the 10th" means the next 10th
            }
        }
        var timeGiven = false
        CLOCK.find(t)?.let { m ->
            mark(m.range); timeGiven = true
            when {
                m.groupValues[4] == "noon" -> { cal.set(Calendar.HOUR_OF_DAY, 12); cal.set(Calendar.MINUTE, 0) }
                m.groupValues[4] == "midnight" -> { cal.set(Calendar.HOUR_OF_DAY, 0); cal.set(Calendar.MINUTE, 0); cal.add(Calendar.DAY_OF_YEAR, 1) }
                else -> {
                    var hour = m.groupValues[1].toInt()
                    val minute = m.groupValues[2].ifEmpty { "0" }.toInt()
                    val mer = m.groupValues[3].replace(".", "").replace(" ", "")
                    if (mer == "pm" && hour < 12) hour += 12
                    if (mer == "am" && hour == 12) hour = 0
                    // "at 5" with no am/pm: the next 5 o'clock that is still ahead, taking daytime hours as evening if needed
                    if (mer.isEmpty() && hour in 1..11 && !dayGiven) {
                        cal.set(Calendar.HOUR_OF_DAY, hour); cal.set(Calendar.MINUTE, minute)
                        if (cal.timeInMillis <= now) hour += 12
                    }
                    cal.set(Calendar.HOUR_OF_DAY, hour % 24); cal.set(Calendar.MINUTE, minute)
                }
            }
        }
        if (!dayGiven && !timeGiven) return null
        if (!timeGiven) { cal.set(Calendar.HOUR_OF_DAY, 9); cal.set(Calendar.MINUTE, 0) } // a date with no time: 9 in the morning
        if (!dayGiven && cal.timeInMillis <= now) cal.add(Calendar.DAY_OF_YEAR, 1)
        return Found(cal.timeInMillis, start, end)
    }
}
