package com.martin.ruby.voice

import java.util.Locale

/**
 * Spanish for Kokoro's Spanish voices (ef_dora, em_alex, em_santa): turns Spanish text into the
 * sounds Kokoro was trained on for Spanish (espeak-ng's Spanish symbols), so Spanish words sound
 * Spanish rather than read with English sounds.
 *
 * Spanish spelling says how a word sounds almost exactly, so this is rules, not a dictionary:
 *  - letters to sounds, with the soft b, d, g between vowels ("dedo" deðo, "agua" aɣwa), the
 *    tapped and trilled r ("pero" peɾo, "perro" pero), c and z as s, ll and y as ʝ (as in
 *    most of Latin America), silent h, j and soft g as x;
 *  - i and u next to another vowel glide ("bueno" bweno, "seis" seis);
 *  - stress where the accent mark says, or by Spanish's rule: on the second-to-last syllable
 *    of words ending in a vowel, n or s, otherwise on the last ("ciudad"), and none on short
 *    words like "el", "de", "que".
 *
 * Numbers, times and a few symbols become Spanish words first ([normalize]). Ruby uses this only
 * for a Spanish voice reading text that [looksSpanish]; English text in a Spanish voice still uses
 * the English dictionary, so it sounds like English with a Spanish accent. Kept free of Android,
 * for tests.
 */
object KokoroSpanish {

    /** Words (any letters), or one other character. */
    private val TOKEN = Regex("\\p{L}+|[^\\s\\p{L}]")

    private val PAUSES = mapOf(
        "." to ".", "," to ",", "!" to "!", "?" to "?", ";" to ";", ":" to ":", "…" to "…",
        "—" to "—", "–" to ",", "(" to ",", ")" to ",", "[" to ",", "]" to ",",
    )

    /** Short words Spanish says without stress. */
    private val UNSTRESSED = setOf(
        "el", "la", "lo", "los", "las", "le", "les", "un", "de", "del", "al", "a", "en", "y", "o", "u", "e",
        "que", "se", "me", "te", "nos", "os", "mi", "mis", "tu", "tus", "su", "sus", "por", "con", "sin",
        "si", "ni", "mas",
    )

    // Which language is this?

    private val SPANISH_WORDS = setOf(
        "el", "la", "los", "las", "de", "del", "que", "y", "en", "un", "una", "es", "son", "está", "están",
        "estoy", "por", "con", "para", "se", "lo", "como", "pero", "su", "sus", "al", "muy", "más", "mi", "tu",
        "yo", "hola", "gracias", "sí", "también", "hoy", "mañana", "bien", "buenos", "buenas", "días", "tiene",
        "hay", "este", "esta", "eso", "qué", "cómo", "dónde", "cuándo", "puedo", "quiero", "tengo", "usted",
        "soy", "eres", "nada", "algo", "ahora", "aquí", "porque", "cuando", "donde", "todo", "tiempo", "hace",
    )
    private val ENGLISH_WORDS = setOf(
        "the", "and", "of", "to", "is", "are", "you", "it", "that", "in", "for", "with", "this", "was", "be",
        "have", "i", "what", "my", "your", "on", "at", "do", "can", "will", "it's", "i'm", "an", "from", "or",
        "but", "not", "they", "we", "he", "she", "has", "had", "would", "there", "about", "today", "how",
    )

    /**
     * Whether [text] is Spanish rather than English: more Spanish words than English ones, with
     * ¿, ¡, ñ and accented vowels counting towards Spanish. A Spanish name or two in English text
     * ("jalapeño") isn't enough.
     */
    fun looksSpanish(text: String): Boolean {
        val words = Regex("[\\p{L}']+").findAll(text.lowercase(Locale.ROOT)).map { it.value }.toList()
        if (words.isEmpty()) return false
        var score = words.count { it in SPANISH_WORDS } - words.count { it in ENGLISH_WORDS }
        if (text.any { it == '¿' || it == '¡' }) score += 2
        score += minOf(2, words.count { w -> w.any { it in "ñáéíóú" } })
        return score >= 2 || (words.size <= 3 && score >= 1)
    }

