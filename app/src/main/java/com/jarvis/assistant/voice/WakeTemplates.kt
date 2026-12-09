package com.jarvis.assistant.voice

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * "Teach Jarvis my voice". The person's own recordings of the wake word are turned into small sound fingerprints (a few numbers for every
 * 10 ms), and anything said later is compared with them by dynamic time warping, which tolerates saying it faster or slower. It
 * works for any accent or pronunciation, because it compares sounds with the person's own sounds, not with a dictionary.
 */
class WakeTemplates(private val file: File) {
    @Volatile private var templates: List<Array<FloatArray>> = emptyList()
    /** A short utterance this close to a template counts as the wake word. */
    @Volatile var threshold = 0.0
        private set
    /** The beginning of a longer sentence ("Hey Jarvis, open the camera") is allowed to be a little further away. */
    @Volatile var prefixThreshold = 0.0
        private set

    val isReady: Boolean get() = templates.size >= 3

    fun count() = templates.size

    // ---- learning ----

    /**
     * Learns from the recorded [utterances] (16 kHz audio). With [append] the new recordings are added to the ones already known, so the
     * person can keep teaching it. Returns false if too few were usable.
     */
    fun enroll(utterances: List<FloatArray>, append: Boolean = false): Boolean {
        val features = utterances.mapNotNull { extract(it) }
        if (features.size < 3 && !(append && templates.size + features.size >= 3)) return false
        templates = if (append) (templates + features).takeLast(MAX_TEMPLATES) else features
        retune()
        save()
        return true
    }

    /**
     * Sets how strict the match is from how alike the person's own recordings are to each other: for each recording, how close is the
     * nearest other one? The usual spread of that sets the limit, so someone who says it very evenly gets a tighter match.
     */
    private fun retune() {
        val t = templates
        val nearest = t.indices.map { i -> t.indices.filter { it != i }.minOf { j -> dtw(t[i], t[j]) } }.sorted()
        val typical = nearest[(nearest.size * 0.9).toInt().coerceAtMost(nearest.size - 1)]
        threshold = (typical * 1.6).coerceIn(0.55, 1.1)
        prefixThreshold = min(1.45, threshold * 1.9)
    }

    /**
     * Adds [audio] heard when Jarvis was woken by another detector and then given a command, so the more it is used the better it knows
     * the voice. Only kept if it sounds like what is already known (so a false wake-up can't spoil it). True if it was added.
     */
    fun learn(audio: FloatArray): Boolean {
        if (!isReady) return false
        val f = extract(audio) ?: return false
        val closest = templates.minOf { dtw(f, it) }
        if (closest > prefixThreshold || closest < 0.05) return false
        templates = (templates + listOf(f)).takeLast(MAX_TEMPLATES)
        retune()
        save()
        return true
    }

    fun clear() {
        templates = emptyList()
        file.delete()
    }

    // ---- matching ----

    /** Distance from [samples] to the nearest template (smaller = more alike); a large number if nothing can be compared. */
    fun distance(samples: FloatArray): Double {
        val t = templates
        if (t.isEmpty()) return 99.0
        val f = extract(samples) ?: return 99.0
        return t.minOf { dtw(f, it) }
    }

    // ---- storage ----

    fun load() {
        runCatching {
            if (!file.isFile) return
            DataInputStream(file.inputStream().buffered()).use { s ->
                if (s.readInt() != 0x4A565431) return
                threshold = s.readDouble()
                prefixThreshold = s.readDouble()
                templates = List(s.readInt()) { Array(s.readInt()) { FloatArray(DIMS) { s.readFloat() } } }
            }
        }.onFailure { templates = emptyList() }
    }

    private fun save() {
        runCatching {
            DataOutputStream(file.outputStream().buffered()).use { s ->
                s.writeInt(0x4A565431)
                s.writeDouble(threshold)
                s.writeDouble(prefixThreshold)
                s.writeInt(templates.size)
                templates.forEach { t -> s.writeInt(t.size); t.forEach { frame -> frame.forEach { s.writeFloat(it) } } }
            }
        }
    }

