package com.jarvis.assistant.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

class WakeTemplatesTest {
    /** A made-up "word": a few tones that glide, with a little random variation in speed and pitch, like one person saying it repeatedly. */
    private fun word(freqs: List<Double>, speed: Double, seed: Int): FloatArray {
        val rnd = Random(seed)
        val out = ArrayList<Float>()
        repeat(1600) { out += (rnd.nextFloat() - 0.5f) * 0.002f } // quiet before
        for ((k, f) in freqs.withIndex()) {
            val n = (4000 * speed).toInt()
            for (i in 0 until n) {
                val env = sin(PI * i / n)
                out += (0.4 * env * (sin(2 * PI * f * (1 + 0.1 * k) * i / 16000) + 0.4 * sin(2 * PI * f * 2.1 * i / 16000))).toFloat()
            }
        }
        repeat(1600) { out += (rnd.nextFloat() - 0.5f) * 0.002f }
        return out.toFloatArray()
    }

    @Test fun learnsOnesVoiceAndRejectsOtherWords() {
        val mine = listOf(300.0, 520.0, 410.0)
        val other = listOf(700.0, 250.0, 900.0, 330.0)
        val t = WakeTemplates(File.createTempFile("wake", ".bin"))
        assertTrue(t.enroll((0 until 5).map { word(mine, 0.9 + 0.05 * it, it) }))
        assertTrue(t.isReady)
        val same = t.distance(word(mine, 1.0, 99))
        val different = t.distance(word(other, 1.0, 98))
        assertTrue("same=$same different=$different", same < t.threshold)
        assertTrue("same=$same different=$different", different > t.threshold)
    }

    @Test fun tooFewRecordingsAreRefused() {
        val t = WakeTemplates(File.createTempFile("wake", ".bin"))
        assertTrue(!t.enroll(listOf(word(listOf(300.0), 1.0, 1))))
    }

    @Test fun survivesBeingSavedAndLoaded() {
        val file = File.createTempFile("wake", ".bin")
        val a = WakeTemplates(file)
        a.enroll((0 until 4).map { word(listOf(300.0, 500.0), 1.0 + 0.03 * it, it) })
        val b = WakeTemplates(file).also { it.load() }
        assertEquals(a.count(), b.count())
        assertEquals(a.threshold, b.threshold, 1e-9)
    }

    @Test fun keepsLearningFromUseButIgnoresOtherSounds() {
        val mine = listOf(300.0, 520.0, 410.0)
        val other = listOf(700.0, 250.0, 900.0, 330.0)
        val t = WakeTemplates(File.createTempFile("wake", ".bin"))
        assertTrue(t.enroll((0 until 4).map { word(mine, 0.9 + 0.05 * it, it) }))
        assertTrue(t.learn(word(mine, 1.12, 40)))          // another way of saying it: learned
        assertEquals(5, t.count())
        assertTrue(!t.learn(word(other, 1.0, 41)))          // a different sound (a false wake-up) is not learned
        assertEquals(5, t.count())
    }

    @Test fun moreRecordingsCanBeAddedLater() {
        val mine = listOf(300.0, 520.0, 410.0)
        val t = WakeTemplates(File.createTempFile("wake", ".bin"))
        assertTrue(t.enroll((0 until 3).map { word(mine, 0.9 + 0.05 * it, it) }))
        assertTrue(t.enroll((10 until 20).map { word(mine, 0.85 + 0.03 * (it % 8), it) }, append = true))
        assertEquals(13, t.count())
        assertTrue(t.distance(word(mine, 1.0, 77)) < t.threshold)
    }
}
