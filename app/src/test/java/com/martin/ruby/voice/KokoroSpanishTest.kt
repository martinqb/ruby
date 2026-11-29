package com.martin.ruby.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Spanish text to Kokoro's Spanish sounds, numbers as Spanish words, and telling Spanish from English. */
class KokoroSpanishTest {

    private fun w(word: String) = KokoroSpanish.word(word)

    @Test
    fun words_soundSpanish() {
        assertEquals("ˈola", w("hola")) // silent h, stress on the second-to-last syllable
        assertEquals("ɡɾˈasjas", w("gracias"))
        assertEquals("bwˈeno", w("bueno")) // u glides before a vowel
        assertEquals("pˈeɾo", w("pero")) // tapped r
        assertEquals("pˈero", w("perro")) // trilled rr
        assertEquals("rˈosa", w("rosa")) // trilled at the start of a word
        assertEquals("sjuðˈað", w("ciudad")) // ends in a consonant: stress on the last syllable
        assertEquals("dˈia", w("día")) // the accent splits the vowels
        assertEquals("mwˈi", w("muy"))
        assertEquals("kansjˈon", w("canción"))
        assertEquals("ɡˈera", w("guerra")) // gu before e: the u is silent
        assertEquals("ˈaɣwa", w("agua")) // soft g between vowels
        assertEquals("dˈeðo", w("dedo")) // hard d first, soft between vowels
        assertEquals("ʝamˈaɾ", w("llamar"))
        assertEquals("nˈiɲo", w("niño"))
        assertEquals("xamˈon", w("jamón"))
        assertEquals("xeneɾˈal", w("general"))
        assertEquals("kjˈeɾo", w("quiero"))
        assertEquals("sˈeis", w("seis"))
        assertEquals("ʧˈiko", w("chico"))
    }

    @Test
    fun shortWords_areUnstressed_andSoftSoundsCarryAcrossWords() {
        assertEquals("de nˈaða", KokoroSpanish.phonemes("de nada"))
        assertEquals("el ɣˈato", KokoroSpanish.phonemes("el gato"))
        assertEquals("ˈola, sˈoi ðˈoɾa.", KokoroSpanish.phonemes("¡Hola, soy Dora."))
        // After a pause the b, d and g are hard again.
        assertEquals("sˈi, bˈeso.", KokoroSpanish.phonemes("Sí, beso."))
        assertEquals("i", KokoroSpanish.phonemes("y"))
    }

    @Test
    fun numbersAndTimes_becomeSpanishWords() {
        assertEquals("veintiuno", KokoroSpanish.number(21))
        assertEquals("cien", KokoroSpanish.number(100))
        assertEquals("ciento quince", KokoroSpanish.number(115))
        assertEquals("treinta y dos", KokoroSpanish.number(32))
        assertEquals("mil quinientos", KokoroSpanish.number(1_500))
        assertEquals("dos mil veintiséis", KokoroSpanish.number(2_026))
        assertEquals("dos millones", KokoroSpanish.number(2_000_000))
        assertEquals("Son las siete y treinta", KokoroSpanish.normalize("Son las 7:30"))
        assertEquals("a las ocho en punto", KokoroSpanish.normalize("a las 8:00"))
        assertEquals("cincuenta por ciento", KokoroSpanish.normalize("50%"))
        assertEquals("tres coma cinco grados", KokoroSpanish.normalize("3,5°").replace(Regex("\\s+"), " ").trim())
    }

    @Test
    fun spanishText_isToldFromEnglish() {
        assertTrue(KokoroSpanish.looksSpanish(KokoroLanguage.SPANISH.sample("Dora")))
        assertTrue(KokoroSpanish.looksSpanish("¿Qué hora es?"))
        assertTrue(KokoroSpanish.looksSpanish("Gracias"))
        assertTrue(KokoroSpanish.looksSpanish("Mañana va a llover por la tarde, así que lleva un paraguas."))
        assertFalse(KokoroSpanish.looksSpanish(KokoroLanguage.AMERICAN_ENGLISH.sample("Heart")))
        assertFalse(KokoroSpanish.looksSpanish("I love jalapeño peppers on my pizza."))
        assertFalse(KokoroSpanish.looksSpanish("Your reminder to call Tom is set for 8:49 PM."))
        assertFalse(KokoroSpanish.looksSpanish(""))
    }

    @Test
    fun aSpanishVoice_speaksSpanishOnlyForSpanishText() {
        assertTrue(KokoroVoice.speaks(KokoroSpeaker.DORA, "Hola, ¿cómo estás?"))
        assertFalse(KokoroVoice.speaks(KokoroSpeaker.DORA, "Hello, how are you?")) // English, with an accent
        assertFalse(KokoroVoice.speaks(KokoroSpeaker.HEART, "Hola, ¿cómo estás?")) // an English voice keeps English sounds
    }

    @Test
    fun soundsKokoroLacks_getStandIns() {
        val known = "abdefhijklmnoprstuwxβðɣʝɲŋʧɾˈ.,!?ɡ".toSet()
        assertEquals("ɡˈato", KokoroSpanish.fit("ɡˈato", known))
        val noFancyG = known - 'ɡ' - 'ɣ' + 'g'
        assertEquals("gˈato aga", KokoroSpanish.fit("ɡˈato aɣa", noFancyG))
        assertEquals("tʃ", KokoroSpanish.fit("ʧ", known - 'ʧ' + 'ʃ'))
        assertEquals("ʧ", KokoroSpanish.fit("ʧ", null))
    }
}
