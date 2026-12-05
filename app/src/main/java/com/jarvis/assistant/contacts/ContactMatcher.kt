package com.jarvis.assistant.contacts

import com.jarvis.assistant.router.AppMatcher

data class PhoneNumber(val number: String, val type: String, val primary: Boolean = false)

data class ContactEntry(val id: Long, val name: String, val numbers: List<PhoneNumber>)

/** [matches] has one entry when the person is clear, several when the name fits more than one contact, none when nobody fits. */
data class ContactMatch(val matches: List<ContactEntry>, val how: String = "") {
    val single: ContactEntry? get() = matches.singleOrNull()
    val ambiguous: Boolean get() = matches.size > 1
}

/** Turns Tamil names ("கார்த்திக்") into rough Roman spellings ("karthik") so they can be compared with contacts saved in English. */
object TamilTranslit {
    private val CONSONANTS = mapOf(
        'க' to "k", 'ங' to "ng", 'ச' to "s", 'ஞ' to "nj", 'ட' to "t", 'ண' to "n", 'த' to "th", 'ந' to "n", 'ப' to "p", 'ம' to "m",
        'ய' to "y", 'ர' to "r", 'ல' to "l", 'வ' to "v", 'ழ' to "zh", 'ள' to "l", 'ற' to "r", 'ன' to "n",
        'ஜ' to "j", 'ஷ' to "sh", 'ஸ' to "s", 'ஹ' to "h",
    )
    private val SIGNS = mapOf(
        'ா' to "aa", 'ி' to "i", 'ீ' to "ee", 'ு' to "u", 'ூ' to "oo", 'ெ' to "e", 'ே' to "e", 'ை' to "ai", 'ொ' to "o", 'ோ' to "o", 'ௌ' to "au",
    )
    private val VOWELS = mapOf(
        'அ' to "a", 'ஆ' to "aa", 'இ' to "i", 'ஈ' to "ee", 'உ' to "u", 'ஊ' to "oo", 'எ' to "e", 'ஏ' to "e", 'ஐ' to "ai", 'ஒ' to "o", 'ஓ' to "o", 'ஔ' to "au",
    )
    private const val PULLI = '்'

    private fun isTamil(c: Char?) = c != null && c in '\u0B80'..'\u0BFF'

    fun hasTamil(s: String) = s.any { isTamil(it) }

    fun toRoman(text: String): String {
        val out = StringBuilder()
        var i = 0
        while (i < text.length) {
            val c = text[i]
            val cons = CONSONANTS[c]
            when {
                cons != null -> {
                    out.append(cons)
                    val next = text.getOrNull(i + 1)
                    if (next == PULLI) i++ // a consonant with no vowel
                    else if (next == null || SIGNS.containsKey(next)) Unit // the vowel sign follows
                    else out.append('a')
                }
                SIGNS.containsKey(c) -> out.append(SIGNS[c])
                VOWELS.containsKey(c) -> out.append(VOWELS[c])
                c == PULLI -> Unit
                else -> out.append(c)
            }
            i++
        }
        return out.toString().lowercase()
    }
}

/** Turns Devanagari names into rough Roman spellings ("राहुल" -> "rahul") so they can be compared with contacts saved in English. */
object Translit {
    private val CONSONANTS = mapOf(
        'क' to "k", 'ख' to "kh", 'ग' to "g", 'घ' to "gh", 'ङ' to "n", 'च' to "ch", 'छ' to "chh", 'ज' to "j", 'झ' to "jh", 'ञ' to "n",
        'ट' to "t", 'ठ' to "th", 'ड' to "d", 'ढ' to "dh", 'ण' to "n", 'त' to "t", 'थ' to "th", 'द' to "d", 'ध' to "dh", 'न' to "n",
        'प' to "p", 'फ' to "f", 'ब' to "b", 'भ' to "bh", 'म' to "m", 'य' to "y", 'र' to "r", 'ल' to "l", 'व' to "v", 'श' to "sh",
        'ष' to "sh", 'स' to "s", 'ह' to "h",
    )
    private val MATRAS = mapOf(
        'ा' to "a", 'ि' to "i", 'ी' to "i", 'ु' to "u", 'ू' to "u", 'े' to "e", 'ै' to "ai", 'ो' to "o", 'ौ' to "au",
        'ृ' to "ri", 'ॅ' to "e", 'ॉ' to "o", 'ं' to "n", 'ँ' to "n", 'ः' to "h",
    )
    private val VOWELS = mapOf(
        'अ' to "a", 'आ' to "a", 'इ' to "i", 'ई' to "i", 'उ' to "u", 'ऊ' to "u", 'ए' to "e", 'ऐ' to "ai", 'ओ' to "o", 'औ' to "au", 'ऋ' to "ri",
    )
    private const val VIRAMA = '्'
    private const val NUKTA = '़'

