package com.jarvis.assistant.voice

import android.Manifest
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.k2fsa.sherpa.onnx.EndpointConfig
import com.k2fsa.sherpa.onnx.EndpointRule
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import java.io.File

/** The "Hey Jarvis" keyword model: a 17 MB download, of which only ~5 MB of int8 files are kept. */
object WakeModel {
    const val URL = "https://github.com/k2-fsa/sherpa-onnx/releases/download/kws-models/sherpa-onnx-kws-zipformer-gigaspeech-3.3M-2024-01-01.tar.bz2"
    const val ENCODER = "encoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx"
    const val DECODER = "decoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx"
    const val JOINER = "joiner-epoch-12-avg-2-chunk-16-left-64.int8.onnx"
    val KEEP_FILES = setOf(ENCODER, DECODER, JOINER, "tokens.txt")
    /**
     * BPE tokens from the model's bpe.model, with per-keyword boost (:) and threshold (#). Several spellings of
     * "Jarvis" ("JA R VI S", "JA R VE S"...) so accents match; lower thresholds than the first version, which
     * only caught clear, studio-like pronunciation. The transcription fallback in [VoiceInput] covers the rest.
     */
    const val KEYWORDS = "▁JA R VI S :3.0 #0.08 @JARVIS\n▁HE Y ▁JA R VI S :3.0 #0.05 @HEY_JARVIS\n▁HA Y ▁JA R VI S :3.0 #0.05 @HEY_JARVIS\n▁HI ▁JA R VI S :3.0 #0.05 @HEY_JARVIS\n▁JA R V I S :3.0 #0.08 @JARVIS\n▁HE Y ▁JA R V I S :3.0 #0.05 @HEY_JARVIS\n▁HA Y ▁JA R V I S :3.0 #0.05 @HEY_JARVIS\n▁HI ▁JA R V I S :3.0 #0.05 @HEY_JARVIS\n▁JA R VI Z :3.0 #0.08 @JARVIS\n▁HE Y ▁JA R VI Z :3.0 #0.05 @HEY_JARVIS\n▁HA Y ▁JA R VI Z :3.0 #0.05 @HEY_JARVIS\n▁HI ▁JA R VI Z :3.0 #0.05 @HEY_JARVIS\n▁JA R VE S :3.0 #0.08 @JARVIS\n▁HE Y ▁JA R VE S :3.0 #0.05 @HEY_JARVIS\n▁HA Y ▁JA R VE S :3.0 #0.05 @HEY_JARVIS\n▁HI ▁JA R VE S :3.0 #0.05 @HEY_JARVIS\n▁JE R VI S :3.0 #0.08 @JARVIS\n▁HE Y ▁JE R VI S :3.0 #0.05 @HEY_JARVIS\n▁HA Y ▁JE R VI S :3.0 #0.05 @HEY_JARVIS\n▁HI ▁JE R VI S :3.0 #0.05 @HEY_JARVIS\n▁JA R ▁VI S :3.0 #0.08 @JARVIS\n▁HE Y ▁JA R ▁VI S :3.0 #0.05 @HEY_JARVIS\n▁HA Y ▁JA R ▁VI S :3.0 #0.05 @HEY_JARVIS\n▁HI ▁JA R ▁VI S :3.0 #0.05 @HEY_JARVIS\n"
    /** Listened for while Jarvis speaks: "stop" cuts it off even when the words are drowned by its own voice. */
    const val STOP_KEYWORD = "▁ST O P :2.0 #0.15 @STOP"
    fun dir(context: Context) = File(context.filesDir, "kws")
    fun isInstalled(context: Context) = KEEP_FILES.all { File(dir(context), it).exists() }
}

/** Offline English speech recognition for commands (Kroko streaming zipformer, ~70 MB). */
object SpeechModel {
    const val URL = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-streaming-zipformer-en-kroko-2025-08-06.tar.bz2"
    val KEEP_FILES = setOf("encoder.onnx", "decoder.onnx", "joiner.onnx", "tokens.txt")
    fun dir(context: Context) = File(context.filesDir, "asr")
    fun isInstalled(context: Context) = KEEP_FILES.all { File(dir(context), it).exists() }
}

/**
 * Owns the microphone. Listens for the wake word, then transcribes the command from the same
 * audio stream, so nothing is lost between "Hey Jarvis" and what follows. Everything runs on
 * the phone. Callbacks are delivered on the main thread.
 */
class VoiceInput(private val context: Context, private val onWake: () -> Unit) {

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var spotter: KeywordSpotter? = null
    @Volatile private var recognizer: OnlineRecognizer? = null
    @Volatile private var running = false
    /** Set by [release]; a model load still in progress must not bring the microphone back. */
    @Volatile private var released = false
    private var thread: Thread? = null

    /** Bumped by every start() and stop(), so a microphone thread that is still winding down can never run beside a new one. */
    @Volatile private var generation = 0

    /**
     * Given the words heard so far, returns how long (ms) the user must stay quiet before the command counts as finished,
     * or null to wait for the normal end-of-speech timeout. Lets "open YouTube" run without waiting a full second.
     */
    @Volatile var earlyAccept: ((String) -> Long?)? = null

    /** Called on the main thread when the microphone stopped working and is being reopened (problem is "failed" or "blocked"), or "ok" once it recovered. */
    @Volatile var onMicProblem: ((problem: String, attempts: Int) -> Unit)? = null

    /** While true, microphone audio is ignored (Jarvis is talking and mustn't hear itself). */
    @Volatile var muted = false

    /** Microphone loudness right now, 0..1, for the island's sound bars. */
    @Volatile var level = 0f
        private set

    @Volatile var customWakePhrase = ""
    private var capturedPhrase = ""

    @Volatile var wakeEnabled = true

