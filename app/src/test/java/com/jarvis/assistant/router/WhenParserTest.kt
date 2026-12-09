package com.jarvis.assistant.router

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class WhenParserTest {
    private val now = Calendar.getInstance().apply { set(2026, Calendar.DECEMBER, 5, 12, 0, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis

    private fun at(text: String): Calendar? = WhenParser.find(text, now)?.let { Calendar.getInstance().apply { timeInMillis = it.atMillis } }

    @Test fun clockTimes() {
        at("at 5 pm")!!.let { assertEquals(17, it.get(Calendar.HOUR_OF_DAY)); assertEquals(5, it.get(Calendar.DAY_OF_MONTH)) }
        at("at 9 am")!!.let { assertEquals(9, it.get(Calendar.HOUR_OF_DAY)); assertEquals(6, it.get(Calendar.DAY_OF_MONTH)) } // already past today
        at("tomorrow at 6:30 pm")!!.let { assertEquals(18, it.get(Calendar.HOUR_OF_DAY)); assertEquals(30, it.get(Calendar.MINUTE)); assertEquals(6, it.get(Calendar.DAY_OF_MONTH)) }
    }

    @Test fun datesAndRelativeTimes() {
        at("on 10th at 6 am")!!.let { assertEquals(10, it.get(Calendar.DAY_OF_MONTH)); assertEquals(6, it.get(Calendar.HOUR_OF_DAY)) }
        at("on 20th of january at 8 pm")!!.let { assertEquals(Calendar.JANUARY, it.get(Calendar.MONTH)); assertEquals(20, it.get(Calendar.DAY_OF_MONTH)) }
        assertEquals(now + 20 * 60_000L, WhenParser.find("in 20 minutes", now)!!.atMillis)
        assertEquals(now + 2 * 3_600_000L, WhenParser.find("in two hours", now)!!.atMillis)
        assertNull(WhenParser.find("hello there", now))
        assertTrue(at("on monday at 7 am")!!.get(Calendar.DAY_OF_WEEK) == Calendar.MONDAY)
    }

    @Test fun secondsAndSpokenNumbers() {
        assertEquals(now + 30_000L, WhenParser.find("in 30 seconds", now)!!.atMillis)
        assertEquals(now + 30_000L, WhenParser.find("after thirty seconds", now)!!.atMillis)
        assertEquals(now + 45 * 60_000L, WhenParser.find("in forty five minutes", now)!!.atMillis)
        assertEquals(now + 30 * 60_000L, WhenParser.find("in half an hour", now)!!.atMillis)
        assertEquals(now + 90 * 60_000L, WhenParser.find("in an hour and a half", now)!!.atMillis)
        assertEquals(now + 60_000L, WhenParser.find("in a minute", now)!!.atMillis)
        assertEquals(now + 2 * 3_600_000L, WhenParser.find("in two hours", now)!!.atMillis)
    }
}
