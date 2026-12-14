package com.jarvis.assistant.voice

import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.jarvis.assistant.util.DiagLog

/**
 * Asks Google's on-device speech recogniser (the one in "Speech Recognition and Synthesis from Google") what a short recording says,
 * with no internet. Jarvis uses it to confirm "Hey Jarvis" far better than its own small recogniser can for strong accents. The
 * recording is handed over as audio, so the microphone is not used and nothing beeps. Needs Android 13 or newer and Google's offline
 * English speech pack. Call [transcribe] from any thread; the answer comes on the main thread.
 */
class GoogleWakeCheck(private val context: Context) {
    private val main = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    @Volatile private var busy = false
    @Volatile private var failures = 0

    /** Whether this phone can do it (and it has not failed too often). */
    val available: Boolean
        get() = Build.VERSION.SDK_INT >= 33 && failures < 3 && runCatching { SpeechRecognizer.isOnDeviceRecognitionAvailable(context) }.getOrDefault(false)

    fun resetFailures() { failures = 0 }

    /** [audio] is 16 kHz mono. [onText] gets the best transcript (lower case), or null if nothing came back. */
    fun transcribe(audio: FloatArray, onText: (String?) -> Unit) {
        if (!available || busy) { main.post { onText(null) }; return }
        busy = true
        main.post {
            var finished = false
            fun finish(text: String?, failed: Boolean) {
                if (finished) return
                finished = true
                busy = false
                if (failed) failures++ else failures = 0
                onText(text)
            }
            val timeout = Runnable { runCatching { recognizer?.cancel() }; DiagLog.add("google-wake", "no answer in time"); finish(null, true) }
            try {
                val r = recognizer ?: SpeechRecognizer.createOnDeviceSpeechRecognizer(context).also { recognizer = it }
                val pipe = ParcelFileDescriptor.createPipe()
                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
                    .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
                    .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, pipe[0])
                    .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                    .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                    .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, 16000)
                r.setRecognitionListener(object : RecognitionListener {
                    override fun onResults(results: Bundle?) {
                        main.removeCallbacks(timeout)
                        val list = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                        finish(list.joinToString(" | ").lowercase().ifBlank { null }, false)
                    }
                    override fun onError(error: Int) {
                        main.removeCallbacks(timeout)
                        // "no match" and "speech timeout" just mean nothing intelligible; the rest mean it can't do this on this phone.
                        val harmless = error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
                        if (!harmless) DiagLog.add("google-wake", "recogniser error $error")
                        finish(null, !harmless)
                    }
                    override fun onReadyForSpeech(params: Bundle?) = Unit
                    override fun onBeginningOfSpeech() = Unit
                    override fun onRmsChanged(rmsdB: Float) = Unit
                    override fun onBufferReceived(buffer: ByteArray?) = Unit
                    override fun onEndOfSpeech() = Unit
                    override fun onPartialResults(partialResults: Bundle?) = Unit
                    override fun onEvent(eventType: Int, params: Bundle?) = Unit
                })
                r.startListening(intent)
                runCatching { pipe[0].close() } // the recogniser has its own copy
                main.postDelayed(timeout, 6000)
                Thread {
                    runCatching {
                        ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).use { out ->
                            val bytes = ByteArray(audio.size * 2)
                            for (i in audio.indices) {
                                val v = (audio[i] * 32767f).toInt().coerceIn(-32768, 32767)
                                bytes[2 * i] = (v and 0xFF).toByte(); bytes[2 * i + 1] = ((v shr 8) and 0xFF).toByte()
                            }
                            out.write(bytes)
                        }
                    }
                }.start()
            } catch (e: Exception) {
                DiagLog.add("google-wake", "could not start: ${e.javaClass.simpleName}")
                finish(null, true)
            }
        }
    }

    fun release() { main.post { runCatching { recognizer?.destroy() }; recognizer = null } }
}