    // Numbers and symbols as Spanish words

    /** Numbers, times, percentages and a few symbols as Spanish words, ready for [phonemes]. */
    fun normalize(text: String): String {
        var t = text
        // 7:05 -> "siete y cinco", 7:00 -> "siete en punto"
        t = Regex("\\b(\\d{1,2}):(\\d{2})\\b").replace(t) { m ->
            val h = m.groupValues[1].toLong()
            val min = m.groupValues[2].toLong()
            if (min == 0L) "${number(h)} en punto" else "${number(h)} y ${number(min)}"
        }
        t = Regex("(\\d+)\\s*%").replace(t) { "${it.groupValues[1]} por ciento" }
        t = Regex("\\$\\s*(\\d+)").replace(t) { "${it.groupValues[1]} dólares" }
        t = Regex("(\\d+)\\s*€").replace(t) { "${it.groupValues[1]} euros" }
        t = t.replace("&", " y ").replace("+", " más ").replace("°", " grados")
        // 3,5 or 3.5 -> "tres coma cinco"; 1.000 or 1,000 (thousands) -> "mil"
        t = Regex("\\b(\\d{1,3})([.,]\\d{3})+\\b").replace(t) { it.value.replace(".", "").replace(",", "") }
        t = Regex("\\b(\\d+)[.,](\\d+)\\b").replace(t) { "${it.groupValues[1]} coma ${it.groupValues[2]}" }
        t = Regex("\\d+").replace(t) { m -> m.value.toLongOrNull()?.let(::number) ?: m.value.map { number(it.digitToInt().toLong()) }.joinToString(" ") }
        return t
    }

    private val UNITS = listOf(
        "cero", "uno", "dos", "tres", "cuatro", "cinco", "seis", "siete", "ocho", "nueve", "diez", "once", "doce",
        "trece", "catorce", "quince", "dieciséis", "diecisiete", "dieciocho", "diecinueve", "veinte", "veintiuno",
        "veintidós", "veintitrés", "veinticuatro", "veinticinco", "veintiséis", "veintisiete", "veintiocho", "veintinueve",
    )
    private val TENS = mapOf(3 to "treinta", 4 to "cuarenta", 5 to "cincuenta", 6 to "sesenta", 7 to "setenta", 8 to "ochenta", 9 to "noventa")
    private val HUNDREDS = listOf(
        "", "ciento", "doscientos", "trescientos", "cuatrocientos", "quinientos", "seiscientos", "setecientos",
        "ochocientos", "novecientos",
    )

    /** [n] in Spanish words: 21 "veintiuno", 100 "cien", 1,500 "mil quinientos", 2,000,000 "dos millones". */
    fun number(n: Long): String = when {
        n < 0 -> "menos " + number(-n)
        n < 30 -> UNITS[n.toInt()]
        n < 100 -> TENS.getValue((n / 10).toInt()) + if (n % 10 != 0L) " y " + UNITS[(n % 10).toInt()] else ""
        n == 100L -> "cien"
        n < 1_000 -> HUNDREDS[(n / 100).toInt()] + if (n % 100 != 0L) " " + number(n % 100) else ""
        n < 1_000_000 -> (if (n / 1_000 == 1L) "mil" else number(n / 1_000).replace(Regex("uno$"), "un") + " mil") +
            if (n % 1_000 != 0L) " " + number(n % 1_000) else ""
        n < 1_000_000_000_000 -> (if (n / 1_000_000 == 1L) "un millón" else number(n / 1_000_000).replace(Regex("uno$"), "un") + " millones") +
            if (n % 1_000_000 != 0L) " " + number(n % 1_000_000) else ""
        else -> n.toString().map { UNITS[it.digitToInt()] }.joinToString(" ")
    }

    // Letters to sounds

