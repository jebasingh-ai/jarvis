package com.jarvis.assistant.ai

/** How Jarvis chooses between the on-phone model and cloud providers. Simple phone actions never depend on this. */
enum class AiMode {
    /** Decide per request: local Qwen for short simple chat, cloud for hard, current-info or Hindi/Hinglish requests. */
    AUTO,

    /** Prefer cloud providers when the internet works; the local model is the fallback. */
    ONLINE,

    /** Only models running on the phone or the local network. Nothing leaves the device. */
    OFFLINE;

    companion object {
        /** Online first unless the person chose offline. The old "auto" setting (small local model first) now counts as online first. */
        fun parse(value: String?): AiMode = if (value.equals("offline", ignoreCase = true)) OFFLINE else ONLINE
    }
}

enum class TaskKind { CHAT, AGENT }