    /**
     * Second wake-word detector for voices and accents the small keyword model misses: while someone is
     * talking, the speech recogniser transcribes it and a fuzzy match on "Jarvis" wakes the assistant.
     * Costs nothing while the room is quiet (it only runs on speech).
     */
    @Volatile var asrWakeFallback = true

    /** Use the phone's echo cancellation so the user can talk over Jarvis. Applies when the microphone next opens. */
    @Volatile var echoCancellation = true

    // While Jarvis speaks with the microphone open: the words it's saying, so its own echo isn't
    // mistaken for the user. Set by [listenWhileSpeaking].
    @Volatile private var speakingWords: Set<String>? = null
    @Volatile private var speakingSaysName = false
    @Volatile private var speakingSaysStop = false
    @Volatile private var onBargeIn: ((stop: Boolean) -> Unit)? = null
    private var echoStream: OnlineStream? = null // audio thread only
    private var stopStream: OnlineStream? = null // audio thread only
    private var echoFor: Set<String>? = null
    private val sinceSpeaking = ArrayDeque<FloatArray>() // last few seconds while Jarvis speaks
    /** For diagnostics: what was heard while Jarvis was speaking, phrase by phrase. */
    val echoLog = mutableListOf<String>()
    /** For diagnostics: what was last heard while Jarvis was speaking. */
    @Volatile var lastEchoHeard = ""
        private set
    /** Jarvis's words to strip from the start of a command that began by talking over it. */
    private var echoToStrip: Set<String>? = null

    // Automatic gain: a normal or quiet voice is lifted to the level the models handle well. See [MicGain].
    @Volatile var autoGain = true
    private val micGain = MicGain() // audio thread only
    val gain get() = if (autoGain) micGain.gain else 1f

    // Command state, touched by the audio thread and main thread.
    private val lock = Any()
    private var command: CommandSession? = null

    /** Text recognised so far in the current command, or "" when not transcribing. */
    val partialText: String get() = synchronized(lock) { command?.text.orEmpty() }

    /**
     * True once the user has made speech-like sound since the wake word. Unlike [partialText] this
     * reacts instantly (recognition lags ~0.5 s behind), so it's what decides whether to say "Yes?".
     */
    @Volatile var speechSinceWake = false
        private set

    // Background noise level, learned while waiting for the wake word, so "speech" adapts to the room.
    private val noiseFloor get() = micGain.noiseFloor
    // Audio heard between the wake word and the command session starting, so no words are lost.
    private val afterWake = ArrayList<FloatArray>()
    private var capturing = false
    // The last 1.5 s heard while waiting for the wake word. The keyword is only confirmed a moment
    // after it's said, so this is replayed into the transcriber to catch words said straight after it.
    private val recent = ArrayDeque<FloatArray>()

    val canTranscribe get() = recognizer != null

    /** Whether the microphone is open. */
    val isListening get() = running
    val hasWakeWord get() = spotter != null

    /**
     * Keep listening while Jarvis says [spoken], so the user can interrupt by talking (or by saying
     * "Jarvis" or "stop"). [bargeIn] runs on the main thread when they do, with stop = true if they
     * just said "stop"; otherwise the words they said are waiting for the next [listenForCommand].
     */
    fun listenWhileSpeaking(spoken: String, bargeIn: (stop: Boolean) -> Unit) {
        onBargeIn = bargeIn
        val custom = customWakePhrase
        speakingSaysName = (custom.isNotEmpty() && " ${words(spoken).joinToString(" ")} ".contains(" ${custom.lowercase()} ")) ||
            words(spoken).any { it.length >= 4 && editDistance(it, "jarvis") <= 1 }
        speakingSaysStop = soundsLikeStop(spoken)
        speakingWords = words(spoken).toSet()
        muted = false
    }

    fun stopListeningWhileSpeaking() {
        speakingWords = null
        onBargeIn = null
    }

    /** Loads whichever models are installed. Calls [ready] on the main thread with an error message or null. */
    fun load(ready: (error: String?) -> Unit) {
        if (released) return
        Thread {
            val errors = mutableListOf<String>()
            if (spotter == null && WakeModel.isInstalled(context)) {
                try {
                    val dir = WakeModel.dir(context)
                    // The standard pronunciations, then spellings for other accents. Lines with the same pieces as an earlier line are dropped.
                    val seen = HashSet<String>()
                    // A line with a piece the model doesn't have would stop the whole wake word from loading, so each one is checked.
                    val known = File(dir, "tokens.txt").takeIf { it.isFile }?.readLines()?.map { it.substringBefore(' ') }?.toHashSet()
                    val learned = runCatching { WakePhrase.learnedLines(context, com.jarvis.assistant.Settings(context).learnedWakePhrases) }.getOrDefault("")
                    val keywords = (WakeModel.KEYWORDS + WakePhrase.accentVariantLines(context) + learned).lines()
                        .filter { line ->
                            line.isNotBlank() && (known == null || line.substringBefore(" :").split(' ').all { it in known }) &&
                                seen.add(line.substringBefore(" :"))
                        }.joinToString("\n") + "\n"
                    File(dir, "jarvis_keywords.txt").writeText(keywords)
                    spotter = KeywordSpotter(
                        config = KeywordSpotterConfig(
                            featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
                            modelConfig = OnlineModelConfig(
                                transducer = OnlineTransducerModelConfig(
                                    encoder = File(dir, WakeModel.ENCODER).absolutePath,
                                    decoder = File(dir, WakeModel.DECODER).absolutePath,
                                    joiner = File(dir, WakeModel.JOINER).absolutePath,
                                ),
                                tokens = File(dir, "tokens.txt").absolutePath,
                                numThreads = 1,
                            ),
                            keywordsFile = File(dir, "jarvis_keywords.txt").absolutePath,
                            keywordsScore = 3.0f,
                            keywordsThreshold = 0.05f,
                        ),
                    )
                } catch (e: Throwable) { // native errors included: report, never crash
                    Log.e(TAG, "wake word model failed to load", e)
                    errors += "The wake word couldn't start. Try downloading it again in Settings."
                }
            }
            if (recognizer == null && SpeechModel.isInstalled(context)) {
                try {
                    val dir = SpeechModel.dir(context)
                    recognizer = OnlineRecognizer(
                        config = OnlineRecognizerConfig(
                            featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
                            modelConfig = OnlineModelConfig(
                                transducer = OnlineTransducerModelConfig(
                                    encoder = File(dir, "encoder.onnx").absolutePath,
                                    decoder = File(dir, "decoder.onnx").absolutePath,
                                    joiner = File(dir, "joiner.onnx").absolutePath,
                                ),
                                tokens = File(dir, "tokens.txt").absolutePath,
                                numThreads = 2,
                            ),
                            enableEndpoint = true,
                            endpointConfig = EndpointConfig(
                                rule1 = EndpointRule(false, 2.4f, 0f),
                                rule2 = EndpointRule(true, 1.2f, 0f),
                                rule3 = EndpointRule(false, 0f, 20f),
                            ),
                        ),
                    )
                } catch (e: Throwable) {
                    Log.e(TAG, "speech model failed to load", e)
                    errors += "Offline speech recognition couldn't start; using Google's instead."
                }
            }
            if (released) {
                // Turned off while loading: free what was just loaded and stay quiet.
                spotter?.release(); spotter = null
                recognizer?.release(); recognizer = null
                return@Thread
            }
            main.post { if (!released) ready(errors.firstOrNull()) }
        }.start()
    }

