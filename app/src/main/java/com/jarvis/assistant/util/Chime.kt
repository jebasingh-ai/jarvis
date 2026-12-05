package com.jarvis.assistant.util

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import kotlin.math.PI
import kotlin.math.sin

/** The short two-note rising tone that says "I'm listening". Made in code, so it needs no sound file. */
object Chime {
    private const val RATE = 22050

    private val samples: ShortArray by lazy {
        fun tone(freq: Double, ms: Int): ShortArray {
            val n = RATE * ms / 1000
            return ShortArray(n) { i ->
                val fade = minOf(1.0, i / (RATE * 0.008), (n - i) / (RATE * 0.03)) // no clicks at the start and end
                (sin(2 * PI * freq * i / RATE) * fade * 0.45 * Short.MAX_VALUE).toInt().toShort()
            }
        }
        tone(784.0, 85) + tone(1175.0, 120)
    }

    /** Length of the chime, so the microphone can wait for it to finish. */
    const val DURATION_MS = 230L

    fun play(context: Context) {
        runCatching {
            val data = samples
            val track = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(data.size * 2)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
            track.write(data, 0, data.size)
            track.play()
            Handler(Looper.getMainLooper()).postDelayed({ runCatching { track.stop(); track.release() } }, DURATION_MS + 150)
        }
    }
}
