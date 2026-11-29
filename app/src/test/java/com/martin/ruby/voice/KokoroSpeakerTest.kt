package com.martin.ruby.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The voices the browser offers, and which of them the phone's voices file has. */
class KokoroSpeakerTest {

    @Test
    fun all20AmericanAndThe3SpanishVoices() {
        val by = KokoroSpeaker.byLanguage()
        val american = by.getValue(KokoroLanguage.AMERICAN_ENGLISH)
        assertEquals(20, american.size)
        assertEquals(11, american.count { it.female })
        assertEquals(listOf("ef_dora", "em_alex", "em_santa"), by.getValue(KokoroLanguage.SPANISH).map { it.id })
        assertEquals(KokoroSpeaker.entries.size, KokoroSpeaker.entries.map { it.sid }.toSet().size)
        for (v in KokoroSpeaker.entries) {
            val prefix = (if (v.language == KokoroLanguage.SPANISH) "e" else "a") + (if (v.female) "f" else "m") + "_"
            assertTrue(v.id, v.id.startsWith(prefix))
        }
        // Female voices first, then male, each by name.
        assertEquals("Alloy", american.first().label)
        assertEquals("Adam", american.first { !it.female }.label)
    }

    @Test
    fun theSpeakerNumbers_matchKokoroV1VoicesFile() {
        assertEquals(3, KokoroSpeaker.HEART.sid)
        assertEquals(6, KokoroSpeaker.NICOLE.sid)
        assertEquals(19, KokoroSpeaker.SANTA.sid)
        assertEquals(28, KokoroSpeaker.DORA.sid)
        assertEquals(29, KokoroSpeaker.ALEX.sid)
        assertEquals(53, KokoroSpeaker.SANTA_ES.sid)
    }

    @Test
    fun heartIsTheDefault_andSavedChoicesStillLoad() {
        assertEquals(KokoroSpeaker.HEART, VoicePrefs().kokoroSpeaker)
        assertEquals(KokoroSpeaker.HEART, KokoroSpeaker.fromName(null))
        assertEquals(KokoroSpeaker.HEART, KokoroSpeaker.fromName("SOMETHING_OLD"))
        assertEquals(KokoroSpeaker.NICOLE, KokoroSpeaker.fromName("NICOLE")) // saved before the browser
        assertEquals(KokoroSpeaker.SANTA_ES, KokoroSpeaker.fromName("SANTA_ES"))
    }

    @Test
    fun theVoicesFile_saysHowManyVoicesItHas() {
        assertEquals(54, KokoroModel.voiceCount(54 * KokoroModel.VOICE_BYTES))
        assertNull(KokoroModel.voiceCount(12_345))
        assertNull(KokoroModel.voiceCount(null))
        assertTrue(KokoroSpeaker.entries.all { it.installed(54) })
        assertFalse(KokoroSpeaker.SANTA_ES.installed(53))
        assertTrue(KokoroSpeaker.DORA.installed(53))
        assertFalse(KokoroSpeaker.HEART.installed(null))
    }

    @Test
    fun theSampleLines_areInEachVoicesLanguage() {
        assertTrue(KokoroLanguage.SPANISH.sample("Dora").startsWith("Hola, soy Dora."))
        assertTrue(KokoroLanguage.AMERICAN_ENGLISH.sample("Heart").startsWith("Hi, I'm Heart."))
        assertTrue(com.martin.ruby.ui.VoiceBrowserText.spanishNote(KokoroSpeaker.ALEX).contains("Spanish accent"))
    }
}