    fun hasDevanagari(s: String) = s.any { it in '\u0900'..'\u097F' }

    fun toRoman(text: String): String {
        val src = java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFC).replace("$NUKTA", "")
        val out = StringBuilder()
        var i = 0
        while (i < src.length) {
            val c = src[i]
            val cons = CONSONANTS[c]
            when {
                cons != null -> {
                    out.append(cons)
                    val next = src.getOrNull(i + 1)
                    val endOfWord = next == null || !(next in '\u0900'..'\u097F')
                    val followedByMatraOrVirama = next != null && (MATRAS.containsKey(next) || next == VIRAMA)
                    if (next == VIRAMA) i++ // consonant cluster: no vowel
                    else if (!followedByMatraOrVirama && !endOfWord) out.append('a')
                }
                (c == 'ं' || c == 'ँ') && (src.getOrNull(i + 1)?.let { it !in '\u0900'..'\u097F' } ?: true) -> Unit
                MATRAS.containsKey(c) -> out.append(MATRAS[c])
                VOWELS.containsKey(c) -> out.append(VOWELS[c])
                c == VIRAMA -> Unit
                else -> out.append(c)
            }
            i++
        }
        return out.toString().lowercase()
    }
}

/** Finds the contact a spoken name means. Pure logic, unit-tested. Never guesses between two equally good matches. */
object ContactMatcher {
    /** Words people use for family members; each row is one person, so "mom" finds a contact saved as "Mummy". */
    private val KIN = listOf(
        // Not "mama": in Tamil that is a maternal uncle.
        setOf("mom", "mother", "mummy", "maa", "ma", "mum", "ammi", "amma", "ammaa", "mommy", "mammi", "mummi", "mumma", "ammachi"),
        setOf("dad", "father", "papa", "pappa", "daddy", "abbu", "baba", "pa", "appa", "appaa", "appan"),
        setOf("brother", "bhai", "bhaiya", "bro", "bhaijaan", "anna", "annan", "annaa"),
        setOf("sister", "didi", "behen", "bhen", "sis", "baji", "akka", "akkaa"),
        setOf("wife", "biwi", "patni"),
        setOf("husband", "pati"),
        setOf("grandmother", "nani", "dadi", "granny", "grandma"),
        setOf("grandfather", "nana", "dada", "grandpa"),
    )
    private val TITLES = setOf("mr", "mrs", "ms", "dr", "sir", "madam", "ji", "uncle", "aunty", "auntie", "shri", "the")

    fun normalizeName(raw: String): String {
        val roman = when {
            TamilTranslit.hasTamil(raw) -> TamilTranslit.toRoman(raw)
            Translit.hasDevanagari(raw) -> Translit.toRoman(raw)
            else -> raw
        }
        return roman.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
    }

    private fun tokens(s: String) = normalizeName(s).split(' ').filter { it.isNotEmpty() && it !in TITLES }

    /**
     * A spelling-proof key for a name: "Karthik", "Kaarthik" and "Karthick" give the same key, as do "Murugan"/"Muruhan",
     * "Siva"/"Shiva"/"Sivaa", "Bala"/"Pala". Tamil has no voiced/unvoiced difference and English spellings of Tamil names vary a lot,
     * and speech recognisers add their own variations on top.
     */
    fun phoneticKey(word: String): String {
        var s = word.lowercase()
        for ((from, to) in listOf("zh" to "l", "ksh" to "ks", "sh" to "s", "ch" to "s", "th" to "t", "dh" to "t", "kh" to "k", "gh" to "k",
            "bh" to "p", "ph" to "p", "ng" to "n", "aa" to "a", "ee" to "i", "ii" to "i", "oo" to "u", "uu" to "u", "ae" to "e",
            "ai" to "e", "au" to "o", "ay" to "e", "ey" to "e")) s = s.replace(from, to)
        s = s.map { when (it) { 'b' -> 'p'; 'd' -> 't'; 'g' -> 'k'; 'j' -> 's'; 'c' -> 'k'; 'q' -> 'k'; 'w' -> 'v'; 'z' -> 's'; 'x' -> 'k'; 'f' -> 'p'; 'o' -> 'u'; else -> it } }.joinToString("")
        return s.replace(Regex("(.)\\1+"), "$1")
    }