    /** Opens the microphone and starts listening (for the wake word, and for commands when asked). */
    fun start() {
        if (released || running || (spotter == null && recognizer == null)) return
        running = true
        val gen = ++generation
        thread = Thread({ loop(gen) }, "jarvis-mic").apply { start() }
    }

    /** Closes the microphone (e.g. so Google's recognizer can use it). */
    fun stop() {
        running = false
        generation++
        thread?.let { if (it !== Thread.currentThread()) it.join(1500) }
        thread = null
    }

    fun release() {
        released = true
        stop()
        cancelCommand()
        spotter?.release(); spotter = null
        recognizer?.release(); recognizer = null
    }

    /**
     * Transcribe what the user says next. [onResult] gets the text, or null if nothing was said
     * within [silenceTimeoutMs]. Requires the speech model ([canTranscribe]).
     */
    fun listenForCommand(silenceTimeoutMs: Long = 7000, onResult: (String?) -> Unit) {
        val asr = recognizer ?: run { onResult(null); return }
        synchronized(lock) {
            command?.stream?.release()
            command = CommandSession(asr.createStream(""), silenceTimeoutMs, onResult, echoToStrip, capturedPhrase).apply {
                pending.addAll(afterWake) // replay what was said right after the wake word
            }
            afterWake.clear()
            capturing = false
            echoToStrip = null
            capturedPhrase = ""
        }
        start()
    }

    /** Transcribes the next thing said exactly as the recogniser hears it (no wake word removed). Used to learn how a person says "Hey Jarvis". */
    fun listenRaw(silenceTimeoutMs: Long = 6000, onResult: (String?) -> Unit) {
        val asr = recognizer ?: run { onResult(null); return }
        synchronized(lock) {
            command?.stream?.release()
            command = CommandSession(asr.createStream(""), silenceTimeoutMs, onResult, null, "", raw = true)
            afterWake.clear(); capturing = false; echoToStrip = null; capturedPhrase = ""
        }
        start()
    }

    private val templates = WakeTemplates(File(context.filesDir, "wake_templates.bin")).also { it.load() }
    private val detectUtterance = Utterance()
    private val enrollUtterance = Utterance()
    @Volatile private var enrollCapture: ((FloatArray) -> Unit)? = null

    private fun flatten(chunks: Collection<FloatArray>): FloatArray {
        val list = chunks.toList().takeLast(14)
        val out = FloatArray(list.sumOf { it.size })
        var pos = 0
        for (c in list) { System.arraycopy(c, 0, out, pos, c.size); pos += c.size }
        return out
    }

    /** While a task is running: saying "stop" or "wait" (heard by the transcription check) calls [onStopWord]. */
    @Volatile var interruptListening = false
    var onStopWord: (() -> Unit)? = null

    /** Google's on-device recogniser, used to confirm "Hey Jarvis" in short bursts of speech, also without internet. */
    var googleWake: GoogleWakeCheck? = null
    @Volatile var googleWakeEnabled = false
    @Volatile private var googleWakePending = false
    @Volatile private var googleWakeAudio: FloatArray? = null

    val googleWakeAvailable: Boolean get() = googleWake?.available == true

    /** Sends [audio] to Google's on-device recogniser. [onText] gets the transcript or null. */
    fun googleTranscribe(audio: FloatArray, onText: (String?) -> Unit) {
        val g = googleWake
        if (g == null) onText(null) else g.transcribe(audio, onText)
    }

    /** True once the person has recorded their own wake word ("Teach Jarvis my voice"). */
    val hasTemplates: Boolean get() = templates.isReady

    /** Records the next thing said (one utterance) and hands over its audio. Used to teach Jarvis the person's voice. */
    fun captureUtterance(onUtterance: (FloatArray) -> Unit) {
        enrollUtterance.reset()
        enrollCapture = onUtterance
        start()
    }

    fun cancelCapture() { enrollCapture = null }

    /** Learns the person's voice from [utterances]; false if too few were usable. */
    fun saveTemplates(utterances: List<FloatArray>, append: Boolean = false): Boolean = templates.enroll(utterances, append)

