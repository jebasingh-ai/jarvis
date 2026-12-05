package com.jarvis.assistant.contacts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ContactMatcherTest {
    private fun c(id: Long, n: String) = ContactEntry(id, n, listOf(PhoneNumber("9", "mobile")))

    @Test fun tamilSpellingsAndScript() {
        val list = listOf(c(1, "கார்த்திக்"), c(2, "Murugan Anna"), c(3, "Sivakumar"), c(4, "Bala Mama"), c(5, "Priya"))
        assertEquals(listOf("Murugan Anna"), ContactMatcher.find("muruhan", list).matches.map { it.name })
        assertEquals(listOf("Sivakumar"), ContactMatcher.find("shivakumaar", list).matches.map { it.name })
        assertEquals(listOf("Priya"), ContactMatcher.find("priyaa", list).matches.map { it.name })
        assertEquals(listOf("கார்த்திக்"), ContactMatcher.find("kaarthik", list).matches.map { it.name })
    }

    @Test fun twoSimilarNamesAreAmbiguous() {
        val list = listOf(c(1, "Karthick"), c(2, "Kaarthik"), c(3, "Priya")) // two spellings of one sound: Jarvis asks which one
        assertTrue(ContactMatcher.find("karthik", list).ambiguous)
    }

    @Test fun mamaIsNotMom() {
        val list = listOf(c(1, "Bala Mama"))
        assertTrue(ContactMatcher.find("amma", list).matches.isEmpty())
    }
}
