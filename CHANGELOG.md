# Changelog

All notable changes to this project are listed here. The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and versions follow [Semantic Versioning](https://semver.org/).

## [Unreleased]

### Version 10 (this fork)
- **Fixed a crash loop** found from a real crash report: after a scheduled task, locking the phone again threw "Unlock the device to continue" when the phone was already locked, which crashed the whole app again and again (and made the pop-up and phone control keep dropping out). Locking no longer needs the phone to be unlocked, and failures in background work are now written to the diagnostic log instead of crashing the app.
- **Safer microphone shutdown** (the microphone thread is finished before its recogniser objects are freed), to remove a likely source of native crashes. The diagnostic report now includes the readable parts of native crash reports.
- **Mobile data**: "turn on mobile data" no longer falls through to the AI models when the switch can't be found. It also looks in the SIM settings and in the internet panel for the switch that is not Wi-Fi, waits for the phone to finish unlocking, and writes what the screen shows to the diagnostic log.
- **Scheduled call speech**: the message is now spoken with Android's own voice on the call's audio stream at full volume, with the speaker switched on, a greeting, the message twice, and a goodbye.
- **Pop-up stays on** whenever Jarvis is listening, working or speaking, and for the whole conversation.
- **Memory and workout log by typing** (Settings, Access and permissions).
- **Gemini** now defaults to opening the Gemini app, which is the method that worked.

### Version 9 (this fork)
- **"Call in 30 seconds" now waits 30 seconds** (the time parser only knew minutes and hours; it now understands seconds, "half an hour", spoken numbers).
- **Interrupting**: "wait", "stop" or "Jarvis" while Jarvis talks or works stops it and listens again (before, it stopped listening too). After "Hey Jarvis", Jarvis keeps listening even in silence until you say stop.
- **Steadier pop-up**: the island stays for the whole conversation instead of closing and reopening; captions update every 60 ms.
- **No spoken "please unlock"**: while the phone is locked Jarvis shows it on screen, keeps listening and does the task as soon as the phone is unlocked (waits up to 3 minutes).
- **Notification buttons** Talk, Stop task and Turn off are always shown.
- **Gemini hand-off** now tries the phone's assistant key first; choose the method and test it in Settings.
- **Voice teaching**: 10, 30 or 50 recordings, kept and added to, learns from real use, and shows how you were heard.
- **Workout log** understands spoken numbers and different word orders; **plain facts about you are remembered automatically**.
- **Schedule screen** with date and time pickers, a task box, reminders, tasks, daily repeat, list and "Run now".
- **Offline smart basics** (sums, conversions, briefing, help) and **custom voice commands** for smart-home webhooks.
- Clearer news answers with exact item counts; Tamil Nadu and Tamil-language news.

### Version 8 (this fork)
- **Fixed the build error in v7** (`AccessCard.kt` was missing an import). The build is now also checked against stand-ins for the app's libraries and generated resources before release, which is how the mistake was found.

### Version 7 (this fork)
- **Phone control that stays connected**: Jarvis now watches for "On in Android but not connected" (a known Android quirk after an app update), sends a notification that opens the right screen, repairs it by itself after an update or whenever it sticks if it has the optional one-time `WRITE_SECURE_SETTINGS` permission, and can switch phone control on for you with it.
- **Test phone control** button and a status block at the top of the shared diagnostic log: what Android says, what Jarvis sees, the phone model and Android version, and how the app last stopped (crash, low memory, force-stop...).

### Version 6 (this fork)
- **Phone control status fixed**: the permissions card now tells "ON in Android, connecting" from "connected", re-checks every second, and has a **Fix** button. Jarvis waits up to 4 seconds for the accessibility service to connect before saying it can't control the phone. Connection and disconnection are written to the diagnostic log.
- **"Open Gemini when I say Hey Jarvis" fixed**: Android hid the assistant app from Jarvis, so it never found it. The manifest now declares it, and Jarvis tries the default assistant, then the Gemini app, then the Google app, and logs which worked.

### Version 5 (this fork)
- **Live captions**: what you say appears word by word in the pop-up (and over the lock screen) while you speak, from Google's partial results.
- **Routing fixes found by a full check**: news, weather and facts go to the internet answer, "write a mail..." goes to the phone agent (it was only writing text), and "switch to selfie" is no longer taken for an app name.
- Gym advice now says "increase 5 kg" after two weeks at the same weight (10 kg for leg lifts).

### Version 4 (this fork)
- **Fixed signing key** for debug builds, so updates install over the old app and keep settings and the accessibility permission.
- **Lock-screen pop-up and unlock fixed**: Android blocks background pop-ups unless the app may "show over other apps", so Jarvis now asks for that, and also uses a full-screen notification. A new **Access and permissions** card shows what is on or off.
- **Live internet knowledge** (web, news, Wikipedia, weather, page text) for every model including the on-phone one; `web_search` tool for the agent.
- **Scheduled tasks and reminders** that work offline: unlock, do it, lock again; daily repeat; "what's scheduled".
- **Gym log** with last-time answers, progress advice and a weekly reminder.
- **Backup and restore** (password-protected).
- **Option to open Gemini** when the wake word is heard.
- **Teach Jarvis my voice now records your actual voice** and matches it (sound fingerprints + dynamic time warping, tested on synthetic voices and noise), as well as learning the recogniser's spellings.
- Glassmorphism look; updated README, SECURITY.md and LICENSE.

### Version 3 (this fork)
- **No more "I can't".** Anything that asks Jarvis to do something goes to the phone agent; chat only answers plain questions, and a chat refusal is handed to the agent. The agent is told never to refuse and to work out misheard words.
- **Online model first.** The old "Auto" mode (small on-phone model first) is gone; online is used while the internet works, and the on-phone model only when it doesn't.
- **Stop / wake interrupts a running task.** "Hey Jarvis" or "stop" stops it at once and Jarvis listens. A conversation now stays open (quietly) until you say "stop" or 10 minutes pass.
- **Wake chime, screen wake-up and a pop-up over the lock screen** when you call Jarvis.
- **Teach Jarvis my voice** (Settings): say "Hey Jarvis" five times; Jarvis learns how it hears you. Many more pronunciation variants were added too.
- **Calls:** no "are you sure"; Jarvis only asks "which one?" when several contacts fit. Tamil names (English or Tamil script) are matched by sound, and contact names are given to the speech recogniser.
- **Scheduled calls:** "call Rahul tomorrow at 5 pm and tell him I'll be late": at that time Jarvis unlocks the phone, calls, waits for an answer, says the message twice on speaker, and hangs up.
- **Tamil voice replies** when Tamil is chosen. **Diagnostic log** you can share from Settings.
- **Futuristic HUD look**: glowing arc-reactor, tick rings, outlined cards, condensed capital headings, electric blue on black.

### Fixed (this fork)
- **Offline model is back.** The build workflow now builds the offline model runtime (llama-server) into the APK; without it Android hid the Qwen option.
- **Speech is understood like Gboard's mic.** After "Hey Jarvis" the command is transcribed by Google's recogniser set to English (India), biased toward your app names. It falls back to the offline recogniser without internet. Hindi is gone; the language never switches by itself, and Tamil can be chosen in Settings.
- **"Hey Jarvis" works with accents.** Many spellings of "Jarvis" (Jarvish, Jaarvis, Jarveez...) are accepted by the wake-word model, and the transcription fallback accepts near misses after "Hey".
- **Faster wake-up**: a short buzz instead of waiting to say "Yes?", Google starts listening straight away, and fewer fixed waits between actions.
- **Keeps listening** for 10 seconds after each answer, so you can give the next step without the wake word.
- **Works when the phone is locked.** "Unlock the phone" (or any task that needs the screen) wakes the screen, dismisses a swipe lock and types your saved PIN (optional, encrypted with the Android Keystore; Settings > Phone unlock). Without a saved PIN it asks you to type it.
- **Wi-Fi, mobile data, Bluetooth, airplane mode, hotspot, location, Do Not Disturb, auto-rotate, battery saver, dark theme and NFC switch on and off by voice**, offline, with no AI model (they tap the switch in Android's panels).
- **Quiet notification**: while idle it is the minimal, silent, collapsed one with no buttons; Talk / Stop task / Turn off appear only while you are interacting.
- **Email**: summarise your inbox, and write mail; Jarvis reads the draft back and sends only after you say yes.
- Recorder / selfie camera names, the camera and recorder tips, and tapping controls with no label (see earlier entries).
- New look: black, white and electric blue (#7DF9FF).

### Fixed
- **"Hey Jarvis" is understood in real voices and accents.** The keyword model now has several spellings of "Jarvis" and lower thresholds, and a second detector listens for "Jarvis" in what the speech recogniser hears while someone is talking (it only runs on speech, so it costs nothing in a quiet room). Before, only clear, studio-like pronunciation woke it.
- **Apps are now controlled to the end of a task.** Taps used to be allowed only for a few labels ("search", "back", ...); everything else made Jarvis wait for you to tap it yourself, so "open the camera, switch to selfie and take a photo" stopped after opening the camera. Taps now go through, except controls that send, pay or delete, which you still confirm. Custom controls that ignore normal clicks (camera shutters, record buttons) are tapped by position.
- **A pause after "open camera" no longer cuts the command off.** The shortcut waits 1.1 s before running a bare "open <app>", and sentences with an action after the app name ("open camera take photo") go to the model.
- **"Voice recording app", "selfie camera" and similar names find the right app.**

### Added
- Tools for the model: `long_press`, `tap_point` (tap coordinates) and `swipe`. They need the accessibility service's gesture permission, so **turn Jarvis's phone control off and on again once after updating**.
- Built-in tips for camera apps (OPPO/Realme, Samsung, Pixel, Xiaomi, vivo, OnePlus, Motorola) and voice recorders.

### Added (earlier)
- **The app in Hindi.** Every screen (Home, Models, Settings, setup, memories, task history, the task island and the notification buttons) is translated. Jarvis follows the phone's language, and on Android 13 and newer it can be set per app in *Settings → Apps → Jarvis → Language*. What Jarvis says aloud stays in English, because the voice speaks English only. All interface text now lives in string resources, so other languages can be added without code changes.
- **Per-app tips.** The first time an app is in front during a task, the model gets a few short notes about how that app is laid out. WhatsApp, YouTube, Chrome, Gmail, Google Maps, Settings, Google Messages, Telegram, Spotify and the Play Store have built-in tips. Add your own in **Settings > About you > Tips for apps**, one per line as `App name: tip`. Your tips come before the built-in ones, and each app's tips are sent once per task.
- **Task history with step-by-step replay.** Open **Home > Task history**, choose a task, and step through what Jarvis did with **Previous** and **Next**. Steps are short descriptions of actions; screen text, typed text and spoken answers are not saved. The latest 100 tasks stay on the phone and can be deleted one at a time or all at once. Recording follows the **Remember what tasks I have done** setting. A task that was running when the app stopped is marked *Interrupted*.
- **Custom wake phrases.** Add an English phrase in **Settings > Listening > Wake phrase**; it is detected offline like "Hey Jarvis", which keeps working alongside it. Clear the field to go back to the default.
- **32-bit ARM and x86_64 builds.** Releases include an APK for each of `arm64-v8a`, `armeabi-v7a` and `x86_64`, plus a universal APK, each with the matching on-device model runtime.
- **Instant phone commands without the AI model**: open apps, back/home/recents, scroll, volume, flashlight, music controls, search, settings pages, camera, alarms and timers, time/date/battery, screenshot, lock, tap by label, type text. English, Hinglish and Hindi (Devanagari). Each action checks the result (app in front, volume level, torch state, music playing) before Jarvis says it worked. Anything it does not recognise still goes to the model as before.
- **Online / Offline / Automatic AI modes** (Settings > Assistant, or say "offline mode", "online mode", "automatic mode"). Automatic keeps short simple questions on the on-phone model and sends hard, current-events or Hindi questions to the cloud when the internet works. A provider that keeps failing is skipped for a while instead of waited on.
- **On-phone model server supervision**: Jarvis checks `llama-server` before using it, asks Termux to start it when it is down, never starts it twice, and falls back to a cloud model (or reports clearly) when it cannot. New `termux/` scripts restart the server after a crash or a hang and after a reboot.
- **Memory you control**: "when I say yt, open YouTube", "remember that I prefer short answers", "forget ...", "what do you remember". Stored on the phone only; view, edit and delete in Settings > Assistant > Memories. Cloud models see only answer-style notes unless you allow more.
- **Hindi / Hinglish commands** through Google's recognizer (Settings > Assistant, or say "Hindi mode").
- **Confirmation before Send / Call / Pay** is now enforced in code for phone control, not only requested in the prompt.
- Microphone recovery: if Android takes the microphone away or blocks it, Jarvis reopens it instead of staying deaf.
- Short commands finish as soon as you stop speaking instead of waiting for the full silence timeout.
- The on-phone model is warmed up the moment "Hey Jarvis" is heard, and the fixed part of its prompt is cacheable.
- Per-stage latency log (`JarvisLatency`, stage names and milliseconds only).

### Fixed (hearing "Hey Jarvis" at a normal volume)
- **"Hey Jarvis" no longer needs a raised voice.** Idle listening uses the phone's plain recognition microphone, which has no volume control of its own: a normal voice at arm's length arrives 20 to 30 dB quieter than the speech the wake word model was trained on. The app's own gain was meant to make up for that, but it took seconds to react and stopped at 8 times, so it did little for a phrase that lasts under a second. The new gain (`MicGain`) rests as high as the room's background noise allows, up to 32 times, so a quiet "Hey Jarvis" is lifted from its first sound, and it turns down at once when something loud arrives. The same gain feeds the command that follows.
- Measured with the real wake word model on 18 synthetic "Hey Jarvis" phrases in a quiet room: 17 instead of 13 heard at 1/20 volume, 17 instead of 11 at 1/40, 12 instead of 4 at 1/80, and no false alarms on 36 sound-alike phrases at any volume. Not yet confirmed on a phone or with a real voice.
- The background noise level is now learnt from the quietest moments only. Before, ordinary speech was counted as noise and raised it, which held the gain down.

### Changed (Kokoro voice speed)
- **No silence between the sentences of a streamed answer.** Each sentence used to be made only after the one before it had finished playing, so every sentence was followed by a silence as long as it took to make the next. Kokoro now makes speech on one thread and plays it on another, and the streamer tells it which sentence comes next, so that sentence is made while the current one plays. Measured with the real model on a desktop CPU where Kokoro is about as fast as its own speech, the wait before the second sentence fell from 2.7 s to 0.2 s.
- **Speech starts after the first clause, not the first sentence.** Text is cut into pieces (`SpeechChunks`): the first is at most 40 characters, cut at a comma where there is one. For a reply that opens with a long sentence, the first sound came after 2.0 s instead of 9.2 s in the same measurement.
- **Pieces are sized to the phone's speed** (`SpeechPacer`). Kokoro measures how long it takes to make speech on this phone, and a piece is only as long as can be made before the speech already waiting runs out. On a fast phone pieces grow to 150 characters; on a phone that makes speech slower than it plays they stay at 60 or fewer, so the pauses that can't be avoided are short and mostly fall at commas and full stops.
- **One thread per fast core** (between 2 and 4) instead of half of all cores. On phones with two fast cores and six slow ones, the two extra threads ran on slow cores and held the fast ones back. Not yet measured on a phone.
- On phones with 4 GB of memory or less, Kokoro makes pieces of at most 90 characters; its memory use grows with the length of a piece (about 440 MB at 150 characters, 400 MB at 100).
- Every utterance logs its time to first sound (`Kokoro: timing firstAudio=...`) and how fast speech was made. After a voice preview, Settings says so if Kokoro takes longer to make speech than to play it on this phone.

### Added (second round)
- **On-device model runtime built into the app**: `llama-server` ships inside the APK (built by GitHub Actions), runs as a supervised child process on `127.0.0.1:18080` behind a random API key, restarts after a crash or hang, and is stopped when idle or when Android is short of memory. The model downloads once (resumable, storage-checked, size/GGUF/SHA-256 verified). Termux is now optional.
- **Calling by contact name** with contact lookup (family words, Hindi names), "which one?" questions for ambiguous names, confirmation before dialling, and honest results.
- **Daily greeting** ("Hello sir, good morning. What's the task for today?") once per local day; no more "On it" before every request.
- **Streamed speech**: chat answers are spoken sentence by sentence while they are still being written.
- **Task manager**: a new command replaces the task in front (screen tasks never fight over the screen), instant commands run alongside, answers can go to the background, "cancel" never claims to undo something already done, double-heard commands run once.
- **"Open YouTube and play ..."** (search in the app, pick the first real video, confirm that sound starts) on a reusable app-action framework.
- **Understanding unclear speech**: Google's alternative transcriptions, "when I say X, I mean Y" corrections, sound-alike app names confirmed with "Did you mean ...?", app launching through the launcher activity, "not installed" detection.
- **Memory**: earlier tasks (last 100, local only, optional), secrets are never stored.
- Microphone: idle listening now uses the plain recognition source; the call-mode source with echo cancellation is used only while Jarvis speaks.

### Changed
- Phone control with the small on-phone model uses a shorter prompt, a shorter screen list and no screenshots; the date and your notes moved out of the system prompt so llama-server can cache it.
- Network clients are shared, local-server timeouts are short when it is down, and local requests ask llama.cpp to reuse its prompt cache.
- The voice model is kept for 10 minutes (was 2) and released at once when Android reports memory pressure.
- CI builds and uploads the APK before running tests and lint, so a failing check never hides an installable build.

- Talk over Jarvis to interrupt it, or say "stop". The microphone stays on while it speaks, using the phone's echo cancellation, and Jarvis tells its own voice apart from yours.
- Follow-ups without the wake word: after a reply Jarvis keeps listening for a few seconds and remembers the last few exchanges.
- "Hey Jarvis" during a task stops it and takes the new command.
- Cloud voices: OpenAI, ElevenLabs, Fish Audio and any OpenAI-compatible server, streamed so speech starts quickly, with automatic fallback to Kokoro or the phone's voice.
- Automatic gain for quiet voices (someone across the room).
- An iPhone-style Dynamic Island: expands into a card with the task and buttons, and its border moves with Jarvis's voice.

### Fixed
- Turning Jarvis off now stops the microphone, and Jarvis stays off until turned back on.
- Stopping Jarvis mid-sentence no longer leaves it stuck with the microphone muted.
- The island no longer covers the status bar and camera.

## [0.1.0] - 2026-10-15

First public release.

### Added
- "Hey Jarvis" wake word, offline speech recognition and the Kokoro voice, all on the device.
- An agent that controls the phone through the accessibility service: tap, type, scroll, swipe, open apps, screenshots, and asking the user questions.
- Support for Claude, OpenAI, LM Studio, Ollama, OpenRouter, Gemini, Groq and any OpenAI-compatible endpoint, with a primary model and automatic backups.
- A task island that shows progress and can stop the current task.
- A setup walkthrough, crash reports, and starting at boot.