    /** The sounds for [text] (already through [normalize]): words separated by spaces, with Kokoro's pause marks. */
    fun phonemes(text: String): String {
        val out = StringBuilder()
        var prev: Char? = null // the last sound, for the soft b, d and g; null at the start or after a pause
        for (m in TOKEN.findAll(text)) {
            val token = m.value
            if (token[0].isLetter()) {
                val sounds = word(token, prev)
                if (sounds.isEmpty()) continue
                if (out.isNotEmpty() && out.last() !in "([") out.append(' ')
                out.append(sounds)
                prev = sounds.last()
            } else {
                val mark = PAUSES[token] ?: continue
                if (out.isEmpty() || out.last().toString() in PAUSES.values) continue
                out.append(mark)
                prev = null
            }
        }
        return out.toString()
    }

    private class Seg(val sound: String, val vowel: Boolean = false, val strong: Boolean = false, val accented: Boolean = false)

    private fun isFront(c: Char?) = c != null && c in "eéiíy"

    private fun isVowelLetter(c: Char?) = c != null && c in "aeiouáéíóúü"

    /** One word's sounds. [before] is the last sound of the word before, if no pause came between. */
    fun word(token: String, before: Char? = null): String {
        val w = token.lowercase(Locale.ROOT)
        val segs = mutableListOf<Seg>()
        fun last(): Char? = segs.lastOrNull { it.sound.isNotEmpty() }?.sound?.last() ?: before
        fun softAfterPause(stop: String, soft: String, hardAfter: String): String {
            val p = last()
            return if (p == null || p in hardAfter) stop else soft
        }
        var i = 0
        while (i < w.length) {
            val c = w[i]
            val next = w.getOrNull(i + 1)
            when (c) {
                'a', 'e', 'o' -> segs += Seg(c.toString(), vowel = true, strong = true)
                'á' -> segs += Seg("a", vowel = true, strong = true, accented = true)
                'é' -> segs += Seg("e", vowel = true, strong = true, accented = true)
                'ó' -> segs += Seg("o", vowel = true, strong = true, accented = true)
                'i' -> segs += Seg("i", vowel = true)
                'u', 'ü' -> segs += Seg("u", vowel = true)
                'í' -> segs += Seg("i", vowel = true, strong = true, accented = true)
                'ú' -> segs += Seg("u", vowel = true, strong = true, accented = true)
                'y' -> segs += if (isVowelLetter(next)) Seg("ʝ") else Seg("i", vowel = true)
                'b', 'v' -> segs += Seg(softAfterPause("b", "β", "mn"))
                'd' -> segs += Seg(softAfterPause("d", "ð", "nl"))
                'g' -> when {
                    isFront(next) -> segs += Seg("x")
                    next == 'u' && isFront(w.getOrNull(i + 2)) -> { segs += Seg(softAfterPause("ɡ", "ɣ", "nŋ")); i++ }
                    else -> segs += Seg(softAfterPause("ɡ", "ɣ", "nŋ"))
                }
                'c' -> when {
                    next == 'h' -> { segs += Seg("ʧ"); i++ }
                    isFront(next) -> segs += Seg("s")
                    else -> segs += Seg("k")
                }
                'q' -> { segs += Seg("k"); if (next == 'u') i++ }
                'z', 's' -> segs += Seg("s")
                'x' -> segs += if (i == 0) Seg("s") else Seg("ks")
                'j' -> segs += Seg("x")
                'h' -> Unit // silent
                'l' -> if (next == 'l') { segs += Seg("ʝ"); i++ } else segs += Seg("l")
                'ñ' -> segs += Seg("ɲ")
                'n' -> segs += Seg(
                    when {
                        next != null && next in "bvpm" -> "m"
                        next == 'g' && !isFront(w.getOrNull(i + 2)) || next == 'k' || next == 'q' ||
                            (next == 'c' && !isFront(w.getOrNull(i + 2)) && w.getOrNull(i + 2) != 'h') -> "ŋ"
                        else -> "n"
                    }
                )
                'r' -> when {
                    next == 'r' -> { segs += Seg("r"); i++ }
                    i == 0 || (last() != null && last()!! in "nls") -> segs += Seg("r")
                    else -> segs += Seg("ɾ")
                }
                'w' -> segs += Seg("w")
                'k', 'm', 'p', 't', 'f' -> segs += Seg(c.toString())
                else -> if (c.isLetter()) {
                    // A letter Spanish doesn't use (ç, ß, ...): its plain Latin letter, if it has one.
                    val plain = java.text.Normalizer.normalize(c.toString(), java.text.Normalizer.Form.NFD).first()
                    if (plain in 'a'..'z' && plain != c) {
                        segs += Seg(plain.toString(), vowel = plain in "aeiou", strong = plain in "aeo")
                    }
                }
            }
            i++
        }
        return withStress(w, segs)
    }

