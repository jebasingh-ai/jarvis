package com.jarvis.assistant.voice

import android.content.Context
import java.util.Locale

/** English unigram pieces and scores extracted from the pinned GigaSpeech keyword model's bpe.model. */
object WakePhrase {
    const val DEFAULT = "Hey Jarvis"
    private val valid = Regex("[A-Za-z]+(?: [A-Za-z]+)*")

    fun normalize(text: String) = text.trim().replace(Regex("\\s+"), " ")
    fun isValid(text: String) = text.length in 1..40 && valid.matches(text)

    /** Spellings of "Jarvis" as people with different accents say it (Indian English: "Jarvish", "Jaarvis", "Jarveez"...). */
    private val BARE_VARIANTS = listOf("JARVIS", "JARVISH", "JAARVIS", "JERVIS", "JARVEES", "JARVIZ", "JARVES", "JAARVIZ", "JARVAS", "JARVUS", "JAVIS", "JARVIN", "JARVEY", "JARVI")
    /** Only accepted straight after "Hey", because on their own they sound too much like ordinary words. */
    private val HEY_ONLY_VARIANTS = listOf("JARBIS", "JARWIS", "CHARVIS", "YARVIS", "JARVICE", "JARVEEZ", "JARBEES", "JARVEZ", "GARVIS", "DARVIS", "SARVIS", "JORVIS", "JURVIS", "ZARVIS", "HARVIS")
    private val HEY_WORDS = listOf("HEY", "HAY", "HI")

    /**
     * Extra keyword lines for the wake-word model: every variant above, alone and after "Hey". These make the default wake word
     * work for accents the single standard pronunciation misses, the same trick as typing a custom phonetic spelling.
     */
    fun accentVariantLines(context: Context, boost: Float = 3.0f, heyThreshold: Float = 0.05f, bareThreshold: Float = 0.08f): String {
        val lines = LinkedHashSet<String>()
        fun add(phrase: String, threshold: Float, tag: String) {
            val pieces = runCatching { tokens(context, phrase) }.getOrNull() ?: return
            lines += "$pieces :$boost #$threshold @$tag"
        }
        for (v in BARE_VARIANTS) {
            add(v, bareThreshold, "JARVIS")
            for (h in HEY_WORDS) add("$h $v", heyThreshold, "HEY_JARVIS")
        }
        for (v in HEY_ONLY_VARIANTS) for (h in HEY_WORDS) add("$h $v", heyThreshold, "HEY_JARVIS")
        return lines.joinToString("\n") + "\n"
    }

    /** Keyword lines for the phrases this person taught Jarvis ("Teach Jarvis my voice"): their own way of saying it. */
    fun learnedLines(context: Context, phrases: Collection<String>): String {
        val lines = LinkedHashSet<String>()
        for (p in phrases) {
            val phrase = p.uppercase().trim()
            if (!isValid(phrase)) continue
            val pieces = runCatching { tokens(context, phrase) }.getOrNull() ?: continue
            lines += "$pieces :3.5 #0.03 @HEY_JARVIS"
        }
        return lines.joinToString("\n") + "\n"
    }

    /** The model's pieces for [phrase], space separated (for example "▁HE Y ▁JA R VI S"). */
    fun tokens(context: Context, phrase: String): String {
        require(isValid(phrase))
        val scores = context.assets.open("wake-pieces.txt").bufferedReader().useLines { lines ->
            lines.associate { it.substringBefore(' ') to it.substringAfter(' ').toFloat() }
        }
        val pieces = phrase.uppercase(Locale.ROOT).split(' ').flatMap { word ->
            val input = "▁$word"
            val best = FloatArray(input.length + 1) { Float.NEGATIVE_INFINITY }
            val previous = IntArray(input.length + 1)
            best[0] = 0f
            for (end in 1..input.length) {
                for (start in 0 until end) {
                    val score = scores[input.substring(start, end)] ?: continue
                    if (best[start] + score > best[end]) {
                        best[end] = best[start] + score
                        previous[end] = start
                    }
                }
            }
            check(best.last().isFinite())
            val tokens = mutableListOf<String>()
            var end = input.length
            while (end > 0) {
                val start = previous[end]
                tokens += input.substring(start, end)
                end = start
            }
            tokens.asReversed()
        }
        return pieces.joinToString(" ")
    }

    /** Highest-scoring segmentation, as used by the model's SentencePiece unigram tokenizer. */
    fun keyword(context: Context, phrase: String): String = tokens(context, phrase) + " :2.0 #0.1 @CUSTOM"
}