    /** The audio just before the last wake-up by the keyword model or the transcription check, kept until the person's command confirms it was real. */
    @Volatile private var pendingLearn: FloatArray? = null

    /** The wake-up was real (a command followed): add what was heard to the person's voice recordings. Call off the main thread. */
    fun confirmWakeLearning() {
        val audio = pendingLearn ?: return
        pendingLearn = null
        if (templates.learn(audio)) com.jarvis.assistant.util.DiagLog.add("voice", "learned from use: now ${templates.count()} voice recordings")
    }

    fun templateCount(): Int = templates.count()

    fun clearTemplates() = templates.clear()

    /** The wake word phrases this person taught Jarvis, as lists of words. */
    @Volatile var learnedPhrases: List<List<String>> = emptyList()

    fun setLearnedWakePhrases(phrases: Collection<String>) {
        learnedPhrases = phrases.map { words(it) }.filter { it.isNotEmpty() }
    }

    /** Loads the wake word model again (after new phrases were learned). Call [stop] first and [start] in [done]. */
    fun reloadWakeWord(done: (String?) -> Unit) {
        // Never free the keyword model while the microphone thread could still be using it (that would crash the app).
        val t = thread
        if (t != null && t.isAlive && t !== Thread.currentThread()) { done("The microphone is busy; try again in a moment."); return }
        runCatching { spotter?.release() }
        spotter = null
        load(done)
    }

    fun cancelCommand() {
        synchronized(lock) { command?.stream?.release(); command = null; capturing = false; afterWake.clear(); echoToStrip = null; capturedPhrase = "" }
    }

    private class CommandSession(val stream: OnlineStream, val silenceTimeoutMs: Long, val onResult: (String?) -> Unit, val echo: Set<String>?, val wakePhrase: String, val raw: Boolean = false) {
        val pending = ArrayList<FloatArray>()
        var text = ""
        var samples = 0L
        var lastChangeAt = 0L
    }

    private enum class MicExit { STOPPED, NO_PERMISSION, FAILED, BLOCKED, RESTART }

    @Volatile private var micProblemReported = false

    private fun alive(gen: Int) = running && !released && generation == gen

    /** True while the microphone is open in "voice call" mode (echo cancellation on). */
    @Volatile private var openedWithEcho = false

    /** Last time Jarvis was speaking; echo cancellation stays on a little after, so the end of a sentence is not heard as the user. */
    @Volatile private var lastSpeakingAt = 0L

    private fun wantsEchoCancellation(): Boolean {
        if (!echoCancellation) return false
        val now = SystemClock.elapsedRealtime()
        if (speakingWords != null) lastSpeakingAt = now
        return now - lastSpeakingAt < ECHO_HOLD_MS
    }

    private fun isDigitalSilence(pcm: ShortArray, n: Int): Boolean {
        for (i in 0 until n) if (pcm[i].toInt() != 0) return false
        return true
    }

    /**
     * Keeps the microphone open. If Android takes it away (another app, a call, a dead audio object) or silences it, the
     * microphone is reopened with a growing pause, instead of leaving "Hey Jarvis" deaf until the service restarts.
     */
    private fun loop(gen: Int) {
        var failures = 0
        var blocked = 0
        while (alive(gen)) {
            val startedAt = SystemClock.elapsedRealtime()
            val exit = runMic(gen, detectSilence = blocked <= MAX_BLOCKED_RESTARTS)
            if (!alive(gen)) return
            when (exit) {
                MicExit.NO_PERMISSION -> { running = false; return }
                MicExit.STOPPED -> return
                MicExit.RESTART -> Unit // switching microphone mode on purpose: reopen at once, not a failure
                MicExit.FAILED, MicExit.BLOCKED -> {
                    if (SystemClock.elapsedRealtime() - startedAt > 30_000) failures = 0 // it was healthy for a while
                    failures++
                    if (exit == MicExit.BLOCKED) blocked++
                    Log.w(TAG, "microphone restart: $exit (attempt $failures)")
                    if (failures >= 2 || exit == MicExit.BLOCKED) {
                        micProblemReported = true
                        main.post { onMicProblem?.invoke(exit.name.lowercase(), failures) }
                    }
                    var waited = 0L
                    val pause = (500L * failures).coerceAtMost(5000L)
                    while (waited < pause && alive(gen)) { Thread.sleep(100); waited += 100 }
                }
            }
        }
    }

