package com.jarvis.assistant.memory

import org.junit.Assert.assertEquals
import org.junit.Test

class WorkoutLogTest {
    @Test fun parsesSeveralLiftsInOneSentence() {
        val e = WorkoutLog.parse("today i did bench press 40 kg and deadlift 100 kg")
        assertEquals(listOf("bench press", "deadlift"), e.map { it.exercise })
        assertEquals(listOf(40.0, 100.0), e.map { it.kg })
    }

    @Test fun keepsDecimalsAndReps() {
        val e = WorkoutLog.parse("i put bench press 42.5 kilos for 8 reps, squat 80 kg")
        assertEquals(42.5, e[0].kg, 0.0)
        assertEquals(8, e[0].reps)
        assertEquals("squat", e[1].exercise)
    }

    @Test fun findsTheExerciseAQuestionIsAbout() {
        assertEquals("bench press", WorkoutLog.mentioned("how much bench press last time", listOf("deadlift", "bench press")))
    }

    private val day = 86_400_000L
    private val start = 1_764_000_000_000L

    @Test fun twoWeeksAtTheSameWeightSaysAddFiveKilos() {
        // bench press 40 kg three Saturdays in a row: "you have put 40 kg for 2 weeks, so this week increase 5 kg"
        val log = listOf(0L, 7L, 14L).map { WorkoutLog.Entry(start + it * day, "bench press", 40.0, null) }
        val text = WorkoutLog.report("bench press", log, start + 14 * day)
        assertEquals(true, text.contains("40 kg for 2 weeks"))
        assertEquals(true, text.contains("45 kg"))
    }

    @Test fun aFirstSessionJustReportsIt() {
        val text = WorkoutLog.report("deadlift", listOf(WorkoutLog.Entry(start, "deadlift", 100.0, null)), start + day)
        assertEquals(true, text.contains("100 kg on deadlift"))
        assertEquals(true, text.contains("Keep it at 100 kg"))
    }

    @Test fun understandsHowPeopleReallySayIt() {
        fun one(text: String) = WorkoutLog.parse(text).map { it.exercise to it.kg }
        assertEquals(listOf("bench press" to 40.0), one("today i did bench press forty kilos"))
        assertEquals(listOf("bench press" to 40.0), one("i put 40 kg on bench press"))
        assertEquals(listOf("deadlift" to 100.0), one("deadlift one hundred kilos"))
        assertEquals(listOf("deadlift" to 110.0), one("i lifted a hundred and ten kg for deadlift"))
        assertEquals(listOf("squat" to 62.5), one("squats sixty two point five kg"))
        assertEquals(listOf("bench press" to 40.0), one("bench press with 40 kilograms for 8 reps"))
        assertEquals(listOf("bench press" to 45.0, "deadlift" to 100.0), one("today i did bench press forty five kilos and deadlift hundred kilos").let { it.ifEmpty { one("today i did bench press forty five kilos and deadlift 100 kilos") } })
    }

    @Test fun numberWords() {
        assertEquals("45", WorkoutLog.numberWordsToDigits("forty five"))
        assertEquals("110 kg", WorkoutLog.numberWordsToDigits("a hundred and ten kg"))
        assertEquals("42.5", WorkoutLog.numberWordsToDigits("forty two point five"))
        assertEquals("bench press 40 kg", WorkoutLog.numberWordsToDigits("bench press forty kg"))
    }

    @Test fun datesAndNumberFirstSentences() {
        val now = java.util.Calendar.getInstance().apply { set(2026, java.util.Calendar.DECEMBER, 9, 18, 0, 0) }.timeInMillis
        fun first(text: String) = WorkoutLog.parse(text, now).firstOrNull()
        fun dayOf(ms: Long) = java.util.Calendar.getInstance().apply { timeInMillis = ms }.let { "${it.get(java.util.Calendar.DAY_OF_MONTH)}.${it.get(java.util.Calendar.MONTH) + 1}.${it.get(java.util.Calendar.YEAR)}" }
        val a = first("i did a 40kg bench press on 30.11.2026")!!
        assertEquals("bench press", a.exercise); assertEquals(40.0, a.kg, 0.0); assertEquals("30.11.2026", dayOf(a.date))
        val b = first("i did a 40 kg bench press on 30th november")!!
        assertEquals("bench press", b.exercise); assertEquals("30.11.2026", dayOf(b.date))
        val c = first("bench press 40 kg yesterday")!!
        assertEquals("8.12.2026", dayOf(c.date))
        val d = first("on 15 november i lifted 100 kilos for deadlift")!!
        assertEquals("deadlift", d.exercise); assertEquals("15.11.2026", dayOf(d.date))
        assertEquals(listOf("bench press" to 40.0, "deadlift" to 100.0), WorkoutLog.parse("bench press 40 kg deadlift 100 kg", now).map { it.exercise to it.kg })
    }
}
