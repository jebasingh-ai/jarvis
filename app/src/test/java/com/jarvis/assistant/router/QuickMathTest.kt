package com.jarvis.assistant.router

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QuickMathTest {
    @Test fun sums() {
        assertEquals("12 times 7 is 84.", QuickMath.answer("what is 12 times 7"))
        assertEquals("25 plus 36 is 61.", QuickMath.answer("25 plus 36"))
        assertEquals("Twelve times seven is 84.".lowercase(), QuickMath.answer("twelve times seven")!!.lowercase())
        assertEquals("100 divided by 8 is 12.5.", QuickMath.answer("calculate 100 divided by 8"))
        assertEquals("2 to the power of 10 is 1024.", QuickMath.answer("what is 2 to the power of 10"))
    }

    @Test fun percentagesAndRoots() {
        assertEquals("15 percent of 2400 is 360.", QuickMath.answer("what is 15 percent of 2400"))
        assertEquals("Square root of 144 is 12.", QuickMath.answer("what is the square root of 144"))
        assertEquals("Half of 90 is 45.", QuickMath.answer("what is half of 90"))
    }

    @Test fun conversions() {
        assertEquals("5 kilometers is 3.1069 miles.", QuickMath.answer("convert 5 kilometers to miles"))
        assertEquals("10 kilograms is 22.0462 pounds.", QuickMath.answer("what is 10 kg in pounds"))
        assertEquals("98.6 degrees Fahrenheit is 37 degrees Celsius.", QuickMath.answer("98.6 fahrenheit in celsius"))
        assertEquals("100 degrees Celsius is 212 degrees Fahrenheit.", QuickMath.answer("what is 100 celsius in fahrenheit"))
    }

    @Test fun notMathIsLeftAlone() {
        assertNull(QuickMath.answer("call 100"))
        assertNull(QuickMath.answer("what is the weather"))
        assertNull(QuickMath.answer("open camera"))
        assertNull(QuickMath.answer("bench press 40 kg"))
        assertNull(QuickMath.answer("5"))
    }
}
