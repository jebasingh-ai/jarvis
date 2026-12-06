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
}
