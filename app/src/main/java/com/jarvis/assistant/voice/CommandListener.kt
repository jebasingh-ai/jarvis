package com.jarvis.assistant.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.jarvis.assistant.router.AlternativePicker
import com.jarvis.assistant.router.FastCommandRouter
import com.jarvis.assistant.router.MemoryIntentParser
import com.jarvis.assistant.tasks.TaskControl

/** One-shot transcription of what the user says after the wake word. Must be used on the main thread. */
class CommandListener(private val context: Context) {
    private var recognizer: SpeechRecognizer? = null

    fun listen(onResult: (String?) -> Unit) = listen(null, onResult)

    /**
     * [language] is a BCP-47 tag such as "hi-IN". Google's Hindi recognizer also understands Hinglish (English words
     * inside Hindi sentences) and may answer in Devanagari or Roman letters; the command router accepts both.
     */
    fun listen(language: String?, onResult: (String?) -> Unit) = listen(language, emptyList(), onResult)

    /**
     * [hints] are words the person is likely to say (app names, "Jarvis"). Android 13+ uses them to prefer those words, which
     * fixes most "open <app>" mix-ups with accents.
     */
    fun listen(language: String?, hints: List<String>, onResult: (String?) -> Unit) = listen(language, hints, null, null, onResult)

    /**
     * Same, and also reports the words as they are being said ([onPartial], the live caption) and how loud the voice is ([onLevel], 0 to 1).
     */
    /** Use Google's recogniser that runs on the phone itself (no internet), when the phone has it. */
    @Volatile var onDevice = false

    fun listen(language: String?, hints: List<String>, onPartial: ((String) -> Unit)?, onLevel: ((Float) -> Unit)?, onResult: (String?) -> Unit) {
        cancel()
        val useOnDevice = onDevice && android.os.Build.VERSION.SDK_INT >= 33 && !onDeviceFailed &&
            runCatching { SpeechRecognizer.isOnDeviceRecognitionAvailable(context) }.getOrDefault(false)
        if (!useOnDevice && !SpeechRecognizer.isRecognitionAvailable(context)) { onResult(null); return }
        val r = if (useOnDevice) SpeechRecognizer.createOnDeviceSpeechRecognizer(context) else SpeechRecognizer.createSpeechRecognizer(context)
        recognizer = r
        var delivered = false
        fun deliver(text: String?) {
            if (delivered) return
            delivered = true
            r.destroy()
            if (recognizer === r) recognizer = null
            onResult(text)
        }
        r.setRecognitionListener(object : RecognitionListener {
            override fun onResults(results: Bundle?) {
                // Google returns several guesses. Take the first one Jarvis can act on, not just the first one.
                val alternatives = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                deliver(
                    AlternativePicker.pick(alternatives) { text ->
                        FastCommandRouter.parse(text) != null || MemoryIntentParser.parse(text) != null || TaskControl.parse(text) != null
                    },
                )
            }
            override fun onError(error: Int) {
                // The offline speech pack for this language isn't on the phone: stop trying the on-device recogniser.
                if (useOnDevice && (error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED || error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE)) {
                    onDeviceFailed = true
                    com.jarvis.assistant.util.DiagLog.add("speech", "Google's offline speech pack is missing for this language (error $error)")
                }
                deliver(null)
            }
            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) { onLevel?.invoke(((rmsdB + 2f) / 12f).coerceIn(0f, 1f)) }
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onPartialResults(partialResults: Bundle?) {
                val text = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                if (!text.isNullOrBlank()) onPartial?.invoke(text)
            }
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1300L)
        if (language != null) {
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, language)
        }
        if (hints.isNotEmpty() && android.os.Build.VERSION.SDK_INT >= 33) {
            intent.putStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS, ArrayList(hints.take(100)))
        }
        r.startListening(intent)
    }

    fun cancel() {
        recognizer?.destroy()
        recognizer = null
    }

    companion object {
        /** Set when the on-device recogniser said its language pack is missing, so it is not tried again. */
        @Volatile var onDeviceFailed = false
    }
}