    private fun kinGroup(token: String) = KIN.firstOrNull { token in it }

    fun find(query: String, contacts: List<ContactEntry>): ContactMatch {
        val qTokens = tokens(query)
        if (qTokens.isEmpty() || contacts.isEmpty()) return ContactMatch(emptyList())
        val q = qTokens.joinToString(" ")
        val qc = q.replace(" ", "")
        val rows = contacts.map { it to tokens(it.name) }.filter { it.second.isNotEmpty() }

        fun tier(how: String, test: (List<String>, String) -> Boolean): ContactMatch? {
            val hits = rows.filter { (_, t) -> test(t, t.joinToString(" ")) }.map { it.first }
            return if (hits.isEmpty()) null else ContactMatch(hits.take(5), how)
        }

        tier("exact") { _, full -> full == q || full.replace(" ", "") == qc }?.let { return it }
        // every word the user said is one of the contact's words ("rahul" finds "Rahul Sharma"; "rahul sharma" needs both)
        tier("words") { t, _ -> qTokens.all { w -> w in t } }?.let { return it }
        tier("kin") { t, _ -> qTokens.size == 1 && kinGroup(qTokens[0])?.let { g -> t.any { it in g } } == true }?.let { return it }
        if (qc.length >= 3) tier("prefix") { t, _ -> qTokens.all { w -> t.any { it.startsWith(w) } } }?.let { return it }
        // Same name spelled differently ("Karthik" / "Kaarthik" / "கார்த்திக்"): compare how the names sound.
        if (qc.length >= 3) {
            val qk = qTokens.map(::phoneticKey)
            tier("phonetic") { t, _ ->
                val tk = t.map(::phoneticKey)
                qk.all { w -> tk.any { it == w || (w.length >= 5 && it.length >= 5 && AppMatcher.editDistance(it, w) <= 1) } }
            }?.let { return it }
        }
        if (qc.length >= 4) {
            val maxEdits = if (qc.length >= 6) 2 else 1
            tier("fuzzy") { t, full -> t.any { AppMatcher.editDistance(it, qc) <= maxEdits } || AppMatcher.editDistance(full.replace(" ", ""), qc) <= maxEdits }?.let { return it }
            val qs = AppMatcher.skeleton(qc)
            if (qs.length >= 3) tier("sound") { t, _ -> t.any { AppMatcher.skeleton(it) == qs } }?.let { return it }
        }
        return ContactMatch(emptyList())
    }

    /** Which of the [candidates] the user chose by saying [answer], or null if the answer does not point to exactly one. */
    fun pick(answer: String, candidates: List<ContactEntry>): ContactEntry? {
        val a = tokens(answer)
        if (a.isEmpty()) return null
        val ordinal = mapOf("first" to 0, "pehla" to 0, "pehle" to 0, "1" to 0, "one" to 0, "second" to 1, "doosra" to 1, "dusra" to 1, "2" to 1, "two" to 1, "third" to 2, "teesra" to 2, "3" to 2, "three" to 2)
        a.firstNotNullOfOrNull { ordinal[it] }?.let { idx -> candidates.getOrNull(idx)?.let { return it } }
        val hits = candidates.filter { c -> val t = tokens(c.name); a.any { w -> w in t || t.any { it.startsWith(w) && w.length >= 3 } } }
        if (hits.size == 1) return hits.single()
        val strict = candidates.filter { c -> val t = tokens(c.name); a.all { w -> w in t } }
        return strict.singleOrNull()
    }

    /** The number to call: the one marked primary, else a mobile number, else the first. */
    fun bestNumber(c: ContactEntry): PhoneNumber? =
        c.numbers.firstOrNull { it.primary } ?: c.numbers.firstOrNull { it.type == "mobile" } ?: c.numbers.firstOrNull()

    /** "Rahul Sharma, mobile" for spoken confirmation. */
    fun describe(c: ContactEntry, n: PhoneNumber): String = "${c.name}, ${n.type}"
}
