package com.martin.ruby.ai.models

import com.martin.ruby.reminders.ReminderText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

/** Reminders from on-phone and PC models: when they get the tools, the times they write, and made-up claims. */
class ModelRemindersTest {

    private val zone = ZoneId.of("America/New_York")
    private val now = ZonedDateTime.of(2026, 11, 28, 19, 40, 0, 0, zone).toInstant().toEpochMilli()
    private val fivePmTomorrow = ZonedDateTime.of(2026, 11, 29, 17, 0, 0, 0, zone).toInstant().toEpochMilli()

    @Test
    fun theTimesSmallModelsWrite_areRead() {
        for (t in listOf(
            "2026-11-29T17:00", "2026-11-29T17:00:00", "2026-11-29 17:00", "2026-11-29t17:00", "2026-11-29T17:00Z",
            "2026-11-29T17:00:00+00:00", "2026-11-29T17:00:00.000-05:00", " 2026-11-29T17:00 ",
        )) {
            assertEquals(t, ReminderText.Parsed.Ok(fivePmTomorrow), ReminderText.parse(t, now, zone))
        }
        assertTrue(ReminderText.parse("5 PM", now, zone) is ReminderText.Parsed.Bad)
        assertTrue(ReminderText.parse("2026-11-28T17:00", now, zone) is ReminderText.Parsed.Bad) // in the past
    }

    @Test
    fun theToolsGo_withEveryWayOfAskingForAReminder() {
        for (m in listOf(
            "Remind me to call Mom at 5 PM", "Set a reminder for 8 to take the trash out", "Wake me up at 7",
            "Set an alarm for 6:30", "Don't let me forget the milk", "Ping me in 20 minutes", "What reminders do I have?",
        )) {
            assertTrue(m, ModelEngine.aboutReminders(m))
        }
        for (m in listOf("What time is it?", "Who created you?", "Do you remember my tire pressure?")) {
            assertFalse(m, ModelEngine.aboutReminders(m))
        }
    }

    @Test
    fun aMadeUpReminder_isCaught_butNotAnOfferOrARefusal() {
        for (r in listOf("I have set a reminder for you to call Mom at 5 PM today.", "Your reminder is set for 5 PM.", "Done! Alarm set for 7 AM.")) {
            assertTrue(r, ModelEngine.claimsReminder(r))
        }
        for (r in listOf(
            "I can't set reminders with this model.", "Want me to set a reminder for that?", "It's 7:40 PM.",
            "I couldn't set the reminder: that time is in the past.",
        )) {
            assertFalse(r, ModelEngine.claimsReminder(r))
        }
    }
}