    /** Joins the sounds, gliding i and u next to another vowel and marking the stressed vowel. */
    private fun withStress(w: String, segs: List<Seg>): String {
        // Group vowels into syllable peaks: two strong vowels side by side are two syllables;
        // a weak one (i, u without an accent) shares a syllable with the vowel beside it.
        val nucleusOf = IntArray(segs.size) { -1 }
        var nuclei = 0
        var k = 0
        while (k < segs.size) {
            if (!segs[k].vowel) { k++; continue }
            var j = k
            nucleusOf[j] = nuclei
            while (j + 1 < segs.size && segs[j + 1].vowel && !(segs[j].strong && segs[j + 1].strong)) {
                j++
                nucleusOf[j] = nuclei
            }
            nuclei++
            k = j + 1
        }
        if (nuclei == 0) return segs.joinToString("") { it.sound }

        // The peak of each syllable: its strong vowel, or the second of two weak ones ("ciudad", "muy").
        val peak = IntArray(nuclei) { -1 }
        for (n in 0 until nuclei) {
            val members = segs.indices.filter { nucleusOf[it] == n }
            peak[n] = members.firstOrNull { segs[it].strong } ?: members.last()
        }

        val stressed: Int? = when {
            segs.any { it.accented } -> nucleusOf[segs.indexOfFirst { it.accented }]
            nuclei == 1 -> if (w in UNSTRESSED) null else 0
            w.last() in "aeiouns" -> nuclei - 2
            else -> nuclei - 1
        }

        val out = StringBuilder()
        for ((idx, s) in segs.withIndex()) {
            val n = nucleusOf[idx]
            if (n >= 0 && peak[n] != idx) {
                // A glide: before its peak it's a consonant-like j or w; after, a plain i or u.
                out.append(if (idx < peak[n]) (if (s.sound == "i") "j" else "w") else s.sound)
                continue
            }
            if (n >= 0 && n == stressed) out.append('ˈ')
            out.append(s.sound)
        }
        return out.toString()
    }

    // Fitting Kokoro's symbols

    /** Stand-ins for a sound Kokoro's symbol list might lack, nearest first. */
    private val STAND_INS = mapOf(
        'ɡ' to "g", 'g' to "ɡ", 'β' to "b", 'ð' to "d", 'ɣ' to "ɡ", 'ʝ' to "j", 'ɲ' to "nj", 'ŋ' to "n",
        'ʧ' to "tʃ", 'x' to "h", 'r' to "ɾ", 'ɾ' to "r",
    )

    /** [sounds] with any symbol not in Kokoro's [tokens] swapped for a stand-in, or dropped. */
    fun fit(sounds: String, tokens: Set<Char>?): String {
        if (tokens == null || tokens.size < 20) return sounds // no usable list: send them as they are
        val out = StringBuilder()
        for (c in sounds) out.append(if (c == ' ') " " else fitOne(c, tokens, 0))
        return out.toString()
    }

    private fun fitOne(c: Char, tokens: Set<Char>, depth: Int): String {
        if (c in tokens) return c.toString()
        if (depth > 2) return ""
        val stand = STAND_INS[c] ?: return ""
        return stand.map { fitOne(it, tokens, depth + 1) }.joinToString("")
    }
}