    companion object {
        const val SAMPLE_RATE = 16000
        const val MAX_TEMPLATES = 60
        private const val FRAME = 400
        private const val HOP = 160
        private const val FFT = 512
        private const val MELS = 32
        const val DIMS = 13

        private val window = DoubleArray(FRAME) { 0.5 - 0.5 * cos(2 * PI * it / (FRAME - 1)) }
        private val dct = Array(DIMS) { i -> DoubleArray(MELS) { k -> cos(PI * (i + 1) * (k + 0.5) / MELS) } }
        private val mel: Array<DoubleArray> = run {
            fun hz2mel(h: Double) = 2595 * log10(1 + h / 700)
            fun mel2hz(m: Double) = 700 * (Math.pow(10.0, m / 2595) - 1)
            val lo = hz2mel(80.0)
            val hi = hz2mel(7600.0)
            val bins = IntArray(MELS + 2) { floor((FFT + 1) * mel2hz(lo + (hi - lo) * it / (MELS + 1)) / SAMPLE_RATE).toInt() }
            Array(MELS) { m ->
                val fb = DoubleArray(FFT / 2 + 1)
                val l = bins[m]; val c = bins[m + 1]; val r = bins[m + 2]
                for (k in l until c) fb[k] = (k - l).toDouble() / max(1, c - l)
                for (k in c until r) fb[k] = (r - k).toDouble() / max(1, r - c)
                fb
            }
        }

        /** In-place radix-2 FFT. */
        private fun fft(re: DoubleArray, im: DoubleArray) {
            val n = re.size
            var j = 0
            for (i in 1 until n) {
                var bit = n shr 1
                while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
                j = j xor bit
                if (i < j) { val tr = re[i]; re[i] = re[j]; re[j] = tr; val ti = im[i]; im[i] = im[j]; im[j] = ti }
            }
            var len = 2
            while (len <= n) {
                val ang = -2 * PI / len
                val wr = cos(ang); val wi = kotlin.math.sin(ang)
                var i = 0
                while (i < n) {
                    var cr = 1.0; var ci = 0.0
                    for (k in 0 until len / 2) {
                        val ur = re[i + k]; val ui = im[i + k]
                        val vr = re[i + k + len / 2] * cr - im[i + k + len / 2] * ci
                        val vi = re[i + k + len / 2] * ci + im[i + k + len / 2] * cr
                        re[i + k] = ur + vr; im[i + k] = ui + vi
                        re[i + k + len / 2] = ur - vr; im[i + k + len / 2] = ui - vi
                        val nr = cr * wr - ci * wi; ci = cr * wi + ci * wr; cr = nr
                    }
                    i += len
                }
                len = len shl 1
            }
        }

        /** The sound fingerprint of [audio]: 13 numbers per 10 ms, for the loud part only, with the voice's overall tone removed. Null if too short. */
        fun extract(audio: FloatArray): Array<FloatArray>? {
            if (audio.size < FRAME) return null
            var a = DoubleArray(audio.size) { if (it == 0) audio[0].toDouble() else audio[it] - 0.97 * audio[it - 1] }
            if (a.size < FRAME + HOP) a = a.copyOf(FRAME + HOP)
            val n = 1 + (a.size - FRAME) / HOP
            val power = Array(n) { DoubleArray(FFT / 2 + 1) }
            val re = DoubleArray(FFT)
            val im = DoubleArray(FFT)
            for (f in 0 until n) {
                java.util.Arrays.fill(re, 0.0); java.util.Arrays.fill(im, 0.0)
                for (i in 0 until FRAME) re[i] = a[f * HOP + i] * window[i]
                fft(re, im)
                for (k in 0..FFT / 2) power[f][k] = re[k] * re[k] + im[k] * im[k]
            }
            val energy = DoubleArray(n) { power[it].sum() }
            val peak = energy.max()
            if (peak <= 1e-9) return null
            val loud = energy.indices.filter { energy[it] > 0.12 * peak }
            val start = max(0, loud.first() - 3)
            val end = min(n, loud.last() + 4)
            if (end - start < 12) return null // shorter than about 0.15 s
            val cep = Array(end - start) { fi ->
                val logMel = DoubleArray(MELS) { m -> ln(mel[m].indices.sumOf { k -> mel[m][k] * power[start + fi][k] } + 1e-9) }
                DoubleArray(DIMS) { d -> (0 until MELS).sumOf { k -> dct[d][k] * logMel[k] } }
            }
            // remove each dimension's average and scale (the speaker's tone and the microphone)
            for (d in 0 until DIMS) {
                val mean = cep.sumOf { it[d] } / cep.size
                val sd = sqrt(cep.sumOf { (it[d] - mean) * (it[d] - mean) } / cep.size)
                for (row in cep) row[d] = (row[d] - mean) / (sd + 1e-6)
            }
            return Array(cep.size) { r -> FloatArray(DIMS) { cep[r][it].toFloat() } }
        }

        /** Dynamic time warping distance between two fingerprints, per frame. */
        fun dtw(x: Array<FloatArray>, y: Array<FloatArray>): Double {
            val n = x.size
            val m = y.size
            val band = max((0.4 * max(n, m)).toInt(), abs(n - m))
            val inf = 1e18
            var prev = DoubleArray(m + 1) { inf }
            prev[0] = 0.0
            for (i in 1..n) {
                val cur = DoubleArray(m + 1) { inf }
                for (j in max(1, i - band)..min(m, i + band)) {
                    var s = 0.0
                    for (d in 0 until DIMS) { val diff = (x[i - 1][d] - y[j - 1][d]).toDouble(); s += diff * diff }
                    cur[j] = sqrt(s) + min(prev[j], min(cur[j - 1], prev[j - 1]))
                }
                prev = cur
            }
            return prev[m] / (n + m)
        }
    }
}
