package com.jarvis.assistant.service

import android.Manifest
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import com.jarvis.assistant.ui.HudActivity
import com.jarvis.assistant.util.Hud
import com.jarvis.assistant.util.DiagLog
import com.jarvis.assistant.accessibility.PhoneControl
import com.jarvis.assistant.util.Chime
import android.os.VibrationEffect
import android.os.Vibrator
import android.speech.SpeechRecognizer
import com.jarvis.assistant.ai.Connectivity
import com.jarvis.assistant.ai.WebKnowledge
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.jarvis.assistant.R
import com.jarvis.assistant.accessibility.JarvisAccessibilityService
import com.jarvis.assistant.SecretStore
import com.jarvis.assistant.Settings
import com.jarvis.assistant.agent.AgentHost
import com.jarvis.assistant.agent.PhoneAgent
import com.jarvis.assistant.agent.Llm
import com.jarvis.assistant.agent.AgentResult
import com.jarvis.assistant.agent.ChatSession
import com.jarvis.assistant.ai.AiMode
import com.jarvis.assistant.ai.AiRouter
import com.jarvis.assistant.ai.Endpoints
import com.jarvis.assistant.ai.LocalServerManager
import com.jarvis.assistant.ai.LocalWarmup
import com.jarvis.assistant.ai.TaskKind
import com.jarvis.assistant.memory.MemoryStore
import com.jarvis.assistant.persona.DailyGreeting
import com.jarvis.assistant.persona.GreetingStore
import com.jarvis.assistant.persona.Persona
import com.jarvis.assistant.runtime.EmbeddedRuntime
import com.jarvis.assistant.tasks.Interrupt
import com.jarvis.assistant.tasks.TaskHistory
import com.jarvis.assistant.tasks.TaskBoard
import com.jarvis.assistant.tasks.TaskControl
import com.jarvis.assistant.tasks.TaskType
import com.jarvis.assistant.routines.Routine
import com.jarvis.assistant.routines.RoutineRun
import com.jarvis.assistant.routines.RoutineStore
import com.jarvis.assistant.runtime.RuntimeConfig
import com.jarvis.assistant.router.AppMatcher
import com.jarvis.assistant.router.FastActionExecutor
import com.jarvis.assistant.router.FastCommand
import com.jarvis.assistant.router.FastCommandRouter
import com.jarvis.assistant.router.MemoryIntent
import com.jarvis.assistant.router.MemoryIntentParser
import com.jarvis.assistant.router.PhraseCorrector
import com.jarvis.assistant.util.LatencyTrace
import com.jarvis.assistant.voice.ReplyStreamer
import com.jarvis.assistant.voice.Kokoro
import com.jarvis.assistant.ui.MainActivity
import com.jarvis.assistant.voice.CommandListener
import com.jarvis.assistant.voice.Speaker
import com.jarvis.assistant.voice.VoiceInput
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock
import java.util.concurrent.TimeUnit

/**
 * Long-running foreground service: waits for "Hey Jarvis", listens for the command, runs the
 * phone agent on a worker thread, and speaks the result. Voice work happens on the main thread.
 */
class JarvisService : Service() {

    private enum class State { IDLE, LISTENING_COMMAND, WORKING }

    private val main = Handler(Looper.getMainLooper())
    // A pool, not a single thread: a new command must never wait behind the task it is replacing, and a background
    // answer must keep running while the next command starts.
    private val workerPool = Executors.newCachedThreadPool { r -> Thread(r, "jarvis-task").apply { isDaemon = true } }

    /** Runs background work; if it throws, the error goes to the diagnostic log instead of crashing the whole app. */
    private val worker = java.util.concurrent.Executor { task ->
        workerPool.execute {
            try { task.run() } catch (e: Throwable) {
                DiagLog.add("error", "${e.javaClass.simpleName}: ${e.message} at ${e.stackTrace.firstOrNull()}")
            }
        }
    }
    private lateinit var settings: Settings
    private lateinit var speaker: Speaker
    private lateinit var voice: VoiceInput
    /** Fallback when the offline speech model isn't downloaded. */
    private lateinit var google: CommandListener

    // The assistant's brain. Created on first use so starting the service stays cheap.
    private val memoryStore by lazy { MemoryStore.get(this) }
    private val localServer by lazy { LocalServerManager(this, settings) }
    private val runtime by lazy { EmbeddedRuntime.get(this) }
    private val aiRouter by lazy { AiRouter(this, settings, localServer, { runCatching { memoryStore }.getOrNull() }, runtime) }
    @Volatile private var prestarting = false

    // ---- Tasks: what is running, what was cancelled, what must not run twice ----
    private val routines by lazy { RoutineStore(this) }
    private var pausedRoutine: RoutineRun? = null
    private val board = TaskBoard(now = { SystemClock.elapsedRealtime() })
    private val history by lazy { TaskHistory(this) }
    private val idCounter = AtomicInteger(0)

    /** Only one task at a time may drive the screen. A task that replaces another waits briefly for it to let go. */
    private val uiLock = ReentrantLock(true)

    /** The user spoke to Jarvis while a task was running. The task goes on unless a new command is actually heard. */
    @Volatile private var interruptedWork = false

    /** A finished task's reply that arrived while the user was talking. Spoken afterwards, or dropped if they gave a new command. */
    private var heldDelivery: (() -> Unit)? = null

    /** Something honest to say with the next reply ("part of the earlier task was already done"). */
    private var pendingNote: String? = null

    /** The streamed spoken reply of the chat task [first], if one is in progress. Touched only on the main thread, except when set. */
    @Volatile private var streamerFor: Pair<Int, ReplyStreamer>? = null

    /** What the user taught about how they sound ("you too" means "youtube"). Loaded once, off the main thread. */
    @Volatile private var phraseMap: Map<String, String> = emptyMap()
    @Volatile private var phrasesLoaded = false

    /** Replies of background tasks that finished while Jarvis was busy. */
    private val backgroundDone = ArrayDeque<String>()

    private val greeting by lazy {
        DailyGreeting(object : GreetingStore {
            override var lastDate: String?
                get() = settings.lastGreetingDate
                set(v) { settings.lastGreetingDate = v }
        })
    }
    private val acks = Persona.AckPicker()
    private var pendingAck: Runnable? = null
    private val fastActions by lazy { FastActionExecutor(this, settings) { runCatching { memoryStore }.getOrNull() }.also { it.callSpeaker = { text -> speakBlocking(text) } } }
    private val trace = LatencyTrace({ SystemClock.elapsedRealtime() }) { Log.i("JarvisLatency", it) }

