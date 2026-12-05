package com.jarvis.assistant.router

import java.util.Calendar

/** Finds a day and time in a sentence ("tomorrow at 5 pm", "in 20 minutes", "on 10th at 6:30 am"). Pure logic, unit-tested. */
object WhenParser {
    class Found(val atMillis: Long, val start: Int, val end: Int)

    private val NUMBER_WORDS = mapOf("a" to 1, "an" to 1, "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6, "ten" to 10,
        "fifteen" to 15, "twenty" to 20, "thirty" to 30, "forty" to 40, "forty five" to 45, "sixty" to 60)
    private val WEEKDAYS = listOf("sunday", "monday", "tuesday", "wednesday", "thursday", "friday", "saturday")
    private val MONTHS = listOf("january", "february", "march", "april", "may", "june", "july", "august", "september", "october", "november", "december")

    private val RELATIVE = Regex("""\bin (\d+|a|an|one|two|three|four|five|six|ten|fifteen|twenty|thirty|forty five|forty|sixty) (minutes?|mins?|hours?|hrs?)\b""")
    private val CLOCK = Regex("""\bat (\d{1,2})(?:[: ](\d{2}))?\s*(a\.?m\.?|p\.?m\.?)?(?=\s|$)|\bat (noon|midnight)\b""")
    private val DAY_NUMBER = Regex("""\bon (?:the )?(\d{1,2})(?:st|nd|rd|th)?(?: of)?(?: (${MONTHS.joinToString("|")}))?\b""")
    private val DAY_WORD = Regex("""\b(tomorrow|today|tonight|${WEEKDAYS.joinToString("|")})\b""")

    fun find(text: String, now: Long = System.currentTimeMillis()): Found? {
        val t = text.lowercase()
        RELATIVE.find(t)?.let { m ->
            val n = m.groupValues[1].toIntOrNull() ?: NUMBER_WORDS[m.groupValues[1]] ?: return@let
            val unit = if (m.groupValues[2].startsWith("h")) 60 else 1
            return Found(now + n * unit * 60_000L, m.range.first, m.range.last + 1)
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