    private fun runMic(gen: Int, detectSilence: Boolean): MicExit {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            Log.w(TAG, "no microphone permission")
            return MicExit.NO_PERMISSION
        }
        var record: AudioRecord? = null
        var wakeStream: OnlineStream? = null
        var wakeAsr: OnlineStream? = null   // transcribes speech while idle, to catch "Jarvis" the keyword model missed
        var asrHang = 0                      // reads left to keep transcribing after the last loud one
        var asrReads = 0                     // length of the current transcription, in reads
        var streamPhrase = ""
        var echoCanceller: AcousticEchoCanceler? = null
        try {
            val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            // The "voice call" source switches on the phone's echo cancellation, so Jarvis's own voice
            // is largely removed from what the microphone hears and the user can talk over it.
            // Idle listening uses the plain recognition source: the "voice call" source runs the phone's call-quality noise
            // suppression and gain control, which flattens quiet or distant speech and makes "Hey Jarvis" much harder to
            // catch. The call source (with echo cancellation) is used only while Jarvis is talking, so the user can interrupt.
            val withEcho = wantsEchoCancellation()
            openedWithEcho = withEcho
            val source = if (withEcho) MediaRecorder.AudioSource.VOICE_COMMUNICATION else MediaRecorder.AudioSource.VOICE_RECOGNITION
            record = AudioRecord(
                source, SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, SAMPLE_RATE / 5 * 2),
            )
            if (withEcho) echoCanceller = runCatching {
                if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(record.audioSessionId)?.apply { enabled = true } else null
            }.getOrNull()
            if (record.state != AudioRecord.STATE_INITIALIZED) return MicExit.FAILED
            record.startRecording()
            val pcm = ShortArray(SAMPLE_RATE / 10) // 100 ms
            var errorReads = 0
            var zeroReads = 0
            var reads = 0
            while (alive(gen)) {
                val n = record.read(pcm, 0, pcm.size)
                if (n < 0) {
                    if (n == AudioRecord.ERROR_DEAD_OBJECT || ++errorReads >= MAX_READ_ERRORS) return MicExit.FAILED
                    Thread.sleep(20)
                    continue
                }
                if (n == 0) continue
                errorReads = 0
                reads++
                if (reads % 10 == 0 && record.recordingState != AudioRecord.RECORDSTATE_RECORDING) return MicExit.FAILED
                // Checked every 0.3 s so the call-mode microphone is ready within a moment of Jarvis starting to speak.
                if (reads % 3 == 0 && wantsEchoCancellation() != openedWithEcho) return MicExit.RESTART
                if (reads == 10 && micProblemReported) {
                    micProblemReported = false
                    main.post { onMicProblem?.invoke("ok", 0) } // a second of real audio: the microphone is back
                }
                if (detectSilence) {
                    // Android hands a blocked app endless exact zeros instead of an error.
                    if (isDigitalSilence(pcm, n)) { if (++zeroReads >= SILENT_READS) return MicExit.BLOCKED } else zeroReads = 0
                }
                if (muted) { level = 0f; continue }
                val samples = FloatArray(n) { pcm[it] / 32768f }
                // The room's noise is learnt only while waiting for the wake word, not from a command or Jarvis's own voice.
                val waiting = speakingWords == null && synchronized(lock) { command == null && !capturing }
                val rawLevel = if (autoGain) micGain.process(samples, learn = waiting) else rms(samples)
                val level = rawLevel * gain
                this.level = (level * 8).coerceAtMost(1f)
                val speechNow = level > maxOf(MIN_SPEECH_LEVEL, noiseFloor * gain * 3)
                if (speechNow) speechSinceWake = true
                enrollCapture?.let { cb ->
                    enrollUtterance.feed(samples, speechNow).ended?.let { audio -> enrollCapture = null; main.post { cb(audio) } }
                }

                val (session, backlog) = synchronized(lock) {
                    val c = command
                    if (c == null && capturing) {
                        if (afterWake.size < 50) afterWake += samples // up to 5 s
                        return@synchronized null to null
                    }
                    c to c?.pending?.toList()?.also { c.pending.clear() }
                }
                if (session != null) {
                    if (!backlog.isNullOrEmpty()) {
                        backlog.forEach { feedCommand(session, it) }
                        // Replayed audio is from the past: the "they've stopped talking" timer starts now.
                        session.lastChangeAt = session.samples
                    }
                    feedCommand(session, samples)
                    continue
                }
                if (capturing) continue
                recent.addLast(samples)
                while (recent.size > 15) recent.removeFirst()
                if (checkBargeIn(samples)) continue
                val kws = spotter
                if (kws != null && wakeEnabled && !(speakingWords != null && speakingSaysName)) {
                    val phrase = customWakePhrase
                    if (phrase != streamPhrase) {
                        wakeStream?.release()
                        wakeStream = null
                        streamPhrase = phrase
                    }
                    val stream = wakeStream ?: kws.createStream(
                        if (phrase.isEmpty()) "" else WakePhrase.keyword(context, phrase)
                    ).also { wakeStream = it }
                    stream.acceptWaveform(samples, SAMPLE_RATE)
                    while (kws.isReady(stream)) {
                        kws.decode(stream)
                        val hit = kws.getResult(stream).keyword
                        if (hit.isNotBlank()) {
                            kws.reset(stream)
                            synchronized(lock) {
                                afterWake.clear()
                                capturedPhrase = if (hit == "CUSTOM") phrase else ""
                                afterWake.addAll(recent) // includes "Jarvis" itself; clean() strips it from the text
                                capturing = recognizer != null
                            }
                            if (templates.isReady) pendingLearn = flatten(recent)
                            recent.clear()
                            speechSinceWake = false
                            main.post { onWake() }
                            break
                        }
                    }
                }

                // Fallback: transcribe speech and look for "Jarvis" in the first few words.
                val asr = recognizer
                val watchStop = interruptListening
                if (asr != null && (watchStop || (asrWakeFallback && wakeEnabled && customWakePhrase.isEmpty())) &&
                    speakingWords == null && !capturing) {
                    if (level > maxOf(MIN_SPEECH_LEVEL, noiseFloor * gain * 3)) asrHang = ASR_WAKE_HANG_READS
                    if (asrHang > 0) {
                        asrHang--
                        var fresh = false
                        val stream = wakeAsr ?: asr.createStream().also { wakeAsr = it; asrReads = 0; fresh = true }
                        // A new transcription starts with the last moment of audio, so the first syllable isn't lost.
                        if (fresh) recent.forEach { stream.acceptWaveform(it, SAMPLE_RATE) } else stream.acceptWaveform(samples, SAMPLE_RATE)
                        asrReads++
                        while (asr.isReady(stream)) asr.decode(stream)
                        val heard = asr.getResult(stream).text
                        if (watchStop && isStopCommand(heard)) {
                            // "stop" / "wait" said while a task is running
                            com.jarvis.assistant.util.DiagLog.add("heard", "stop word during a task: \"$heard\"")
                            stream.release(); wakeAsr = null; asrHang = 0
                            main.post { onStopWord?.invoke() }
                        } else if (heardWakeWord(heard, learnedPhrases)) {
                            Log.i(TAG, "wake word heard by transcription: \"$heard\"")
                            stream.release(); wakeAsr = null; asrHang = 0
                            wakeStream?.release(); wakeStream = null // restart the keyword spotter on fresh audio
                            synchronized(lock) {
                                afterWake.clear()
                                capturedPhrase = ""
                                afterWake.addAll(recent)
                                capturing = true
                            }
                            if (templates.isReady) pendingLearn = flatten(recent)
                            recent.clear()
                            speechSinceWake = false
                            main.post { onWake() }
                        } else if (asrReads > ASR_WAKE_MAX_READS) {
                            stream.release(); wakeAsr = null; asrHang = 0 // long speech with no wake word: start over
                        }
                    } else if (wakeAsr != null) {
                        wakeAsr?.release(); wakeAsr = null
                    }
                } else if (wakeAsr != null) {
                    wakeAsr?.release(); wakeAsr = null; asrHang = 0
                }

                // The person's own wake word: compare each short burst of speech with the recordings they made.
                val googleOn = googleWakeEnabled && googleWake?.available == true
                if ((templates.isReady || googleOn) && wakeEnabled && speakingWords == null && !capturing && enrollCapture == null) {
                    val u = detectUtterance.feed(samples, speechNow)
                    val whole = if (templates.isReady) u.ended?.let { templates.distance(it) } ?: 99.0 else 99.0
                    val start = if (templates.isReady) u.prefix?.let { templates.distance(it) } ?: 99.0 else 99.0
                    val best = minOf(whole, if (start < 99.0) start * templates.threshold / templates.prefixThreshold else 99.0)
                    if (best < 99.0 && best < templates.threshold * 1.6) com.jarvis.assistant.util.DiagLog.add("voice", "wake-word match distance %.2f (needs %.2f)".format(best, templates.threshold))
                    // Not close enough to the recordings: let Google's offline recogniser say what was heard, and wake if it was the name.
                    if (googleOn && u.ended != null && !(templates.isReady && best < templates.threshold)) {
                        val audio = u.ended
                        googleWake?.transcribe(audio) { text ->
                            if (text != null) com.jarvis.assistant.util.DiagLog.add("google-wake", "heard \"$text\"")
                            if (text != null && text.split(" | ").any { heardWakeWord(it, learnedPhrases) }) { googleWakeAudio = audio; googleWakePending = true }
                        }
                    }
                    if (best < templates.threshold && templates.isReady) {
                        synchronized(lock) {
                            afterWake.clear()
                            capturedPhrase = ""
                            afterWake.addAll(recent)
                            capturing = recognizer != null
                        }
                        recent.clear()
                        speechSinceWake = false
                        wakeStream?.release(); wakeStream = null
                        detectUtterance.reset()
                        main.post { onWake() }
                    }
                } else if ((!templates.isReady && !googleOn) || capturing) detectUtterance.reset()

                // Google's offline recogniser confirmed the wake word (see above).
                if (googleWakePending && !capturing && wakeEnabled) {
                    googleWakePending = false
                    synchronized(lock) {
                        afterWake.clear()
                        capturedPhrase = ""
                        afterWake.addAll(recent)
                        capturing = recognizer != null
                    }
                    if (templates.isReady) pendingLearn = googleWakeAudio
                    recent.clear()
                    speechSinceWake = false
                    wakeStream?.release(); wakeStream = null
                    detectUtterance.reset()
                    main.post { onWake() }
                }
            }
        } catch (e: Throwable) {
            Log.e(TAG, "microphone loop failed", e)
            val session = synchronized(lock) { command.also { command = null } }
            session?.let { s -> main.post { s.onResult(null) } }
            return MicExit.FAILED
        } finally {
            runCatching { record?.stop() }
            record?.release()
            echoCanceller?.release()
            wakeStream?.release()
            wakeAsr?.release()
            echoStream?.release(); echoStream = null; echoFor = null
            stopStream?.release(); stopStream = null
        }
        return MicExit.STOPPED
    }

    /**
     * While Jarvis speaks, transcribes what the microphone hears and compares it with what Jarvis is
     * saying. Words Jarvis isn't saying mean the user is talking: their audio is kept for the
     * command and [onBargeIn] fires. Returns true if it fired.
     */
    private fun checkBargeIn(samples: FloatArray): Boolean {
        val spoken = speakingWords
        if (spoken !== echoFor) { // a new utterance (or none): start afresh
            echoStream?.release(); echoStream = null
            stopStream?.release(); stopStream = null
            sinceSpeaking.clear()
            echoFor = spoken
        }
        if (spoken == null) return false
        val asr = recognizer ?: return false
        sinceSpeaking.addLast(samples)
        while (sinceSpeaking.size > 30) sinceSpeaking.removeFirst() // 3 s
        if (!speakingSaysStop && heardStop(samples)) {
            synchronized(echoLog) { echoLog += "stop [keyword]" }
            val callback = onBargeIn
            speakingWords = null
            onBargeIn = null
            if (callback != null) main.post { callback(true) }
            return true
        }
        val stream = echoStream ?: asr.createStream("").also { echoStream = it }
        stream.acceptWaveform(samples, SAMPLE_RATE)
        while (asr.isReady(stream)) asr.decode(stream)
        val heard = asr.getResult(stream).text
        lastEchoHeard = heard
        if (!isBargeIn(heard, spoken)) {
            if (asr.isEndpoint(stream)) {
                if (heard.isNotBlank()) synchronized(echoLog) { echoLog += heard; if (echoLog.size > 20) echoLog.removeAt(0) }
                asr.reset(stream)
            }
            return false
        }
        synchronized(echoLog) { echoLog += "$heard [interrupt]" }
        val callback = onBargeIn
        synchronized(lock) {
            afterWake.clear()
            afterWake.addAll(sinceSpeaking) // what they've said so far (with some of Jarvis's echo, stripped later)
            capturing = true
            echoToStrip = spoken
        }
        speakingWords = null
        onBargeIn = null
        speechSinceWake = true
        if (callback != null) main.post { callback(false) }
        return true
    }

    private fun heardStop(samples: FloatArray): Boolean {
        val kws = spotter ?: return false
        val stream = stopStream ?: kws.createStream(WakeModel.STOP_KEYWORD).also { stopStream = it }
        stream.acceptWaveform(samples, SAMPLE_RATE)
        while (kws.isReady(stream)) {
            kws.decode(stream)
            if (kws.getResult(stream).keyword == "STOP") { kws.reset(stream); return true }
        }
        return false
    }

    private fun feedCommand(session: CommandSession, samples: FloatArray) {
        val asr = recognizer ?: return
        session.stream.acceptWaveform(samples, SAMPLE_RATE)
        while (asr.isReady(session.stream)) asr.decode(session.stream)
        session.samples += samples.size
        val heardText = asr.getResult(session.stream).text
        val text = if (session.raw) heardText.trim().lowercase() else clean(stripEcho(heardText, session.echo), session.wakePhrase)
        if (text != session.text) {
            synchronized(lock) { session.text = text }
            session.lastChangeAt = session.samples
        }
        val ms = { s: Long -> s * 1000 / SAMPLE_RATE }
        val quietFor = ms(session.samples - session.lastChangeAt)
        val done = when {
            text.isEmpty() -> ms(session.samples) >= session.silenceTimeoutMs        // nobody spoke
            asr.isEndpoint(session.stream) -> true                                   // model heard the end
            quietFor >= END_OF_SPEECH_MS -> true                                     // words stopped changing
            earlyAccept?.invoke(text)?.let { quietFor >= it } == true -> true        // a short, complete command
            ms(session.samples) >= MAX_COMMAND_MS -> true
            else -> false
        }
        if (!done) return
        synchronized(lock) { if (command === session) command = null }
        session.stream.release()
        val result = text.ifEmpty { null }
        main.post { session.onResult(result) }
    }

    companion object {
        private const val TAG = "VoiceInput"
        const val SAMPLE_RATE = 16000
        private const val END_OF_SPEECH_MS = 1300L
        private const val MAX_READ_ERRORS = 10
        private const val ASR_WAKE_HANG_READS = 10   // keep transcribing 1 s after the last loud 100 ms read
        private const val ASR_WAKE_MAX_READS = 60    // ...and give up on an utterance after 6 s
        private const val ECHO_HOLD_MS = 1200L
        private const val SILENT_READS = 50          // 5 s of exact zeros = the microphone is blocked
        private const val MAX_BLOCKED_RESTARTS = 2   // after that, assume the phone really outputs digital silence

        /** Words that mean "be quiet" when said over Jarvis. */
        val STOP_WORDS = setOf("stop", "wait", "cancel", "quiet", "enough", "pause", "hold", "shush")

        /** How accents and noisy audio often come out when the speech recogniser hears "Jarvis". */
        private val JARVIS_SOUNDALIKES = setOf("jarvis", "jarvas", "jarvus", "jarves", "jervis", "harvis", "garvis", "charvis",
            "jarvice", "jarviz", "javis", "jarvi", "yarvis", "darvis", "jarvish", "jaarvis", "jarvees", "jarveez", "jarbis", "jarwis", "jarvin")
        private val HEY_WORDS = setOf("hey", "hay", "hi", "ok", "okay", "hello", "he", "hai", "ay", "a")

        /**
         * Whether one of the first few words of [text] is "Jarvis", spelled however the recogniser spelled it. Straight after "Hey"
         * a looser match is accepted (up to two letters off: "Sarvis", "Charvish"), because "Hey" makes a name very likely.
         */
        fun heardWakeWord(text: String, learned: List<List<String>> = emptyList()): Boolean {
            val w = words(text).take(4)
            if (learned.isNotEmpty()) {
                val lw = words(text).take(6)
                val taught = learned.any { ph ->
                    (0..(lw.size - ph.size)).any { st ->
                        st <= 2 && ph.indices.all { k -> lw[st + k] == ph[k] || (ph[k].length >= 4 && editDistance(lw[st + k], ph[k]) <= 1) }
                    }
                }
                if (taught) return true
            }
            fun jarvis(x: String) = x in JARVIS_SOUNDALIKES || (x.length >= 5 && editDistance(x, "jarvis") <= 1)
            return w.indices.any { i ->
                jarvis(w[i]) ||
                    (i + 1 < w.size && jarvis(w[i] + w[i + 1])) || // "jar vis"
                    (i > 0 && w[i - 1] in HEY_WORDS && w[i].length >= 5 && editDistance(w[i], "jarvis") <= 2)
            }
        }

        /** Lower-case words, letters and apostrophes only. */
        fun words(text: String): List<String> =
            text.lowercase().split(Regex("\\s+")).map { w -> w.filter { it.isLetter() || it == '\'' } }.filter { it.isNotEmpty() }

        /**
         * Whether a sentence Jarvis is about to say contains something the "stop" keyword could mistake
         * for "stop" ("top", "stock", "start", "story"…). For those sentences the keyword is switched off.
         */
        fun soundsLikeStop(spoken: String): Boolean {
            val ws = words(spoken)
            return ws.withIndex().any { (i, w) ->
                w.startsWith("st") && w.length >= 3 && w[2] in "aeiouy" ||               // stop, stock, start, story, step
                    w.startsWith("top") ||                                                  // top
                    (i > 0 && ws[i - 1].endsWith("s") && w.startsWith("to") && w.length <= 4) // "its top", "bus too"
            }
        }

        /** Whether [word] is something Jarvis said: the same word, nearly, or part of a longer one. */
        private fun isEcho(word: String, spoken: Set<String>) = spoken.any {
            it == word || (word.length >= 4 && editDistance(word, it) <= 1) || (word.length >= 3 && it.length > word.length && word in it)
        }

        /** Whether [heard] is someone talking over Jarvis, rather than Jarvis hearing itself say [spoken]. */
        fun isBargeIn(heard: String, spoken: Set<String>): Boolean {
            val foreign = words(heard).filter { w -> !isEcho(w, spoken) }
            if (foreign.any { it in STOP_WORDS }) return true
            return foreign.count { it.length >= 2 } >= 3
        }

        /** Drops Jarvis's own words (picked up as echo) from the start of [text]. */
        fun stripEcho(text: String, echo: Set<String>?): String {
            if (echo == null) return text
            val ws = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            var i = 0
            while (i < ws.size && words(ws[i]).firstOrNull()?.let { w -> isEcho(w, echo) } == true) i++
            return ws.drop(i).joinToString(" ")
        }

        /** "Stop", "never mind" and the like: the user wants Jarvis to stop, not to do something. */
        fun isStopCommand(text: String): Boolean {
            val t = words(text).joinToString(" ")
            return t in setOf("stop", "stop it", "stop that", "stop talking", "cancel", "cancel that", "never mind", "nevermind",
                "shut up", "be quiet", "quiet", "enough", "that's enough", "thats enough", "okay stop", "ok stop", "wait", "hold on", "no stop",
                "stop listening", "stop jarvis", "jarvis stop", "that's all", "thats all", "that is all", "goodbye", "bye", "bye jarvis", "good bye", "i'm done", "im done", "go to sleep", "sleep")
        }
        private const val MIN_SPEECH_LEVEL = 0.02f

        private fun rms(x: FloatArray) = MicGain.rms(x)
        private const val MAX_COMMAND_MS = 20_000L

        private val LEADING_YES = Regex("^(?i)yes[,.!?]*\\s+")

        /**
         * Removes the wake word (and anything before it) from the front of a transcript, plus Jarvis's
         * own "Yes?" prompt. The recogniser spells the wake word inconsistently ("Jarvis", "Arvis",
         * "Page Arvis"), so any of the first three words within one letter of "jarvis" counts.
         */
        fun clean(raw: String, wakePhrase: String = ""): String {
            val words = raw.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            var cut = 0
            if (wakePhrase.isNotEmpty()) {
                // The pre-roll can start partway through a long wake phrase.
                val phrase = words(wakePhrase)
                val heard = words.map(::letters)
                cut = (minOf(phrase.size, heard.size) downTo 1)
                    .firstOrNull { heard.take(it) == phrase.takeLast(it) } ?: 0
            } else {
                for (i in 0 until minOf(3, words.size)) {
                    val one = letters(words[i])
                    val two = if (i + 1 < words.size) one + letters(words[i + 1]) else ""
                    when {
                        one.length >= 4 && editDistance(one, "jarvis") <= 1 -> { cut = i + 1; break }
                        two.length >= 5 && editDistance(two, "jarvis") <= 1 -> { cut = i + 2; break } // "jar vis"
                    }
                }
            }
            val rest = words.drop(cut).joinToString(" ").trimStart(',', '.', '!', '?', ' ')
            return LEADING_YES.replace(rest, "").trim().replaceFirstChar { it.uppercase() }
        }

        private fun letters(w: String) = w.lowercase().filter { it.isLetter() }

        fun editDistance(a: String, b: String): Int {
            val d = IntArray(b.length + 1) { it }
            for (i in 1..a.length) {
                var prev = d[0]; d[0] = i
                for (j in 1..b.length) {
                    val tmp = d[j]
                    d[j] = minOf(d[j] + 1, d[j - 1] + 1, prev + if (a[i - 1] == b[j - 1]) 0 else 1)
                    prev = tmp
                }
            }
            return d[b.length]
        }
    }
}

