package com.martin.ruby.chat

import com.martin.ruby.reminders.Reminder
import com.martin.ruby.reminders.ReminderText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Nov 28, 2026: "call Tom" was set with one model and went off at 8:49 PM; after switching models,
 * the new one said Tom still needed a call and that no reminder had been set. The waiting list
 * only showed reminders still to come, and the new engine saw only the old one's words. Now every
 * message says what became of recent reminders, and Ruby's turns carry what her tools did.
 */
class RecentRemindersTest {

    private val zone = ZoneId.of("America/New_York")
    private fun at(h: Int, m: Int, day: Int = 28) = LocalDateTime.of(2026, 11, day, h, m).atZone(zone).toInstant().toEpochMilli()
    private val now = at(21, 5)

    private val tom = Reminder(
        id = 7, text = "Call Tom", dueMillis = at(20, 49), createdMillis = at(20, 30),
        state = Reminder.STATE_DISMISSED, firedMillis = at(20, 49), endedMillis = at(20, 52),
    )

    @Test
    fun aReminderThatWentOff_isToldApartFromOneNeverSet() {
        val note = ReminderText.recentNote(listOf(tom), now, zone)!!
        assertEquals(
            "Recent reminders (last 6 hours; already went off or ended, so not waiting unless snoozed): " +
                "7: Call Tom (due 8:49 PM), went off 8:49 PM, dismissed 8:52 PM.",
            note,
        )
        assertNull(ReminderText.recentNote(emptyList(), now, zone))
    }

    @Test
    fun everyOutcome_hasItsOwnWords() {
        fun s(r: Reminder) = ReminderText.status(r, now, zone)
        val base = tom.copy(endedMillis = null)
        assertEquals("went off 8:49 PM, not marked done yet", s(base.copy(state = Reminder.STATE_FIRED)))
        assertEquals("went off 8:49 PM, marked done 8:52 PM", s(base.copy(state = Reminder.STATE_DONE, endedMillis = at(20, 52))))
        assertEquals("went off 8:49 PM, dismissed 8:52 PM", s(tom))
        assertEquals(
            "cancelled 8:40 PM before it went off",
            s(base.copy(state = Reminder.STATE_CANCELLED, firedMillis = null, endedMillis = at(20, 40))),
        )
        // Snoozed: waiting again with a new time, but it did go off.
        assertEquals("went off 8:49 PM, snoozed until 8:59 PM", s(base.copy(state = Reminder.STATE_PENDING, dueMillis = at(20, 59))))
        // Its alarm was late: said so.
        assertEquals("went off late at 9:01 PM, not marked done yet", s(base.copy(state = Reminder.STATE_FIRED, firedMillis = at(21, 1))))
        // Another day gets its weekday.
        assertEquals("went off Fri 8:49 PM, not marked done yet", s(base.copy(state = Reminder.STATE_FIRED, firedMillis = at(20, 49, day = 27))))
    }

    @Test
    fun aReminderPastItsTime_isNeverListedAsWaiting() {
        val oven = Reminder(id = 9, text = "Check the oven", dueMillis = at(20, 58), createdMillis = at(20, 55))
        val later = Reminder(id = 10, text = "Bed", dueMillis = at(23, 0), createdMillis = at(20, 55))
        val note = ReminderText.snapshot(listOf(oven, later), zone, now)
        assertFalse("8:58 has passed at 9:05", note.contains("Check the oven"))
        assertTrue(note.contains("10: Bed"))
    }

    @Test
    fun theRecentNote_goesWithTheMessage() {
        val sent = ClaudeChat.compose(
            "I thought I set a reminder to call Tom?", null, "Sat, Nov 28, 2026, 9:05 PM", "Waiting reminders: none.", null, null,
            recentReminders = ReminderText.recentNote(listOf(tom), now, zone),
        )
        assertTrue(sent.contains("[Waiting reminders: none.]\n[Recent reminders"))
        assertTrue(sent.contains("Call Tom (due 8:49 PM), went off 8:49 PM, dismissed 8:52 PM"))
        assertTrue(sent.endsWith("I thought I set a reminder to call Tom?"))
    }

    @Test
    fun rubysTurns_carryWhatHerToolsDid_intoAnyEngine() {
        val set = "Reminder set: Call Tom, Sat, Nov 28, 2026, 8:49 PM"
        val turn = ChatTurn(fromUser = false, text = "Okay, I'll remind you to call Tom at 8:49.", actions = listOf("Answered by Qwen 3.5 2B", set), toolActions = listOf(set))
        assertEquals("(Ruby's phone, during this reply: $set.)\nOkay, I'll remind you to call Tom at 8:49.", turn.historyText)
        // The notes under a reply ("Answered by ...") don't go along; a reply without tools is unchanged.
        assertEquals("Hi!", ChatTurn(fromUser = false, text = "Hi!", actions = listOf("Answered by Gemma 4 E2B")).historyText)
        // A reply that was only the tool's result isn't said twice.
        assertEquals("(Ruby's phone, during this reply: $set.)", ChatTurn(fromUser = false, text = set, toolActions = listOf(set)).historyText)
        // The user's own turns are as typed.
        assertEquals("Remind me", ChatTurn(fromUser = true, text = "Remind me", toolActions = listOf(set)).historyText)
    }

    @Test
    fun lateness_forTheLog() {
        assertEquals("on time", ReminderText.lateness(2_000))
        assertEquals("40 s late", ReminderText.lateness(40_000))
        assertEquals("8 min late", ReminderText.lateness(8 * 60_000))
        assertEquals("3 h late", ReminderText.lateness(3 * 3_600_000L))
    }
}