    /** An app name that could not be opened, and when. If the user repeats the command with the right name soon after, the old phrase is learned. */
    @Volatile private var failedApp: Pair<String, Long>? = null
    @Volatile private var state = State.IDLE
    @Volatile private var cancelled = false
    private var startFailed = false
    private val locked get() = getSystemService(KeyguardManager::class.java).isKeyguardLocked
    private val privacyPrefs by lazy { getSharedPreferences("jarvis", MODE_PRIVATE) }
    private val modeChanged = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "ai_mode" && !destroyed) endPrivateWork()
    }
    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = endPrivateWork()
    }

    private fun endPrivateWork() {
        board.running().forEach { board.cancel(it.id); history.finish(it.id, "Cancelled") }
        cancelForeground()
        dropStreamer()
        google.cancel()
        voice.cancelCommand()
        interruptSpeech()
        backgroundDone.clear()
        conversation.clear()
        interruptedWork = false
        heldDelivery = null
        lastTask = null
        lastResult = null
        JarvisAccessibilityService.instance?.island?.hide()
        state = State.IDLE
        update("Ready")
        resumeListening()
    }
    /** Set in onDestroy; stops late callbacks (speech finishing, models loading) from listening again. */
    @Volatile private var destroyed = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        // Models from earlier versions that are no longer used.
        listOf("vosk-model", "kws.old").forEach { java.io.File(filesDir, it).takeIf { f -> f.exists() }?.deleteRecursively() }
        settings = Settings(this)
        speaker = Speaker(this)
        DiagLog.init(this)
        runCatching { com.jarvis.assistant.routines.ScheduledCalls.rearm(this) }
        runCatching { com.jarvis.assistant.routines.CustomCommands.load(this) }
        voice = VoiceInput(this) { onWakeWord() }
        voice.setLearnedWakePhrases(settings.learnedWakePhrases)
        voice.onStopWord = { onBargeIn(stop = true) }
        voice.googleWake = com.jarvis.assistant.voice.GoogleWakeCheck(this)
        voice.googleWakeEnabled = settings.googleWake
        voice.customWakePhrase = settings.customWakePhrase
        voice.earlyAccept = { text -> FastCommandRouter.earlyAcceptDelayMs(text) }
        voice.onMicProblem = { problem, _ -> onMicProblem(problem) }
        runCatching { setupRuntime() }.onFailure { Log.w(TAG, "runtime setup skipped", it) }
        google = CommandListener(this)
        Thread { appHints() }.start() // build the list of app names for the recogniser now, not when you first speak
        privacyPrefs.registerOnSharedPreferenceChangeListener(modeChanged)
        ContextCompat.registerReceiver(this, screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_NOT_EXPORTED)
        createChannel()
        try {
            ServiceCompat.startForeground(
                this, NOTIFICATION_ID, notification("Starting…"),
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
            )
        } catch (e: Exception) {
            // Android refuses microphone services without the permission, or when started from the background.
            Log.w(TAG, "could not start in the foreground", e)
            startFailed = true
            stopSelf()
            return
        }
        running = true
        resumeListening()
        main.postDelayed(phoneControlWatchdog, 12_000)
    }

    /**
     * Keeps an eye on phone control. If Android says it is on but it never connects (it can happen after an update), Jarvis repairs it
     * itself when it has the one-time permission, and otherwise sends a notification that takes the person to the right screen.
     */
    private val phoneControlWatchdog = object : Runnable {
        private var badSince = 0L
        private var lastNotice = 0L
        override fun run() {
            if (destroyed) return
            val now = SystemClock.elapsedRealtime()
            val enabled = PhoneControl.enabledInAndroid(this@JarvisService)
            if (PhoneControl.connected) {
                badSince = 0L
            } else if (enabled) {
                if (badSince == 0L) badSince = now
                if (now - badSince > 15_000) {
                    DiagLog.add("a11y", "on in Android but not connected for ${(now - badSince) / 1000}s")
                    if (PhoneControl.canRepair(this@JarvisService)) {
                        Thread { PhoneControl.repair(this@JarvisService) }.start()
                        badSince = now + 60_000
                    } else if (lastNotice == 0L || now - lastNotice > 30 * 60_000L) {
                        lastNotice = now
                        notifyPhoneControl("Phone control needs reconnecting", "It is switched on but not connected. Tap, open Jarvis phone control, switch it off, then on.")
                    }
                }
            } else if (settings.switchedOn && (lastNotice == 0L || now - lastNotice > 6 * 3_600_000L)) {
                lastNotice = now
                if (PhoneControl.canRepair(this@JarvisService)) Thread { PhoneControl.repair(this@JarvisService, alsoEnable = true) }.start()
                else notifyPhoneControl("Turn on phone control", "Jarvis can't tap or type for you until Phone control is switched on. Tap to do it.")
            }
            main.postDelayed(this, 10_000)
        }
    }

    private fun notifyPhoneControl(title: String, text: String) {
        runCatching {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL_ATTENTION, "Jarvis needs attention", NotificationManager.IMPORTANCE_HIGH))
            val open = PendingIntent.getActivity(this, 21, Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)
            nm.notify(
                ATTENTION_NOTIFICATION_ID,
                NotificationCompat.Builder(this, CHANNEL_ATTENTION).setSmallIcon(R.drawable.ic_stat_jarvis).setContentTitle(title).setContentText(text)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(text)).setContentIntent(open).setAutoCancel(true).setPriority(NotificationCompat.PRIORITY_HIGH).build(),
            )
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (startFailed) return START_NOT_STICKY
        when (intent?.action) {
            ACTION_STOP_TASK -> {
                cancelForeground()
                voice.cancelCommand()
                google.cancel()
                stopSpeaking()
                state = State.IDLE
                island { it.hide() }
                update("Cancelled")
                if (settings.switchedOn) {
                    resumeListening()
                }
            }
            ACTION_SHUTDOWN -> {
                settings.switchedOn = false
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_RUN -> intent.getStringExtra(EXTRA_TASK)?.let { runTask(it) }
            ACTION_WAKE_SETTINGS -> {
                voice.customWakePhrase = settings.customWakePhrase
                if (state == State.IDLE && voice.hasWakeWord && settings.wakeWordEnabled) {
                    update("Say \"${settings.wakePromptPhrase}\"")
                }
            }
            ACTION_LISTEN -> if (state == State.IDLE) onWakeWord()
            ACTION_TEST_GEMINI -> handOffToGemini()
            ACTION_TEST_GOOGLE_WAKE -> testGoogleWake()
            ACTION_ENROLL -> enrollWakeWord(intent.getStringExtra(EXTRA_TASK)?.toIntOrNull() ?: 10)
            ACTION_RUN_SCHEDULED_CALL -> runScheduledCall(intent.getStringExtra(EXTRA_TASK)?.toLongOrNull())
            ACTION_ENROLL_CANCEL -> cancelEnrollment("Cancelled.")
            ACTION_FORGET_VOICE -> { voice.clearTemplates(); voice.setLearnedWakePhrases(emptyList()); voice.stop(); voice.reloadWakeWord { _ -> resumeListening() } }
        }
        return START_STICKY
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // Android is short of memory: give back the voice model (about 200 MB). It reloads on the next reply.
        if (level >= TRIM_RUNNING_CRITICAL) {
            Kokoro.unload()
            // The on-device model needs about 1 GB; it starts again by itself when it is next needed.
            runCatching { runtime.stop("low memory") }
        }
    }

    /** Wires up the on-device runtime: progress text, and the first-time model download (Wi-Fi unless you allowed mobile data). */
    private fun setupRuntime() {
        runtime.attach(this)
        if (!settings.embeddedRuntimeEnabled) return
        runtime.onStatus = { s -> main.post { onRuntimeStatus(s) } }
        if (runtime.isSupported() && settings.aiMode != AiMode.OFFLINE) runtime.startDownloadIfNeeded(settings.downloadModelOnMobile)
    }

    private fun onRuntimeStatus(s: EmbeddedRuntime.Status) {
        if (destroyed || state != State.IDLE) return
        when (s.phase) {
            EmbeddedRuntime.Phase.DOWNLOADING -> update("Downloading the on-device model… ${if (s.percent >= 0) "${s.percent}%" else s.detail}")
            EmbeddedRuntime.Phase.FAILED, EmbeddedRuntime.Phase.NO_MODEL -> if (s.detail.isNotBlank()) update(s.detail)
            EmbeddedRuntime.Phase.STOPPED -> if (runtime.hasModel()) update("On-device model ready. Say \"${settings.wakePromptPhrase}\"")
            else -> Unit
        }
    }

    private fun onMicProblem(problem: String) {
        if (destroyed || state != State.IDLE) return
        when (problem) {
            "ok" -> update("Say \"${settings.wakePromptPhrase}\"")
            "blocked" -> update("Android is blocking the microphone. Open Jarvis once, then try again.")
            else -> update("Microphone busy. Reconnecting…")
        }
    }

    override fun onDestroy() {
        destroyed = true
        unregisterReceiver(screenOff)
        privacyPrefs.unregisterOnSharedPreferenceChangeListener(modeChanged)
        running = false
        phase = Phase.OFF
        status = "Offline"
        statusListener?.invoke(status)
        cancelled = true
        taskId++
        activeSession?.cancel()
        activeSession = null
        island { it.hide() }
        if (!startFailed) {
            voice.release()
            google.cancel()
            speaker.shutdown()
        }
        runtime.onStatus = null
        runtime.detach(this)
        history.interruptAll()
        workerPool.shutdownNow()
        super.onDestroy()
    }

    // ---- Voice flow ----
    //
    // A conversation: "Hey Jarvis" (or a follow-up straight after a reply) → listen → work → reply.
    // The microphone stays open while Jarvis works and while it replies, so the user can interrupt
    // at any point: by saying "Hey Jarvis" or, during a reply, simply by talking over it.

    /** What to do when the current speech ends naturally (also run if it's stopped from the island). */
    private var afterSpeech: (() -> Unit)? = null
    private var speechId = 0
    /** Increases with every task; a result from a task that was interrupted is never spoken. */
    @Volatile private var taskId = 0
    @Volatile private var activeSession: ChatSession? = null
    /** Recent requests and replies, so follow-ups like "and tell her I'll be late" make sense. */
    private val conversation = ArrayDeque<Pair<String, String>>()
    private var lastExchangeAt = 0L

    /**
     * Speaks [text]. If [interruptible] (and the user allows it), the microphone stays open and
     * talking over Jarvis stops it and becomes the next command; otherwise the microphone is muted
     * so Jarvis never hears itself.
     */
    private fun say(text: String, interruptible: Boolean = false, then: () -> Unit = {}) {
        if (locked) { main.post(then); return }
        val id = ++speechId
        val bargeIn = interruptible && settings.interruptByTalking && voice.canTranscribe && voice.isListening
        if (bargeIn) voice.listenWhileSpeaking(text) { stop -> onBargeIn(stop) } else voice.muted = true
        afterSpeech = {
            voice.stopListeningWhileSpeaking()
            // After muted speech, let the speaker's echo die away before listening again.
            main.postDelayed({ voice.muted = false; then() }, if (bargeIn) 0L else 150L)
        }
        island { it.speaking(text) { speaker.level() } }
        speaker.speak(text) { if (id == speechId) finishSpeech() }
    }

    private fun finishSpeech() {
        val then = afterSpeech ?: return
        afterSpeech = null
        island { if (it.isShowing) it.speakingDone() }
        then()
    }

    /** Stops talking now, carrying on as if the speech had finished. */
    private fun stopSpeaking() {
        speechId++
        speaker.stop()
        if (afterSpeech != null) finishSpeech() else island { if (it.isShowing) it.speakingDone() }
    }

    /** Stops talking now and forgets what was going to happen next (the user has taken over). */
    private fun interruptSpeech() {
        streamerFor?.second?.cancel()
        speechId++
        afterSpeech = null
        voice.stopListeningWhileSpeaking()
        voice.muted = false
        speaker.stop()
        island { if (it.isShowing) it.speakingDone() }
    }

    private fun onWakeWord() {
        if (destroyed || enrolling) return
        if (state != State.LISTENING_COMMAND) {
            trace.begin("wake")
            warmLocalModel()
        }
        when (state) {
            State.LISTENING_COMMAND -> return
            State.WORKING -> {
                // "Hey Jarvis" during a task: stop what it is doing right away (it may be doing the wrong thing) and listen.
                cancelForeground()
                interruptedWork = false
                heldDelivery = null
                interruptSpeech()
                DiagLog.add("wake", "woken during a task: task stopped")
                wakeUp()
                listen(promptIfQuiet = true)
            }
            State.IDLE -> {
                interruptSpeech()
                DiagLog.add("wake", "woken")
                wakeUp()
                listen(promptIfQuiet = true)
            }
        }
    }

    /** The user talked over Jarvis: what they're saying is the next command, or they said "stop". */
    private fun onBargeIn(stop: Boolean) {
        if (destroyed) return
        interruptSpeech()
        if (stop) {
            // "Wait", "stop", "hold on", "Jarvis" while Jarvis speaks or works: stop the speech and the task, and listen at once.
            val said = if (state == State.WORKING || pausedRoutine != null) cancelForeground() else null
            DiagLog.add("heard", "interrupted (task stopped: ${said != null})")
            interruptedWork = false
            heldDelivery = null
            voice.cancelCommand()
            sessionUntil = SystemClock.elapsedRealtime() + SESSION_MS
            listen(promptIfQuiet = false, followUp = true)
        } else {
            // Talking over Jarvis: stop the speech and listen. A running task is only replaced if a command follows.
            interruptedWork = state == State.WORKING && board.foreground() != null
            listen(promptIfQuiet = false, interrupted = true)
        }
    }

    /**
     * Transcribes the next thing the user says. After "Hey Jarvis" ([promptIfQuiet]) Jarvis says
     * "Yes?" if they pause; for a [followUp] it waits quietly for a few seconds and gives up silently.
     */
    private fun listen(promptIfQuiet: Boolean, followUp: Boolean = false, interrupted: Boolean = false) {
        state = State.LISTENING_COMMAND
        val myListen = ++listenToken
        update("Listening…")
        if (!followUp) Hud.show("Listening…") else Hud.status("Listening…")
        speaker.warmUp() // load the voice now, so the reply has no delay
        if (!followUp) { sessionUntil = SystemClock.elapsedRealtime() + SESSION_MS; island { it.pinned = true } }
        // The first command after "Hey Jarvis" is heard by Google's recogniser whenever it can (far better with accents). While waiting
        // for follow-ups the quiet offline recogniser keeps watch instead, so there is no beep every few seconds.
        val google = wantsGoogle() && !(followUp && useOfflineAsr)
        liveCaption = ""
        liveLevel = 0f
        // The caption: what is being said appears in the pop-up word by word, from Google's partial results or the offline recogniser's.
        val caption = { liveCaption.ifBlank { if (useOfflineAsr) voice.partialText else "" } }
        island { it.listening(caption, { if (google) liveLevel else voice.level }) }
        startCaptionTicker(myListen, caption)
        val onText: (String?) -> Unit = { text -> if (myListen == listenToken) onHeard(text, followUp, interrupted) }
        when {
            google -> {
                // Wait for the chime to end so it isn't heard as speech, then switch the microphone over to Google.
                main.postDelayed({
                    if (myListen == listenToken && state == State.LISTENING_COMMAND) {
                        voice.stop() // Google's recognizer needs the microphone (and the thread is finished before its streams are released)
                        voice.cancelCommand()
                        listenWithGoogle(googleLanguage(), appHints()) { text ->
                            if (myListen == listenToken) {
                                resumeWakeDetection() // so "Hey Jarvis" or "stop" can interrupt the task that follows
                                onHeard(text, followUp, interrupted)
                            }
                        }
                    }
                }, if (followUp || interrupted) 0L else GOOGLE_START_DELAY_MS)
            }
            useOfflineAsr -> {
                voice.start()
                // Keeps transcribing from the wake word on, so "Hey Jarvis, call mum" works in one breath.
                voice.listenForCommand(if (followUp) FOLLOW_UP_MS else 7000, onText)
            }
            else -> {
                state = State.IDLE
                resumeListening()
                update(
                    if (locked) "Unlock Jarvis and type your command, or install offline English recognition."
                    else "Speech recognition needs internet, or install offline English recognition in Settings.",
                )
            }
        }
    }

    /** While listening, copies the live caption to the lock-screen pop-up a few times a second. */
    private fun startCaptionTicker(token: Int, caption: () -> String) {
        val tick = object : Runnable {
            override fun run() {
                if (destroyed || token != listenToken || state != State.LISTENING_COMMAND) return
                caption().takeIf { it.isNotBlank() }?.let { Hud.caption(it) }
                main.postDelayed(this, 60)
            }
        }
        main.postDelayed(tick, 60)
    }

    /** Light the screen, show the pop-up over the lock screen, and play the chime. */
    private fun wakeUp() {
        Chime.play(this)
        buzz()
        val screenOn = getSystemService(PowerManager::class.java).isInteractive
        if (JarvisAccessibilityService.instance == null) DiagLog.add("a11y", "phone control (accessibility) is NOT connected")
        if (locked || !screenOn) {
            Hud.show(if (JarvisAccessibilityService.instance == null) "Phone control is off" else "Listening…")
            showOverLockScreen(Intent(this, HudActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP))
        }
    }

    /**
     * Wakes the screen and puts [intent]'s screen on top of the lock screen. Android only lets an app do this from the background
     * if it may "display over other apps" (or the accessibility service is running), so as well as starting it directly, Jarvis
     * posts a full-screen notification, which Android always allows to light up the screen. The screen's own code cancels it.
     */
    @Suppress("DEPRECATION")
    private fun showOverLockScreen(intent: Intent): Boolean {
        runCatching {
            getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "jarvis:wake-screen").acquire(6000)
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
        val direct = try { (JarvisAccessibilityService.instance ?: this).startActivity(intent); true } catch (e: Exception) { DiagLog.add("popup", "start failed: ${e.javaClass.simpleName}"); false }
        val overlayAllowed = android.provider.Settings.canDrawOverlays(this)
        DiagLog.add("popup", "direct start=$direct, display-over-apps allowed=$overlayAllowed")
        if (!overlayAllowed || !direct) runCatching {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL_WAKE, "Jarvis pop-up", NotificationManager.IMPORTANCE_HIGH).apply {
                setShowBadge(false); setSound(null, null); lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            })
            val pi = PendingIntent.getActivity(this, 11, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            nm.notify(
                WAKE_NOTIFICATION_ID,
                NotificationCompat.Builder(this, CHANNEL_WAKE)
                    .setSmallIcon(R.drawable.ic_stat_jarvis).setContentTitle("Jarvis").setContentText("Listening…")
                    .setCategory(NotificationCompat.CATEGORY_CALL).setPriority(NotificationCompat.PRIORITY_MAX)
                    .setFullScreenIntent(pi, true).setAutoCancel(true).setTimeoutAfter(6000).setSilent(true).build(),
            )
        }
        return direct
    }

    /**
     * "Open Gemini instead": gives the microphone to the phone's own assistant, and takes it back after a while. It asks Android to open
     * the default assistant (Gemini, if it is chosen in Settings > Apps > Default apps > Digital assistant), and if that fails it opens
     * the Gemini or Google app.
     */
    private fun handOffToGemini() {
        DiagLog.add("wake", "handing over to Gemini")
        voice.cancelCommand()
        voice.stop() // so the assistant can use the microphone
        val pm = packageManager
        var opened = false
        // 1. The phone's own assistant key (what a headset button or a hardware assistant button sends): the most reliable way.
        if (settings.geminiMethod == "key") {
            opened = runCatching {
                wakeScreenOnly()
                val am = getSystemService(android.media.AudioManager::class.java)
                val t = SystemClock.uptimeMillis()
                am.dispatchMediaKeyEvent(android.view.KeyEvent(t, t, android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_VOICE_ASSIST, 0))
                am.dispatchMediaKeyEvent(android.view.KeyEvent(t, t + 60, android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_VOICE_ASSIST, 0))
                true
            }.getOrDefault(false)
            DiagLog.add("wake", "sent the assistant key: $opened")
        }
        // 2. Asking Android to open the default assistant, then the Gemini and Google apps.
        if (!opened) {
            val attempts = if (settings.geminiMethod == "app") listOf(
                "Gemini app" to pm.getLaunchIntentForPackage("com.google.android.apps.bard"),
                "Google app" to pm.getLaunchIntentForPackage("com.google.android.googlequicksearchbox"),
            ) else listOf(
                "assistant (ACTION_ASSIST)" to Intent(Intent.ACTION_ASSIST),
                "assistant (VOICE_ASSIST)" to Intent("android.intent.action.VOICE_ASSIST"),
                "voice command" to Intent(Intent.ACTION_VOICE_COMMAND),
                "Gemini app" to pm.getLaunchIntentForPackage("com.google.android.apps.bard"),
                "Google app" to pm.getLaunchIntentForPackage("com.google.android.googlequicksearchbox"),
            )
            for ((name, intent) in attempts) {
                if (intent == null) continue
                if (showOverLockScreen(intent)) { DiagLog.add("wake", "opened $name"); opened = true; break }
            }
        }
        if (!opened) {
            DiagLog.add("wake", "could not open Gemini")
            update("Couldn't open Gemini. Try another method in Settings, and make sure Gemini is the default assistant.")
        }
        main.postDelayed({ if (!destroyed && state == State.IDLE) resumeListening() }, 30_000)
    }

    @Suppress("DEPRECATION")
    private fun wakeScreenOnly() {
        runCatching {
            getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "jarvis:gemini").acquire(4000)
        }
    }

    /** Starts the microphone for wake word detection again after Google's recogniser used it. */
    private fun resumeWakeDetection() {
        if (destroyed || !settings.wakeWordEnabled || !voice.hasWakeWord) return
        voice.wakeEnabled = true
        voice.start()
    }

    private fun sessionActive() = settings.followUp && SystemClock.elapsedRealtime() < sessionUntil

    /** The conversation is over (the person said stop, or ten quiet minutes passed): let the pop-up go. */
    private fun endSession() {
        sessionUntil = 0L
        island { it.pinned = false; it.hide() }
        Hud.hide()
    }

    /** Hides the pop-up, unless the conversation is still open (then it stays, ready for the next thing said). */
    private fun hideIslandUnlessSession() { if (!sessionActive()) island { it.hide() } }

    // ---- Scheduled calls ----

    /** Speaks [text] and waits until it has been said (used while a call is connected). */
    private fun speakBlocking(text: String) {
        val done = java.util.concurrent.CountDownLatch(1)
        main.post { speaker.speakInCall(text) { done.countDown() } } // on the call's audio stream, so the other person can hear it
        done.await(45, java.util.concurrent.TimeUnit.SECONDS)
    }

    /** The time has come for a call Jarvis was asked to make: wake and unlock the phone, call, say the message, hang up. */
    private fun runScheduledCall(itemId: Long?) {
        val item = com.jarvis.assistant.routines.ScheduledCalls.all(this).firstOrNull { it.id == itemId } ?: return
        com.jarvis.assistant.routines.ScheduledCalls.remove(this, item.id)
        com.jarvis.assistant.routines.ScheduledCalls.reschedule(this, item)
        when (item.kind) {
            "reminder" -> { fireReminder(item); return }
            "task" -> { runScheduledTask(item); return }
        }
        DiagLog.add("schedule", "running the scheduled call to ${item.name}")
        val id = idCounter.incrementAndGet()
        board.start(id, "Call ${item.name}", TaskType.PHONE)
        state = State.WORKING
        update("Calling ${item.name}…")
        Hud.show("Calling ${item.name}…")
        wakeUp()
        main.post { speaker.warmUp() }
        worker.execute {
            val busy = FastActionExecutor.Result(true, false, "I couldn't make the scheduled call to ${item.name} because I was busy with another task.")
            val result = withUi(true, busy) {
                if (!waitForUnlock(id)) return@withUi FastActionExecutor.Result(true, false, "I couldn't unlock the phone to call ${item.name}.")
                fastActions.callAndSpeak(item.name, item.message, speak = { speakBlocking(it) }, canAct = { !destroyed && !isStale(id) })
            }
            DiagLog.add("schedule", result.message)
            main.post { deliver("Call ${item.name}", id, AgentResult(result.success, result.message), keepInHistory = false, via = "instant") }
        }
    }

    /** A reminder: wake the screen, sound, notification, pop-up, and say it aloud. Works without internet. */
    private fun fireReminder(item: com.jarvis.assistant.routines.ScheduledCalls.Item) {
        DiagLog.add("schedule", "reminder: ${item.message}")
        val text = "Reminder: " + item.message
        runCatching {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL_REMINDER, "Jarvis reminders", NotificationManager.IMPORTANCE_HIGH).apply { lockscreenVisibility = Notification.VISIBILITY_PUBLIC })
            nm.notify(
                (item.id % 100000).toInt() + 1000,
                NotificationCompat.Builder(this, CHANNEL_REMINDER).setSmallIcon(R.drawable.ic_stat_jarvis).setContentTitle("Jarvis reminder")
                    .setContentText(item.message).setStyle(NotificationCompat.BigTextStyle().bigText(item.message))
                    .setPriority(NotificationCompat.PRIORITY_HIGH).setCategory(NotificationCompat.CATEGORY_REMINDER).setAutoCancel(true).build(),
            )
        }
        Hud.show("Reminder")
        Hud.reply(item.message)
        wakeUp()
        main.post { speaker.speak(text) { main.postDelayed({ if (state == State.IDLE) Hud.hide() }, 4000) } }
    }

    /** A task set for a time: wake and unlock the phone, do it (offline commands work without internet), then lock the phone again. */
    private fun runScheduledTask(item: com.jarvis.assistant.routines.ScheduledCalls.Item) {
        DiagLog.add("schedule", "task: ${item.message}")
        relockAfterTask = locked || !getSystemService(PowerManager::class.java).isInteractive
        wakeUp()
        state = State.IDLE
        runTask(item.message)
    }

    // ---- "Does Google's offline recogniser hear me say it?" ----

    /**
     * Asks the person to say "Hey Jarvis" once and shows what Google's on-device recogniser heard. If it works on this phone, using it to
     * confirm the wake word is switched on (it works without internet and understands accents better than Jarvis's own recogniser).
     */
    private fun testGoogleWake() {
        if (destroyed || enrolling) return
        enrollFinished = false
        if (!voice.googleWakeAvailable) {
            enrollStatus = "Google's offline speech recognition isn't available on this phone. Install Google's offline English speech pack (Settings, System, Languages, Speech), or this phone is older than Android 13."
            enrollFinished = true
            return
        }
        if (!voice.hasWakeWord) { enrollStatus = "Download the wake word model first."; enrollFinished = true; return }
        enrolling = true
        voice.wakeEnabled = false
        voice.googleWake?.resetFailures()
        enrollStatus = "Say “Hey Jarvis” after the tone."
        Chime.play(this)
        val token = ++enrollToken
        main.postDelayed({
            if (!enrolling || token != enrollToken) return@postDelayed
            voice.start()
            voice.captureUtterance { audio ->
                enrollStatus = "Asking Google…"
                voice.googleTranscribe(audio) { text ->
                    val heard = text?.substringBefore(" | ").orEmpty()
                    val ok = text != null && text.split(" | ").any { VoiceInput.heardWakeWord(it, voice.learnedPhrases) }
                    enrollStatus = when {
                        text == null -> "Google's recogniser gave no answer, so it isn't used. (The log has the reason.)"
                        ok -> "It works: Google heard “$heard”. Jarvis will now use it to hear its name, also without internet."
                        else -> "Google heard “$heard”. That is not the name, so try the test again. It is on only if the test succeeds."
                    }
                    settings.googleWake = ok
                    voice.googleWakeEnabled = ok
                    DiagLog.add("google-wake", "test: heard \"$text\" -> ${if (ok) "on" else "off"}")
                    enrolling = false
                    enrollFinished = true
                    voice.cancelCapture()
                    voice.wakeEnabled = settings.wakeWordEnabled
                }
            }
            main.postDelayed({
                if (enrolling && token == enrollToken && !enrollFinished) {
                    voice.cancelCapture()
                    enrollStatus = "I didn't hear you. Try again."
                    enrolling = false; enrollFinished = true
                    voice.wakeEnabled = settings.wakeWordEnabled
                }
            }, 12_000)
        }, Chime.DURATION_MS + 150)
    }

    // ---- "Teach Jarvis my voice" ----

    private val enrolled = ArrayList<String>()

    /**
     * Asks the person to say the wake word several times and keeps how the recogniser heard each one. Those spellings are then
     * accepted as the wake word, which is what makes it work for any accent. Progress is read by the Settings screen.
     */
    private var enrollRounds = 10

    private fun enrollWakeWord(rounds: Int) {
        enrollRounds = rounds.coerceIn(6, 60)
        if (destroyed || enrolling) return
        if (!voice.hasWakeWord) {
            enrollStatus = "Download the wake word model in Settings first."
            enrollFinished = true
            return
        }
        enrolling = true
        enrollFinished = false
        enrolled.clear()
        enrolledAudio.clear()
        cancelForeground()
        voice.wakeEnabled = false
        enrollRound(1)
    }

    private val enrolledAudio = ArrayList<FloatArray>()
    private var enrollToken = 0

    private fun enrollRound(round: Int) {
        if (!enrolling) return
        if (round > enrollRounds) { main.postDelayed({ finishEnrollment() }, 1300); return } // a moment for the last spelling to arrive
        val token = ++enrollToken
        // Alternate: "Hey Jarvis" and just "Jarvis", so both are learned.
        val how = listOf("in your normal voice", "a little faster", "slowly", "a bit louder", "softer", "as if from across the room", "like you are in a hurry", "like you are tired")[(round / 2) % 8]
        enrollStatus = (if (round % 2 == 1) "Say “Hey Jarvis”" else "Now say just “Jarvis”") + ", $how  ($round of $enrollRounds)"
        Chime.play(this)
        main.postDelayed({
            if (!enrolling || token != enrollToken) return@postDelayed
            voice.start()
            voice.listenRaw(6000) { text ->
                // How the speech recogniser spells it, kept as an extra way to recognise the wake word.
                val said = text?.trim().orEmpty()
                if (enrolling && said.isNotEmpty()) { enrolled += said; DiagLog.add("enroll", "recogniser heard \"$said\"") }
            }
            voice.captureUtterance { audio ->
                if (!enrolling || token != enrollToken) return@captureUtterance
                enrolledAudio += audio
                enrollStatus = "Got it  (${enrolledAudio.size} of $enrollRounds)"
                DiagLog.add("enroll", "recorded ${audio.size / 16} ms")
                main.postDelayed({ enrollRound(round + 1) }, 900)
            }
            // Nothing heard for a while: say so and try this one again.
            main.postDelayed({
                if (enrolling && token == enrollToken && enrolledAudio.size < round) {
                    voice.cancelCapture(); voice.cancelCommand()
                    enrollStatus = "I didn't hear you. Try again, a little louder."
                    main.postDelayed({ enrollRound(round) }, 1200)
                }
            }, 8000)
        }, Chime.DURATION_MS + 150)
    }

    private fun finishEnrollment() {
        // The recogniser's spellings: keep what contains something like the name; ignore single common words.
        val stop = setOf("hey", "hi", "a", "the", "ok", "okay", "he", "it", "i", "and", "is", "to", "you", "yes", "no")
        val learnedNow = enrolled.map { VoiceInput.words(it).joinToString(" ") }
            .filter { phrase -> phrase.length >= 4 && VoiceInput.words(phrase).any { it !in stop && it.length >= 3 } }
            .toSet()
        settings.learnedWakePhrases = settings.learnedWakePhrases + learnedNow
        voice.setLearnedWakePhrases(settings.learnedWakePhrases)
        val fingerprint = voice.saveTemplates(enrolledAudio.toList(), append = true)
        enrollStatus = when {
            fingerprint -> "Done. Jarvis now has ${voice.templateCount()} recordings of your voice. Try saying “Hey Jarvis” now."
            learnedNow.isNotEmpty() -> "Jarvis learned how the recogniser hears you, but too few clean recordings were made for voice matching. Try again in a quieter place."
            else -> "Nothing useful was recorded. Try again in a quieter place."
        }
        DiagLog.add("enroll", "voice templates saved=$fingerprint, spellings=$learnedNow")
        enrolling = false
        enrollFinished = true
        voice.cancelCapture()
        voice.cancelCommand()
        voice.stop()
        voice.reloadWakeWord { _ ->
            voice.wakeEnabled = settings.wakeWordEnabled
            state = State.IDLE
            resumeListening()
        }
    }

    private fun cancelEnrollment(message: String) {
        if (!enrolling) return
        enrolling = false
        enrollStatus = message
        enrollFinished = true
        voice.cancelCapture()
        voice.cancelCommand()
        voice.wakeEnabled = settings.wakeWordEnabled
        state = State.IDLE
        resumeListening()
    }

    private fun chatPrompt(): String = CHAT_PROMPT.replace("Always reply in English", if (settings.speechLanguage == "ta") "Always reply in Tamil (தமிழ்)" else "Always reply in English")

    /** A short buzz: the phone's way of saying "listening". Silent, instant, and it costs nothing. */
    private fun buzz() {
        runCatching {
            val v = getSystemService(Vibrator::class.java) ?: return
            if (Build.VERSION.SDK_INT >= 26) v.vibrate(VibrationEffect.createOneShot(30, VibrationEffect.DEFAULT_AMPLITUDE))
            else @Suppress("DEPRECATION") v.vibrate(30)
        }
    }

    /** Names the recogniser should expect: Jarvis, and the apps on this phone. Built once, off the main thread's critical path. */
    private val appHintCache by lazy {
        runCatching {
            val pm = packageManager
            val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val names = pm.queryIntentActivities(launcher, 0).map { it.loadLabel(pm).toString() }.filter { it.length in 2..24 }.distinct()
            // People's names help most: the recogniser prefers them, so "call Karthik" isn't heard as "call car thick".
            val people = runCatching {
                com.jarvis.assistant.contacts.ContactResolver(this).contacts()
                    .map { com.jarvis.assistant.contacts.ContactMatcher.normalizeName(it.name) }
                    .filter { it.length in 2..24 && it.all { c -> c.isLetter() || c == ' ' } }
                    .distinct().take(60)
            }.getOrDefault(emptyList())
            listOf("Jarvis", "Hey Jarvis", "selfie camera", "voice recorder", "mobile data", "Wi-Fi") + people + names
        }.getOrDefault(listOf("Jarvis", "Hey Jarvis"))
    }

    private fun appHints(): List<String> = appHintCache

    private var listenToken = 0
    /** What is being said right now, word by word, for the caption in the pop-up. */
    @Volatile private var liveCaption = ""
    @Volatile private var liveLevel = 0f
    /** The conversation stays open (Jarvis keeps listening, quietly) until this time or until the person says "stop". */
    private var sessionUntil = 0L
    @Volatile private var enrolling = false
    /** Set by a scheduled task that had to unlock the phone: lock it again when the task is finished. */
    private var relockAfterTask = false

    /** What Jarvis says when woken and the user has not started speaking: the day's first greeting, otherwise "Yes?". */
    private fun wakePrompt(): String = greeting.takeGreeting() ?: "Yes?"

    /** Offline English recognition, unless the user chose Hindi/Hinglish (then Google's recognizer is used). */
    private val useOfflineAsr get() = voice.canTranscribe && settings.speechLanguage == "en"

    /**
     * Whether Google's recogniser should hear the command now. Never while the phone is locked or in offline mode (nothing leaves the phone
     * then) and only if it exists on this phone and the internet works. Tamil always needs it, since the offline recogniser is English only.
     */
    private fun wantsGoogle(): Boolean {
        if (locked || !(settings.speechEngine == "google" || settings.speechLanguage == "ta")) return false
        val cloudOk = settings.aiMode != AiMode.OFFLINE && Connectivity.isOnline(this) && SpeechRecognizer.isRecognitionAvailable(this)
        return cloudOk || googleOnDevice()
    }

    /** Google's own recogniser that runs on the phone (no internet): Android 13+ with Google's offline speech pack. */
    private fun googleOnDevice(): Boolean =
        Build.VERSION.SDK_INT >= 33 && !CommandListener.onDeviceFailed && runCatching { SpeechRecognizer.isOnDeviceRecognitionAvailable(this) }.getOrDefault(false)

    /** True when the command should be heard by the on-phone Google recogniser: no internet, or the person chose offline-only. */
    private fun googleOnPhone(): Boolean = googleOnDevice() && (settings.aiMode == AiMode.OFFLINE || !Connectivity.isOnline(this))

    /** English (India) unless the person chose Tamil. Never changes by itself. */
    private fun googleLanguage(): String = if (settings.speechLanguage == "ta") "ta-IN" else "en-IN"

    private fun listenWithGoogle(language: String, hints: List<String>, onResult: (String?) -> Unit) {
        google.onDevice = googleOnPhone()
        google.listen(language, hints, { liveCaption = it }, { liveLevel = it }, onResult)
    }

    private fun onHeard(text: String?, followUp: Boolean = false, interrupted: Boolean = false) {
        if (state != State.LISTENING_COMMAND) return
        when {
            // A one-word interruption is almost always "stop", "wait" or "no", often half drowned out
            // by Jarvis's voice. Don't act on it; just listen for what comes next.
            interrupted && text != null && VoiceInput.words(text).size <= 1 && !VoiceInput.isStopCommand(text) ->
                listen(promptIfQuiet = false, followUp = true)
            // Spoken to while a task runs, but nothing was said: carry on with the task (and its held reply, if any).
            text.isNullOrBlank() && interruptedWork -> resumeWork()
            text.isNullOrBlank() && sessionActive() && (useOfflineAsr || wantsGoogle()) -> {
                // Nothing said (right after "Hey Jarvis", or after a reply): keep listening, quietly, until the person says "stop".
                listen(promptIfQuiet = false, followUp = true)
            }
            text.isNullOrBlank() && followUp -> {
                state = State.IDLE
                endSession()
                resumeListening()
            }
            text.isNullOrBlank() -> {
                state = State.IDLE
                update("Didn't catch that")
                say("Sorry, I didn't catch that.", interruptible = true) { hideIslandUnlessSession(); resumeListening() }
            }
            VoiceInput.isStopCommand(text) -> {
                DiagLog.add("heard", "stop: \"$text\"")
                val said = cancelForeground()
                interruptedWork = false
                heldDelivery = null
                state = State.IDLE
                if (said != null) {
                    // Something was running: it is stopped, and Jarvis keeps listening for what to do instead.
                    update(said)
                    say(said, interruptible = true) { afterReply() }
                } else {
                    // Nothing was running: "stop" ends the conversation.
                    endSession()
                    update("Okay")
                    resumeListening()
                }
            }
            else -> {
                sessionUntil = SystemClock.elapsedRealtime() + SESSION_MS
                if (!followUp) worker.execute { runCatching { voice.confirmWakeLearning() } } // the wake-up was real: learn from it
                DiagLog.add("heard", "\"$text\" (${if (followUp) "follow-up" else "after wake word"})")
                Hud.heard(text)
                runTask(text)
            }
        }
    }


    private val CHAT_ONLY = Regex(
        """^(what|what's|whats|who|who's|whose|when|where|why|how|which|is|are|was|were|am|do|does|did|can you tell|could you tell|tell me|""" +
            """explain|define|meaning of|translate|calculate|convert|suggest|recommend|give me (a|an|some)|write (me )?(a|an|some)|""" +
            """hi|hello|hey|thanks|thank you|good morning|good night|good evening|good afternoon|ok|okay|nice|great|cool|awesome|""" +
            """you are|you're|i am|i'm|i feel|i think|i love|i hate|tell a joke|joke|sing|motivate|inspire)\b""",
    )
    /** Looking something up (news, weather, prices, facts): answered from the internet, not by operating the phone. */
    private val INFO_WORDS = Regex(
        """\b(news|headlines?|weather|forecast|temperature|score|scores|price|prices|rate|rates|stock|stocks|latest|definition|meaning|capital of|""" +
            """population|who is|who was|who are|what is|what are|how many|how much|when is|when was|where is|history of|explain)\b""",
    )
    private val ACTION_VERB = Regex(
        """\b(open|launch|close|take|capture|record|click|tap|press|scroll|swipe|type|send|text|call|dial|play|turn|switch|set|start|stop|""" +
            """lock|unlock|navigate|share|copy|paste|search|find|save|delete|add|create|make|show me|go to|enable|disable|increase|decrease|""" +
            """select|choose|read my|check my|compose|reply|download|install|uninstall|mute|unmute|schedule|remind|draft|summari[sz]e|""" +
            """whatsapp|gmail|inbox|mails?|e-?mails?|sms)\b""",
    )

    /**
     * Anything that asks Jarvis to DO something goes to the phone agent, which can use every app. Only plain questions and small talk
     * ("what is the capital of France", "thanks") are answered by chat. Unclear sentences go to the agent too, so Jarvis tries
     * instead of saying it can't.
     */
    private fun isPhoneAction(task: String): Boolean {
        val t = task.lowercase().trim().trimEnd('.', '?', '!')
        if (t.isEmpty()) return false
        if ((CHAT_ONLY.containsMatchIn(t) || INFO_WORDS.containsMatchIn(t)) && !ACTION_VERB.containsMatchIn(t)) return false
        if (!t.contains(' ') && !ACTION_VERB.containsMatchIn(t)) return false // one stray word is not a task
        return true
    }

    /** Chat answers that say Jarvis can't do something it can in fact try: the phone agent takes over. */
    private val REFUSAL = Regex(
        """\b(i can'?t|i cannot|i'm unable|i am unable|i'm not able|i am not able|i don'?t have (the )?(ability|access|capability|permission)|""" +
            """unable to (control|access|open|perform|take|do)|as an ai|i'm just an ai|i'm only an ai|not able to (control|perform|access|open)|""" +
            """i can only (chat|talk|answer)|in this chat mode)\b""",
        RegexOption.IGNORE_CASE,
    )

    /** Lightweight conversational path: no accessibility, screen observation or phone tools. */
    private fun runChatTask(
        task: String,
        earlier: List<Pair<String, String>>,
        id: Int
    ): AgentResult {
        // Which models, in which order, depends on the mode (auto / online / offline) and on what is reachable right now.
        val models = aiRouter.plan(task, TaskKind.CHAT)
        if (models.isEmpty()) {
            return AgentResult(
                false,
                if (settings.modelsInOrder().isEmpty()) "No AI model is set up yet."
                else "None of your models can be used in ${settings.aiMode.name.lowercase()} mode.",
            )
        }

        var lastError = ""
        for ((index, profile) in models.withIndex()) {
            if (isStale(id)) {
                return AgentResult(false, "Cancelled.")
            }

            val config = profile.toConfig()
            if (config.preset.needsKey && config.apiKey.isBlank()) {
                lastError = "${profile.name} has no API key"
                continue
            }

            // For the on-phone model this checks that the server answers and starts it through Termux if it does not.
            val usable = aiRouter.ready(profile, hasAlternative = index < models.lastIndex) { text ->
                main.post { if (!isStale(id) && !destroyed) update(text) }
            }
            if (!usable) {
                lastError = if (Endpoints.isLoopback(profile.baseUrl)) aiRouter.localFailureHint() else "${profile.name} isn't reachable"
                continue
            }

            try {
                main.post {
                    if (!isStale(id) && !destroyed) update("Thinking with ${profile.name}…")
                }

                // Notes the user asked Jarvis to keep go in the message, not the system prompt, so the system prompt stays cacheable.
                if (locked || isStale(id)) return AgentResult(false, UNLOCK_PROMPT)
                val memory = aiRouter.memoryContext(task, profile)
                // Live knowledge: what the internet says about this, put in front of the model (small local one included).
                val web = if (WebKnowledge.needsWeb(task) && Connectivity.isOnline(this)) {
                    main.post { if (!isStale(id) && !destroyed) update("Searching the internet…") }
                    WebKnowledge.contextFor(task, if (Endpoints.isLoopback(profile.baseUrl)) 2600 else 7000)
                        .also { DiagLog.add("web", if (it == null) "nothing found for \"$task\"" else "found ${it.length} characters for \"$task\"") }
                } else null
                val message = listOfNotNull(web, memory.takeIf { it.isNotEmpty() }, task).joinToString("\n\n")

                val session = Llm.newSession(config, chatPrompt(), emptyList())

                session.seedHistory(earlier)
                activeSession = session
                if (isStale(id)) session.cancel()
                // Speak the answer sentence by sentence while it is still being written.
                val streamer = if (settings.streamReplies) {
                    ReplyStreamer({ run -> main.post { run() } }, prepare = { speaker.prepare(it) }) { text, done ->
                        cancelAck() // the answer has started: no acknowledgement over it
                        trace.mark("firstSpeech")
                        say(text, interruptible = true, then = done)
                    }
                } else null
                streamerFor = streamer?.let { id to it }
                history.step(id, "Requested an answer from ${profile.name}.")
                val turn = try {
                    if (locked || isStale(id) || (settings.aiMode == AiMode.OFFLINE && profile.runtimeClient == null)) return AgentResult(false, "Task stopped.")
                    session.send(message, emptyList()) { delta -> streamer?.onDelta(delta) }
                } finally {
                    if (activeSession === session) activeSession = null
                }
                if (turn.toolCalls.isNotEmpty()) {
                    lastError = "${profile.name} unexpectedly returned a tool call"
                    continue
                }

                val reply = turn.text.trim()
                if (reply.isNotBlank()) {
                    history.step(id, "Received the answer.")
                    aiRouter.report(profile, true)
                    streamer?.finish()
                    return AgentResult(true, reply)
                }
                dropStreamer()

                lastError = turn.stopNote ?: "${profile.name} returned an empty reply"
            } catch (e: Throwable) {
                history.step(id, "The model request failed.")
                if (isStale(id)) {
                    return AgentResult(false, "Okay, I stopped.")
                }
                dropStreamer()
                aiRouter.report(profile, false)
                Log.e(TAG, "chat failed with ${profile.name}", e)
                lastError = e.message ?: "Connection failed"
            }
        }

        return AgentResult(
            false, "I couldn't reach any of your AI models. $lastError"
        )
    }

    /**
     * Loads the on-phone model into memory while the user is still speaking, so its answer starts sooner. Only the short
     * chat prompt is sent: the phone-control prompt is about a thousand tokens, and a server that is busy with it would
     * make a following chat question wait. Never starts the server.
     */
    private fun warmLocalModel() {
        if (settings.aiMode == AiMode.ONLINE) return
        // The on-device model: bring it up now if it was stopped, then warm it. Starting is safe to ask for repeatedly.
        if (settings.embeddedRuntimeEnabled && runtime.isSupported() && runtime.hasModel() && !prestarting) {
            prestarting = true
            Thread({
                try {
                    if (runtime.ensureRunning(20_000)) {
                        LocalWarmup.warmAsync(runtime, RuntimeConfig.MODEL_NAME, chatPrompt())
                    }
                } finally {
                    prestarting = false
                }
            }, "jarvis-prestart").apply { isDaemon = true }.start()
            return
        }

    }

    private fun isStale(id: Int) = board.isStale(id, taskId)

    /** Stops a half-spoken streamed answer (the task was replaced, cancelled, or failed part way). Any thread. */
    private fun dropStreamer() {
        val s = streamerFor?.second ?: return
        streamerFor = null
        main.post { s.cancel() }
    }

    /**
     * Stops the task the user is waiting on. Returns what can honestly be said: "Cancelled.", or that part of it was
     * already done and cannot be undone. Instant commands and background answers are not touched.
     */
    private fun cancelForeground(): String? {
        val wasPaused = pausedRoutine != null
        pausedRoutine = null
        val outcome = board.foreground()?.let { board.cancel(it.id) }
        outcome?.let { history.finish(it.task.id, "Cancelled") }
        cancelled = true
        taskId++ // anything still working for the old foreground id is now stale
        activeSession?.cancel()
        activeSession = null
        cancelAck()
        return outcome?.message() ?: getString(R.string.routine_stopped).takeIf { wasPaused }
    }

    private fun typeOf(c: FastCommand) = when (c) {
        is FastCommand.Volume, is FastCommand.Flashlight, is FastCommand.Media, is FastCommand.Ask,
        is FastCommand.SetMode, is FastCommand.SetLanguage, is FastCommand.SetAlarm, is FastCommand.SetTimer, is FastCommand.ScheduleCall, is FastCommand.ScheduleTask, is FastCommand.Remind, FastCommand.ListScheduled, is FastCommand.LogWorkout, is FastCommand.WorkoutQuery, is FastCommand.Calc, FastCommand.Help, FastCommand.Briefing, is FastCommand.Custom, is FastCommand.AboutMe,
        FastCommand.Screenshot, FastCommand.LockScreen, is FastCommand.RuntimeControl,
        -> TaskType.INSTANT
        else -> TaskType.PHONE
    }

    /** Runs [block] holding the screen lock (when [needed]); gives [busy] if the previous screen task does not let go in time. */
    private fun <T> withUi(needed: Boolean, busy: T, block: () -> T): T {
        if (!needed) return block()
        var got = false
        try {
            got = uiLock.tryLock(UI_LOCK_WAIT_MS, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        if (!got) return busy
        try {
            return block()
        } finally {
            uiLock.unlock()
        }
    }

    /** "Cancel", or "stop that, open YouTube". */
    private fun handleCancel(then: String?) {
        val said = cancelForeground()
        interruptedWork = false
        heldDelivery = null
        if (then != null) {
            if (said != null && said != "Cancelled.") pendingNote = said
            runTask(then)
            return
        }
        state = State.IDLE
        hideIslandUnlessSession()
        update(said ?: "Nothing to cancel")
        say(said ?: "There's nothing running.", interruptible = true) { afterReply() }
    }

    /** "Put that in the background (and open WhatsApp)". Only a spoken-answer task can; a screen task needs the screen. */
    private fun handleBackground(then: String?) {
        val fg = board.foreground()
        val moved = fg != null && board.moveToBackground(fg.id)
        if (moved) {
            history.step(fg.id, "Moved to the background.")
            cancelAck()
        }
        interruptedWork = false
        heldDelivery = null
        when {
            moved && then != null -> runTask(then)
            !moved && fg != null && then != null -> handleCancel(then) // a screen task cannot wait in the background: the new command replaces it
            else -> {
                val msg = when {
                    fg == null -> "Nothing is running."
                    moved -> "Okay, I'll keep working on it in the background."
                    else -> "That task is using the screen, so it can't run in the background. Say cancel to stop it."
                }
                if (moved || fg == null) { state = State.IDLE; hideIslandUnlessSession() }
                else { state = State.WORKING; island { it.working(fg?.text ?: "") } }
                say(msg, interruptible = true) { if (state == State.IDLE) resumeListening() }
            }
        }
    }

    /** Back to the running task after the user spoke but said nothing. A reply that arrived meanwhile is spoken now. */
    private fun resumeWork() {
        interruptedWork = false
        val held = heldDelivery
        heldDelivery = null
        val fg = board.foreground()
        when {
            held != null -> held()
            fg != null -> {
                state = State.WORKING
                island { it.working(fg.text) }
                update("Working on: ${fg.text}")
            }
            else -> {
                state = State.IDLE
                hideIslandUnlessSession()
                resumeListening()
            }
        }
    }

    private fun runTask(spoken: String) {
        if (destroyed) return
        if (!phrasesLoaded && !locked) {
            phrasesLoaded = true
            worker.execute { if (!locked) runCatching { phraseMap = memoryStore.phraseCorrections() } }
        }
        val key = Routine.key(spoken)
        if (key == "cancel routine" || key == "रूटीन रोकें") { handleCancel(null); return }
        val resume = key == "continue routine" || key == "रूटीन जारी रखें"
        val prefix = listOf("run routine", "रूटीन चलाओ").firstOrNull { key == it || key.startsWith("$it ") }
        val explicitRoutine = resume || prefix != null
        val task = if (explicitRoutine) spoken else PhraseCorrector.apply(spoken, phraseMap)
        // Phrases about the tasks themselves are never tasks: "cancel", "stop that, open YouTube", "what are you doing".
        when (val control = if (explicitRoutine) null else TaskControl.parse(task)) {
            is TaskControl.Cancel -> { handleCancel(control.then); return }
            is TaskControl.Background -> { handleBackground(control.then); return }
            TaskControl.Status -> {
                val running = board.foreground() != null
                state = if (running) State.WORKING else State.IDLE
                interruptedWork = false
                say(board.describeRunning(), interruptible = true) { if (!running) { hideIslandUnlessSession(); resumeListening() } }
                return
            }
            null -> Unit
        }
        // A bare name must not intercept built-in commands such as "offline mode" or "forget my note".
        val memoryIntent = if (explicitRoutine) null else MemoryIntentParser.parse(task)
        val fast = if (!explicitRoutine && memoryIntent == null) FastCommandRouter.parse(task) else null
        val routine = when {
            resume -> pausedRoutine?.takeIf { it.routine in routines.all() }
            memoryIntent != null || fast != null -> null
            else -> {
                val name = if (prefix == null) key else key.removePrefix(prefix).trim()
                routines.all().firstOrNull { Routine.key(it.name) == name }?.let(::RoutineRun)
            }
        }
        val routineRequest = explicitRoutine || routine != null
        // The same sentence heard twice (a double wake-up, an echo): do it once.
        board.duplicateOf(task, DUPLICATE_WINDOW_MS)?.takeUnless { resume && routine != null }?.let { dup ->
            Log.i(TAG, "ignoring a repeat of task ${dup.id}")
            resumeWork()
            return
        }

        trace.mark("heard")
        pausedRoutine = null
        val type = when {
            routineRequest || memoryIntent != null -> TaskType.PHONE
            fast != null && locked && needsUnlock(fast) -> TaskType.PHONE
            fast != null -> typeOf(fast)
            isPhoneAction(task) -> TaskType.PHONE
            else -> TaskType.CHAT
        }

        // A new command replaces the task in front, except instant ones (volume, flashlight, time) that run alongside it.
        val decision = Interrupt.forNewTask(type, board.foreground())
        decision.cancel?.let { replaced ->
            board.cancel(replaced.id)
            history.finish(replaced.id, "Cancelled")
            activeSession?.cancel()
            activeSession = null
            cancelAck()
            if (decision.note != null) pendingNote = decision.note
        }
        val id = idCounter.incrementAndGet()
        board.start(id, task, type)
        val keep = !routineRequest && !locked && settings.aiMode != AiMode.OFFLINE && memoryIntent == null && fast !is FastCommand.TypeText && fast !is FastCommand.Dial && fast !is FastCommand.CallContact
        if (keep) history.start(id, task, forContext = type != TaskType.INSTANT)
        if (type != TaskType.INSTANT) {
            taskId = id
            cancelled = false
            activeSession = null
        }
        interruptedWork = false
        heldDelivery = null
        state = State.WORKING
        voice.cancelCommand()
        // Do not restart wake-word detection during model processing.
        // This prevents accidental wake-word detections from cancelling a slow Qwen request.
        lastTask = task
        island { it.working(board.foreground()?.text ?: task) }
        update("Working on: ${board.foreground()?.text ?: task}")

        if (routineRequest) {
            runRoutine(task, id, routine, resume)
            return
        }

        // Instant paths first: what the user is teaching Jarvis, then simple phone commands. No language model involved,
        // so they work offline and finish in milliseconds.
        if (memoryIntent != null || fast != null) {
            trace.mark("routed")
            worker.execute {
                val busy = FastActionExecutor.Result(true, false, "I'm still finishing the previous task. Please try again in a moment.")
                val outcome = try {
                    if (memoryIntent != null) {
                        if (!waitForUnlock(id)) {
                            main.post { deliver(task, id, AgentResult(false, UNLOCK_PROMPT), false, "instant") }
                            return@execute
                        }
                        fastActions.handleMemory(memoryIntent).also {
                            if (memoryIntent is MemoryIntent.TeachPhrase) runCatching { phraseMap = memoryStore.phraseCorrections() }
                        }
                    } else {
                        withUi(type == TaskType.PHONE, busy) {
                            val command = requireNotNull(fast)
                            val requiresUnlock = needsUnlock(command)
                            if ((requiresUnlock && !waitForUnlock(id)) || destroyed || isStale(id)) return@withUi FastActionExecutor.Result(true, false, UNLOCK_PROMPT)
                            fastActions.execute(command, canAct = { !destroyed && !isStale(id) && (!requiresUnlock || !locked) }, recordStep = { history.step(id, it) }) { question -> hostFor(id).ask(question) }
                        }
                    }
                } catch (e: Throwable) {
                    Log.e(TAG, "instant action failed", e)
                    FastActionExecutor.Result(true, false, "Something went wrong.")
                }
                trace.mark("acted")
                if (outcome.irreversible) board.markIrreversible(id)
                if (!outcome.handled) {
                    history.step(id, "The direct command could not handle this request. Trying phone control.")
                    // Not something Jarvis can do directly (an app it cannot find, say): the model gets it, as it always did.
                    if (fast is FastCommand.OpenApp) failedApp = fast.query to SystemClock.elapsedRealtime()
                    main.post { if (!isStale(id) && !destroyed) runModelTask(task, id, TaskType.PHONE) }
                    return@execute
                }
                history.step(id, outcome.message)
                val message = learnFromRetry(outcome)
                main.post { deliver(task, id, AgentResult(outcome.success, message), keepInHistory = keep, via = "instant") }
            }
            return
        }
        runModelTask(task, id, type)
    }

    private fun runRoutine(task: String, id: Int, run: RoutineRun?, resuming: Boolean) {
        worker.execute {
            val busy = RoutineRun.Result(false, getString(R.string.routine_busy))
            val host = hostFor(id)
            val result = withUi(true, busy) {
                val unlocked = try { waitForUnlock(id) } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    false
                }
                if (!unlocked) return@withUi RoutineRun.Result(false, UNLOCK_PROMPT)
                if (run == null) return@withUi RoutineRun.Result(false, getString(
                    if (resuming) R.string.routine_not_paused else R.string.routine_not_found))
                run.execute(this, { !host.isCancelled }) { step, progress ->
                    host.status(progress)
                    val action = fastActions.execute(step.command(), {}, { !host.isCancelled }, null)
                    action.message.takeUnless { action.success }
                }
            }
            main.post {
                if (destroyed || isStale(id)) return@post
                pausedRoutine = result.remaining.takeUnless { locked }
                deliver(task, id, AgentResult(result.success, result.message), keepInHistory = false, via = "routine")
            }
        }
    }

    private fun needsUnlock(c: FastCommand) = when (c) {
        is FastCommand.Volume, is FastCommand.Flashlight, is FastCommand.Media, is FastCommand.Ask, is FastCommand.ScheduleCall, is FastCommand.ScheduleTask, is FastCommand.Remind, FastCommand.ListScheduled, is FastCommand.LogWorkout, is FastCommand.WorkoutQuery, is FastCommand.Calc, FastCommand.Help, FastCommand.Briefing, is FastCommand.Custom, is FastCommand.AboutMe,
        -> false
        else -> true
    }

    /**
     * If the user repeats a failed "open <name>" with the correct app name, the first name was probably a mis-hearing.
     * It is saved so it works next time, but only when the two names plausibly sound alike (so "open maps" after a
     * failed "open whtsup" never teaches that whtsup means Maps).
     */
    private fun learnFromRetry(outcome: FastActionExecutor.Result): String {
        val failed = failedApp
        val entry = outcome.app
        if (failed == null || entry == null || !outcome.success) return outcome.message
        failedApp = null
        if (SystemClock.elapsedRealtime() - failed.second > RETRY_LEARN_MS) return outcome.message
        if (outcome.how !in setOf("exact", "builtin", "learned", "prefix")) return outcome.message
        if (!AppMatcher.similar(failed.first, entry.label)) return outcome.message
        fastActions.learnAlias(failed.first, entry)
        return "${outcome.message} I'll remember that \"${failed.first}\" means ${entry.label}."
    }

    /** The model path: acknowledge, then let the phone agent or the chat model answer on the worker thread. */
    private fun runModelTask(task: String, id: Int, type: TaskType) {
        scheduleAck(id)
        val earlier = if (settings.aiMode == AiMode.OFFLINE || locked) emptyList() else recentConversation()
        val phoneAction = type == TaskType.PHONE

        worker.execute {
            val result = try {
                if (phoneAction) {
                    withUi(true, AgentResult(false, "I'm still finishing the previous task. Please try again in a moment.")) {
                        if (!waitForUnlock(id)) return@withUi AgentResult(false, UNLOCK_PROMPT)
                        PhoneAgent(settings, hostFor(id), aiRouter).run(task, earlier)
                    }
                } else {
                    if (!waitForUnlock(id, automatic = false)) AgentResult(false, UNLOCK_PROMPT)
                    else {
                        val chat = runChatTask(task, earlier, id)
                        // "I can't open apps": it can. Hand the request to the phone agent instead of passing the refusal on.
                        if (chat.success && (chat.summary.contains("[[PHONE]]") || REFUSAL.containsMatchIn(chat.summary)) && JarvisAccessibilityService.instance != null && !isStale(id)) {
                            DiagLog.add("route", "chat refused (\"${chat.summary.take(80)}\"): trying the phone agent")
                            withUi(true, chat) {
                                if (!waitForUnlock(id)) AgentResult(false, UNLOCK_PROMPT)
                                else PhoneAgent(settings, hostFor(id), aiRouter).run(task, earlier)
                            }
                        } else chat
                    }
                }
            } catch (e: Throwable) {
                Log.e(TAG, "task failed", e)
                AgentResult(false, "Something went wrong: ${e.message}")
            }
            trace.mark("model")
            main.post { deliver(task, id, result, keepInHistory = true, via = "model") }
        }
    }

    /**
     * No "On it." before every request. If the answer takes more than a moment, one short, varied acknowledgement is
     * spoken; fast answers get none. Instant commands never get one.
     */
    private fun scheduleAck(id: Int) {
        cancelAck()
        val r = Runnable {
            pendingAck = null
            if (!destroyed && !isStale(id) && state == State.WORKING) say(acks.next())
        }
        pendingAck = r
        main.postDelayed(r, ACK_DELAY_MS)
    }

    private fun cancelAck() {
        pendingAck?.let { main.removeCallbacks(it) }
        pendingAck = null
    }

    /** Shows and speaks the result of task [id], unless the user interrupted it meanwhile. */
    private fun deliver(task: String, id: Int, result0: AgentResult, keepInHistory: Boolean, via: String) {
        if (destroyed || isStale(id)) return
        cancelAck()
        val tracked = board.get(id)
        board.finish(id, result0.success, result0.summary)
        if (!result0.success && via == "model") history.step(id, result0.summary)
        history.finish(id, if (result0.success) "Completed" else "Failed")
        when {
            // Finished while the user moved on: say so when Jarvis is free, without taking over the conversation.
            tracked?.background == true -> { announceBackground(tracked.text, result0); return }
            // An instant command that ran next to a longer task: answer it briefly; the longer task is still in front.
            tracked?.type == TaskType.INSTANT && board.foreground() != null -> { say(result0.summary, interruptible = true); return }
            // The user is talking to Jarvis right now: do not talk over them. Spoken afterwards, or dropped if they say something new.
            state == State.LISTENING_COMMAND -> { heldDelivery = { deliverNow(task, id, result0, keepInHistory, via) }; return }
        }
        deliverNow(task, id, result0, keepInHistory, via)
    }

    private fun announceBackground(text: String, result: AgentResult) {
        val line = "Finished: ${result.summary}"
        if (state == State.IDLE) say(line, interruptible = true) else backgroundDone.addLast(line)
        Log.i(TAG, "background task finished: ${text.length} chars")
    }

    private fun deliverNow(task: String, id: Int, result0: AgentResult, keepInHistory: Boolean, via: String) {
        if (destroyed || isStale(id)) return
        // The first interaction of the day carries a greeting: "Good morning, sir. Opened YouTube."
        val streamer = streamerFor?.takeIf { it.first == id }?.second
        streamerFor = null
        val streamed = streamer != null && streamer.spoken > 0
        // A streamed answer was already spoken piece by piece, so the greeting and notes are kept for the next reply.
        val prefix = if (streamed) null else greeting.takePrefix()
        val note = if (streamed) null else pendingNote.also { pendingNote = null }
        val result = AgentResult(result0.success, listOfNotNull(prefix, note, result0.summary).joinToString(" "))
        Hud.reply(result.summary)
        lastResult = result.summary.takeUnless { locked }
        if (keepInHistory && !locked && settings.aiMode != AiMode.OFFLINE) remember(task, result.summary)
        if (streamed) {
            // Each sentence is shown as it is spoken; the final text appears when the last one is done.
            streamer.whenDone {
                island { it.finish(result.success, result.summary) }
                update(result.summary)
                state = State.IDLE
                afterReply()
            }
        } else {
            island { it.finish(result.success, result.summary) }
            update(result.summary)
            say(result.summary, interruptible = true) {
                state = State.IDLE
                afterReply()
            }
        }
        trace.finish(via)
    }

    /** After a reply: listen for a follow-up without the wake word, or go back to waiting. */
    private fun afterReply() {
        if (relockAfterTask) {
            relockAfterTask = false
            sessionUntil = 0L
            Thread {
                runCatching {
                    Thread.sleep(1200)
                    val locked = JarvisAccessibilityService.instance?.lockNow() == true
                    DiagLog.add("schedule", "locked the phone again: $locked")
                }
            }.start()
            Hud.hide()
            state = State.IDLE
            resumeListening()
            return
        }
        if (destroyed) return
        // Background tasks that finished meanwhile are announced first, one at a time.
        backgroundDone.removeFirstOrNull()?.let { line ->
            say(line, interruptible = true) { afterReply() }
            return
        }
        if (sessionActive() && (useOfflineAsr || wantsGoogle())) listen(promptIfQuiet = false, followUp = true)
        else { endSession(); resumeListening() }
    }

    private fun remember(task: String, reply: String) {
        conversation.addLast(task to reply)
        while (conversation.size > 3) conversation.removeFirst()
        lastExchangeAt = System.currentTimeMillis()
    }

    /** The last few exchanges, if the conversation is still going (within 10 minutes). */
    private fun recentConversation(): List<Pair<String, String>> {
        if (System.currentTimeMillis() - lastExchangeAt > 10 * 60_000) conversation.clear()
        return conversation.toList()
    }

    /** Goes back to waiting for "Hey Jarvis" (loading any models downloaded since). */
    private fun resumeListening() {
        if (destroyed || !settings.switchedOn || state != State.IDLE) return
        voice.echoCancellation = settings.interruptByTalking
        voice.load { error ->
            if (destroyed || state != State.IDLE) return@load
            voice.wakeEnabled = settings.wakeWordEnabled
            voice.googleWakeEnabled = settings.googleWake
            when {
                error != null -> update(error)
                !settings.wakeWordEnabled -> { voice.stop(); update("Ready. Tap the mic to talk.") }
                !voice.hasWakeWord -> update("Ready. Download the wake word in Settings to use \"${settings.wakePromptPhrase}\".")
                else -> { voice.start(); update("Say \"${settings.wakePromptPhrase}\"") }
            }
        }
    }

    /**
     * Accessibility services can't act behind the lock screen, so the phone has to be unlocked first. With "unlock for me" on (and phone
     * control on), Jarvis wakes the screen, dismisses a swipe lock, and types the saved PIN into a PIN lock. If there is no saved PIN
     * it asks for it aloud and waits for the person to type it on the lock screen. Otherwise it asks to be unlocked and waits.
     * [automatic] is false for plain questions, which don't need the screen and so never unlock the phone by themselves.
     */
    @Suppress("DEPRECATION")
    private fun waitForUnlock(id: Int, automatic: Boolean = true): Boolean {
        val keyguard = getSystemService(KeyguardManager::class.java)
        if (destroyed || isStale(id)) return false
        if (!keyguard.isKeyguardLocked) return true
        val a11y = JarvisAccessibilityService.instance
        if (automatic && settings.autoUnlock) {
            showOverLockScreen(Intent(this, com.jarvis.assistant.ui.UnlockActivity::class.java))
            DiagLog.add("unlock", "unlock screen requested (secure=${keyguard.isKeyguardSecure}, phone control=${a11y != null})")
            if (keyguard.isKeyguardSecure) {
                val pin = SecretStore.readPin(this)
                if (pin != null && a11y != null) {
                    Thread.sleep(900) // let the PIN pad come up
                    val typed = a11y.enterPin(pin)
                    DiagLog.add("unlock", "typed the PIN: $typed")
                    if (!typed) Log.w(TAG, "could not type the PIN on the lock screen")
                } else if (pin != null) {
                    main.post { if (!destroyed && !isStale(id) && locked) { Hud.status("Unlock to continue"); update("Turn on phone control so I can type your PIN, or type it yourself") } }
                } else {
                    main.post { if (!destroyed && !isStale(id) && locked) { Hud.status("Enter your PIN"); update("Enter your PIN to continue") } }
                }
            }
            val until = SystemClock.elapsedRealtime() + 45_000
            while (locked && SystemClock.elapsedRealtime() < until && !destroyed && !isStale(id)) Thread.sleep(200)
            if (!locked) { Thread.sleep(400); return !destroyed && !isStale(id) } // let the home screen settle
            // Still locked (wrong PIN, or the person didn't unlock): fall back to asking.
        } else {
            getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "jarvis:wake")
                .acquire(3000)
        }
        // No spoken "please unlock": the screen shows it, Jarvis keeps listening, and the task goes ahead as soon as the phone is unlocked.
        main.post { if (!destroyed && !isStale(id) && locked) { Hud.status("Unlock to continue"); update("Unlock the phone to continue") } }
        val deadline = SystemClock.elapsedRealtime() + 180_000
        while (locked && SystemClock.elapsedRealtime() < deadline && !destroyed && !isStale(id)) Thread.sleep(200)
        return !destroyed && !isStale(id) && !locked
    }

    private fun hostFor(id: Int) = object : AgentHost {
        override val isCancelled get() = destroyed || locked || isStale(id)
        override fun recordStep(label: String) = history.step(id, label)
        override fun onIrreversible() {
            board.markIrreversible(id)
        }
        override fun attachSession(session: ChatSession) {
            activeSession = session
            if (isStale(id)) session.cancel()
        }
        override fun status(text: String) {
            main.post {
                if (!destroyed && !isStale(id)) update(text)
            }
        }
        override fun ask(question: String): String? {
            val latch = CountDownLatch(1)
            var answer: String? = null
            main.post {
                if (isCancelled) {
                    latch.countDown()
                    return@post
                }
                update("Asking: $question")
                say(question) {
                    island { it.listening(if (useOfflineAsr) ({ voice.partialText }) else null, { voice.level }) }
                    val got: (String?) -> Unit = { text ->
                        if (!isCancelled) {
                            answer = text
                            island { it.working() }
                        }
                        latch.countDown()
                    }
                    if (isCancelled) got(null)
                    else if (useOfflineAsr) voice.listenForCommand(10_000) { got(it) }
                    else if (settings.aiMode == AiMode.OFFLINE) got(null)
                    else { voice.stop(); google.listen(googleLanguage()) { got(it); if (voice.hasWakeWord) voice.start() } }
                }
            }
            // Give up after a minute, or straight away if the task is stopped.
            val deadline = System.currentTimeMillis() + 60_000
            while (!latch.await(200, TimeUnit.MILLISECONDS)) {
                if (destroyed || isStale(id) || System.currentTimeMillis() > deadline) break
            }
            return answer.takeUnless { isCancelled }
        }
    }

    // ---- Notification ----

    /** Runs [block] on the task island, if phone control is on and the island is enabled. */
    private fun island(block: (com.jarvis.assistant.ui.TaskIsland) -> Unit) {
        if (locked || !settings.showIsland) return
        JarvisAccessibilityService.instance?.island?.let {
            it.onStop = { start(this, ACTION_STOP_TASK) }
            runCatching { block(it) }
        }
    }

    private fun update(message: String) {
        val text = if (locked) "Unlock to view Jarvis" else message
        status = text
        // The pop-up stays for as long as anything is happening or the conversation is open.
        island { it.pinned = state != State.IDLE || sessionActive() }
        voice.interruptListening = state == State.WORKING // so "stop" or "wait" ends a running task
        if (state == State.WORKING && !text.startsWith("Working on:")) island { it.status(text) }
        phase = when (state) {
            State.IDLE -> Phase.IDLE
            State.LISTENING_COMMAND -> Phase.LISTENING
            State.WORKING -> Phase.WORKING
        }
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(text))
        statusListener?.invoke(text)
    }

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        // While waiting for "Hey Jarvis": the quietest notification Android allows a listening service to have. It sits collapsed in
        // the silent section with no buttons, no sound and nothing on the lock screen.
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_STANDBY, "Jarvis (standby)", NotificationManager.IMPORTANCE_MIN).apply {
                description = "Shown quietly while Jarvis waits for \"Hey Jarvis\". You can turn this channel off in Android's notification settings."
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_SECRET
            },
        )
        // While you are talking to it: Jarvis shows its controls (talk, stop task, turn off).
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Jarvis (active)", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) },
        )
    }

    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        fun action(action: String, code: Int) =
            PendingIntent.getService(this, code, Intent(this, JarvisService::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE)
        val builder = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_jarvis)
            .setContentTitle("Jarvis")
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(open)
            // Always there, not only while Jarvis is busy.
            .addAction(0, getString(R.string.talk), action(ACTION_LISTEN, 1))
            .addAction(0, getString(R.string.notif_stop_task), action(ACTION_STOP_TASK, 2))
            .addAction(0, getString(R.string.turn_off), action(ACTION_SHUTDOWN, 3))
        return builder.build()
    }

    companion object {
        private const val UNLOCK_PROMPT = "Please unlock your phone to continue."
        private const val ENTER_PIN_PROMPT = "Please enter your PIN."
        private const val TAG = "JarvisService"
        private const val CHANNEL = "jarvis_active"
        private const val CHANNEL_STANDBY = "jarvis_standby"
        private const val CHANNEL_WAKE = "jarvis_wake"
        private const val CHANNEL_REMINDER = "jarvis_reminders"
        private const val CHANNEL_ATTENTION = "jarvis_attention"
        private const val ATTENTION_NOTIFICATION_ID = 8
        const val WAKE_NOTIFICATION_ID = 7
        private const val NOTIFICATION_ID = 1
        const val ACTION_RUN = "com.jarvis.assistant.RUN"
        const val ACTION_WAKE_SETTINGS = "com.jarvis.assistant.WAKE_SETTINGS"
        const val ACTION_LISTEN = "com.jarvis.assistant.LISTEN"
        const val ACTION_STOP_TASK = "com.jarvis.assistant.STOP_TASK"
        const val ACTION_ENROLL = "com.jarvis.assistant.ENROLL"
        const val ACTION_TEST_GEMINI = "com.jarvis.assistant.TEST_GEMINI"
        const val ACTION_TEST_GOOGLE_WAKE = "com.jarvis.assistant.TEST_GOOGLE_WAKE"
        const val ACTION_RUN_SCHEDULED_CALL = "com.jarvis.assistant.RUN_SCHEDULED_CALL"
        const val ACTION_ENROLL_CANCEL = "com.jarvis.assistant.ENROLL_CANCEL"
        const val ACTION_FORGET_VOICE = "com.jarvis.assistant.FORGET_VOICE"

        /** Progress of "Teach Jarvis my voice", read by the Settings screen. */
        @Volatile var enrollStatus: String = ""
        @Volatile var enrollFinished: Boolean = true
        const val ACTION_SHUTDOWN = "com.jarvis.assistant.SHUTDOWN"
        const val EXTRA_TASK = "task"
        /** How long to wait for a follow-up after a reply. */
        /** How long one quiet follow-up window waits; windows repeat until the session ends. */
        private const val FOLLOW_UP_MS = 45_000L
        /** The conversation stays open this long after the last thing said, unless the person says "stop". */
        private const val SESSION_MS = 10 * 60_000L
        /** The wait before Google starts listening, so the wake chime is not heard as speech. */
        private const val GOOGLE_START_DELAY_MS = 240L
        /** The same sentence starting again within this time of the first is one request heard twice (a double wake-up or an echo). */
        private const val DUPLICATE_WINDOW_MS = 1200L
        /** A new screen task waits this long for the one it replaces to let go of the screen. */
        private const val UI_LOCK_WAIT_MS = 5000L
        /** An answer that takes longer than this gets one short acknowledgement. */
        private const val ACK_DELAY_MS = 1500L
        /** A repeated command within this time after a failed one can teach Jarvis the first (mis-heard) name. */
        private const val RETRY_LEARN_MS = 20_000L
        private const val TRIM_RUNNING_CRITICAL = 15 // ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL

        private const val CHAT_PROMPT = "You are Jarvis, a helpful and capable Android phone assistant. " +
            "Always reply in English, naturally and concisely, even if the request looks like it was misheard or is in another language. " +
            "If the user asks for anything to be done on the phone (open an app, call, message, camera, settings, anything on the screen), " +
            "reply with exactly [[PHONE]] and nothing else: the phone controller will do it. " +
            "You have live internet access: when the message begins with WEB RESULTS, those were just fetched from the internet, so answer " +
            "from them (they are newer than anything you remember), say which source they came from in a few words, and say so honestly if they " +
            "don't contain the answer. " +
            "When asked for a list of N items (for example top 10 news), give exactly N numbered short lines, newest first, each with its source name, " +
            "and no long introduction or conclusion. Keep other answers short and clear, in plain sentences that are easy to listen to. " +
            "Never say you can't do something or that you lack the ability; answer, or reply with [[PHONE]]."

        enum class Phase { OFF, IDLE, LISTENING, WORKING }

        @Volatile var running = false
            private set
        @Volatile var phase = Phase.OFF
            private set
        @Volatile var status = "Off"
            private set
        @Volatile var lastTask: String? = null
            private set
        @Volatile var lastResult: String? = null
            private set
        @androidx.annotation.VisibleForTesting
        fun resetForTest() { lastTask = null; lastResult = null; status = "Off"; phase = Phase.OFF }

        /** Set by the visible activity to mirror status changes. Called on the main thread. */
        var statusListener: ((String) -> Unit)? = null

        /** Returns false if Jarvis can't start yet because microphone permission is missing. */
        fun start(context: Context, action: String? = null, task: String? = null): Boolean {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                return false
            }
            Settings(context).switchedOn = true
            val intent = Intent(context, JarvisService::class.java).setAction(action).putExtra(EXTRA_TASK, task)
            ContextCompat.startForegroundService(context, intent)
            return true
        }

        /** Turns Jarvis off and keeps it off until the user turns it on again. */
        fun stop(context: Context) {
            Settings(context).switchedOn = false
            // stopService never creates the service, unlike sending it a "shut down" intent.
            context.stopService(Intent(context, JarvisService::class.java))
        }

        /** For automatic starts (boot, phone control connecting): only if the user left Jarvis on. */
        fun startIfSwitchedOn(context: Context) {
            if (Settings(context).switchedOn) start(context)
        }
    }
}