/** Cuts the microphone's audio into bursts of speech: tells when one ends (after 0.3 s of quiet) and when 1.0 s / 1.4 s of one have passed. */
private class Utterance {
    private val chunks = ArrayList<FloatArray>()
    private var total = 0
    private var active = false
    private var quiet = 0
    private var marks = 0
    private var previous: FloatArray? = null

    class Result(val ended: FloatArray?, val prefix: FloatArray?)

    fun reset() { chunks.clear(); total = 0; active = false; quiet = 0; marks = 0; previous = null }

    private fun first(samples: Int): FloatArray {
        val out = FloatArray(minOf(samples, total))
        var pos = 0
        for (c in chunks) {
            val n = minOf(c.size, out.size - pos)
            if (n <= 0) break
            System.arraycopy(c, 0, out, pos, n)
            pos += n
        }
        return out
    }

    fun feed(samples: FloatArray, speech: Boolean): Result {
        var ended: FloatArray? = null
        var prefix: FloatArray? = null
        if (speech) {
            if (!active) {
                active = true; chunks.clear(); total = 0; quiet = 0; marks = 0
                previous?.let { chunks += it; total += it.size } // a little before the first loud moment
            }
            chunks += samples; total += samples.size; quiet = 0
            if (marks == 0 && total >= 17600) { marks = 1; prefix = first(17600) }
            else if (marks == 1 && total >= 24000) { marks = 2; prefix = first(24000) }
            if (total > 16000 * 4) { active = false; chunks.clear(); total = 0 } // a long stretch of talking, not a wake word
        } else if (active) {
            chunks += samples; total += samples.size; quiet++
            if (quiet >= 3) {
                active = false
                val speechLength = total - quiet * samples.size
                if (speechLength in 5600..35200) ended = first(total)
                chunks.clear(); total = 0
            }
        }
        previous = samples
        return Result(ended, prefix)
    }
}
