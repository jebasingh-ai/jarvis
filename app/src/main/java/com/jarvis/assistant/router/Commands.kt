package com.jarvis.assistant.router

import com.jarvis.assistant.ai.AiMode

enum class VolumeChange { UP, DOWN, MUTE, UNMUTE, SET }
enum class MediaAction { PLAY, PAUSE, NEXT, PREVIOUS }
enum class QueryKind { TIME, DATE, BATTERY }
enum class RuntimeAction { DOWNLOAD, STATUS }

/** Things Jarvis can do straight away, without asking a language model. */
sealed interface FastCommand {
    data class OpenApp(val query: String) : FastCommand
    data class OpenInstalledApp(val packageName: String) : FastCommand

    /** key is one of: back, home, recents, notifications, quick_settings. */
    data class Press(val key: String) : FastCommand

    /** direction is one of: up, down, left, right. */
    data class Scroll(val direction: String) : FastCommand
    data class Volume(val change: VolumeChange, val percent: Int? = null) : FastCommand

    /** on = null means toggle. */
    data class Flashlight(val on: Boolean?) : FastCommand
    data class Media(val action: MediaAction) : FastCommand
    data class WebSearch(val query: String, val site: String = "google") : FastCommand

    /** "open YouTube and play Despacito": search in the YouTube app, pick the first video, check that it plays. */
    data class PlayYouTube(val query: String) : FastCommand
    data class Guide(val topic: GuideTopic?, val appName: String? = null) : FastCommand
    /** [turnOn] is what was asked for when [toggleRequested] (true = on, false = off, null = just flip it). */
    data class OpenSettings(val page: String, val toggleRequested: Boolean = false, val turnOn: Boolean? = null) : FastCommand
    data object OpenCamera : FastCommand
    data class SetAlarm(val hour: Int, val minute: Int) : FastCommand
    data class SetTimer(val seconds: Int) : FastCommand
    data class Dial(val number: String) : FastCommand

    /** "call Rahul": the name is looked up in the contacts, never guessed between two people. */
    data class CallContact(val name: String) : FastCommand

    /** "At 6 am turn on Wi-Fi": do [text] at that time (unlocking the phone first and locking it again after), even without internet. */
    data class ScheduleTask(val text: String, val atMillis: Long, val repeatDaily: Boolean = false) : FastCommand

    /** "Remind me to take my tablet at 8 pm": a reminder with sound and a pop-up at that time. */
    data class Remind(val text: String, val atMillis: Long, val repeatDaily: Boolean = false) : FastCommand

    /** "Today I did bench press 40 kg and deadlift 100 kg": saved to the workout log. */
    data class LogWorkout(val text: String) : FastCommand

    /** "How much bench press did I do last time?" */
    data class WorkoutQuery(val text: String) : FastCommand

    /** One of the person's own phrases ("turn on the fan"): opens its web address (a smart-home webhook). */
    data class Custom(val phrase: String, val url: String) : FastCommand

    /** "Call Jio care and tell happy birthday": calls now, and when it is answered says [message] aloud, then hangs up. */
    data class CallWithMessage(val name: String, val message: String) : FastCommand

    /** "Who am I?" / "what do you know about me": answered from the About you notes and remembered facts. */
    data object AboutMe : FastCommand

    /** A sum, percentage or unit conversion, answered without internet or a model. */
    data class Calc(val text: String) : FastCommand

    /** "What can you do?" */
    data object Help : FastCommand

    /** "Brief me": the time, battery, what is coming up today and the last workout, all from the phone. */
    data object Briefing : FastCommand

    /** "What's scheduled?" */
    data object ListScheduled : FastCommand

    /** "Call Rahul tomorrow at 5 pm and tell him I'll be late": unlock, call at that time, say [message] aloud, then hang up. */
    data class ScheduleCall(val name: String, val atMillis: Long, val message: String) : FastCommand
    data class TapText(val text: String) : FastCommand
    data class TypeText(val text: String) : FastCommand
    data object Screenshot : FastCommand
    data object LockScreen : FastCommand

    /** "unlock the phone": wakes the screen, dismisses the lock screen and enters the saved PIN if there is one. */
    data object Unlock : FastCommand
    data class Ask(val kind: QueryKind) : FastCommand
    data class SetMode(val mode: AiMode) : FastCommand
    data class SetLanguage(val lang: String) : FastCommand

    /** "download the offline model" / "is the local model running". */
    data class RuntimeControl(val action: RuntimeAction) : FastCommand
}

/** Commands about Jarvis's own memory. Only ever created from what the user said, never from model or screen text. */
sealed interface MemoryIntent {
    /** "When I say [phrase], open [target]." */
    data class TeachApp(val phrase: String, val target: String) : MemoryIntent

    /** "When I say [phrase], I mean [meaning]": how this user sounds, applied to everything they say afterwards. */
    data class TeachPhrase(val phrase: String, val meaning: String) : MemoryIntent

    /** [style] is true for preferences about how to answer (short answers, language). */
    data class Remember(val text: String, val style: Boolean) : MemoryIntent
    data class Forget(val what: String) : MemoryIntent
    data object ListAll : MemoryIntent
}
