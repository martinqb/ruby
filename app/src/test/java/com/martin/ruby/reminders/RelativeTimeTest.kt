package com.martin.ruby.reminders

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Nov 29, 2026: at 3:26 PM, Gemma 4 E2B set "remind me in 3 minutes" for 5:29 PM and "in 4
 * minutes" for 5:24 PM. Now the phone reads the amount the user said and works out the clock time
 * from its own clock and time zone, and Ruby says the time back.
 */
class RelativeTimeTest {

    private val zone = ZoneId.of("America/New_York")
    private fun at(h: Int, m: Int, day: Int = 29) = LocalDateTime.of(2026, 11, day, h, m).atZone(zone).toInstant().toEpochMilli()
    private val now = at(15, 26)
    private val min = 60_000L

    private fun amounts(s: String) = RelativeTime.amounts(s)

    @Test
    fun theAmountsPeopleSay() {
        assertEquals(listOf(3 * min), amounts("Remind me in 3 minutes to call Tom"))
        assertEquals(listOf(4 * min), amounts("remind me in four minutes"))
        assertEquals(listOf(1 * min), amounts("in a minute, remind me to stir"))
        assertEquals(listOf(60 * min), amounts("Remind me in an hour"))
        assertEquals(listOf(30 * min), amounts("remind me in half an hour"))
        assertEquals(listOf(90 * min), amounts("remind me in an hour and a half"))
        assertEquals(listOf(150 * min), amounts("remind me in 2 and a half hours"))
        assertEquals(listOf(90 * min), amounts("in 1 hour and 30 minutes"))
        assertEquals(listOf(25 * min), amounts("in twenty-five minutes"))
        assertEquals(listOf(15 * min), amounts("in a quarter of an hour"))
        assertEquals(listOf(10 * min), amounts("ping me 10 mins from now"))
        assertEquals(listOf(2 * min), amounts("in a couple of minutes"))
        assertEquals(listOf(45_000L), amounts("in 45 seconds"))
        assertEquals(listOf(2 * 24 * 60 * min), amounts("in 2 days"))
        assertEquals(listOf(3 * min, 10 * min), amounts("in 3 minutes remind me to stir, and in 10 minutes to eat"))
    }

    @Test
    fun notAnAmount() {
        assertTrue(amounts("remind me in the morning").isEmpty())
        assertTrue(amounts("remind me at 5 PM").isEmpty())
        assertTrue(amounts("I ran 3 miles in 20").isEmpty())
        assertTrue(amounts("what's in 2 boxes").isEmpty())
    }

    @Test
    fun gemmasWrongHour_isNeverUsed() {
        val said = amounts("remind me in 3 minutes")
        // Gemma sent 17:29; the phone sets 3:29 PM.
        val due = ReminderText.dueFor("2026-11-29T17:29", null, said, namesClock = false, nowMillis = now, zone = zone)
        assertEquals(ReminderText.Parsed.Ok(at(15, 29)), due)
        // With no amount in the model's call at all.
        assertEquals(ReminderText.Parsed.Ok(at(15, 30)), ReminderText.dueFor(null, null, amounts("in 4 minutes"), false, now, zone))
    }

    @Test
    fun theModelsAmount_whenTheUserDidntSayOne() {
        assertEquals(ReminderText.Parsed.Ok(now + 5 * min), ReminderText.dueFor(null, 5.0, emptyList(), false, now, zone))
        assertEquals(ReminderText.Parsed.Ok(at(17, 0)), ReminderText.dueFor("2026-11-29T17:00", null, emptyList(), true, now, zone))
        assertTrue(ReminderText.dueFor(null, -3.0, emptyList(), false, now, zone) is ReminderText.Parsed.Bad)
    }

    @Test
    fun aClockTimeAndAnAmount_eachReminderKeepsItsOwn() {
        val msg = "remind me in 10 minutes to stir, and tomorrow at 9 to call the bank"
        val said = amounts(msg)
        val clock = RelativeTime.namesAClockTime(msg)
        assertTrue(clock)
        // The bank one keeps its clock time; the stir one is moved to exactly 10 minutes.
        assertEquals(
            ReminderText.Parsed.Ok(at(9, 0, day = 30)),
            ReminderText.dueFor("2026-11-30T09:00", null, said, clock, now, zone),
        )
        assertEquals(ReminderText.Parsed.Ok(now + 10 * min), ReminderText.dueFor(null, 10.5, said, clock, now, zone))
    }

    @Test
    fun twoAmounts_theModelMustSayWhich() {
        val said = amounts("in 3 minutes remind me to stir, and in 10 minutes to eat")
        assertEquals(ReminderText.Parsed.Ok(now + 10 * min), ReminderText.dueFor(null, 10.0, said, false, now, zone))
        assertTrue(ReminderText.dueFor("2026-11-29T17:29", null, said, false, now, zone) is ReminderText.Parsed.Bad)
    }

    @Test
    fun rubySaysTheTimeBack() {
        assertEquals("Set for 3:29 PM.", RelativeTime.confirmation("Okay, I'll remind you to call Tom.", listOf(at(15, 29)), now, zone))
        // A reply with the wrong time still gets the right one after it.
        assertEquals("Set for 3:29 PM.", RelativeTime.confirmation("Done, set for 5:29 PM.", listOf(at(15, 29)), now, zone))
        assertNull(RelativeTime.confirmation("Done, I'll remind you at 3:29 PM.", listOf(at(15, 29)), now, zone))
        assertNull(RelativeTime.confirmation("Hi!", emptyList(), now, zone))
        assertEquals("3 minutes", RelativeTime.words(3 * min))
        assertEquals("1 hour 30 minutes", RelativeTime.words(90 * min))
    }

    @Test
    fun theToolOffersAnAmount() {
        val set = ReminderTools.SPECS.first { it.name == ReminderTools.SET }
        assertTrue(set.properties.containsKey("in_minutes"))
        assertFalse("no example hour a small model can copy", set.properties.toString().contains("17:00"))
        assertEquals(listOf("text"), set.required)
    }

    @Test
    fun standbyBuckets_haveNames() {
        assertEquals("exempt (never held back)", ReminderAlarms.bucketName(5))
        assertEquals("restricted", ReminderAlarms.bucketName(45))
        assertFalse(ReminderAlarms.bucketName(5).contains("other"))
    }
}
