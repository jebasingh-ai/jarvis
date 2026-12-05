package com.jarvis.assistant.voice

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeWordMatchTest {
    @Test fun hearsJarvisHoweverItIsSpelled() {
        for (t in listOf("jarvis", "Hey Jarvis", "hey jarvis open the camera", "jar vis", "hey jar vis", "hey jervis", "hey harvis", "hi jarves", "okay jarvis", "hey jarvish", "hey sarvis", "hay charvis", "jaarvis"))
            assertTrue(t, VoiceInput.heardWakeWord(t))
    }

    @Test fun ignoresOtherSpeech() {
        for (t in listOf("", "open the camera", "hey siri", "service station", "travis is here", "harvest festival", "marvellous", "i was talking about it yesterday with jarvis"))
            assertFalse(t, VoiceInput.heardWakeWord(t))
    }
}
