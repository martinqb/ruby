package com.martin.ruby.memory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

/** Which notes go with a message to a small on-phone model, and the log of what was sent. */
class NotePickingTest {

    private val zone = ZoneId.of("America/New_York")
    private val friday = ZonedDateTime.of(2026, 11, 27, 18, 2, 0, 0, zone).toInstant().toEpochMilli()

    private fun msg(id: Long, role: String, text: String) =
        MemoryRecall.Recalled.Message(MemoryMessage(id = id, timeMillis = friday, role = role, text = text))

    @Test
    fun oneSharedCommonWord_isntEnough() {
        val tires = msg(1, MemoryMessage.ROLE_USER, "My front tires should be at 36 psi")
        val dentist = msg(2, MemoryMessage.ROLE_USER, "My dentist appointment moved to Tuesday")
        val pick = NotePicking.lite(listOf(dentist, tires), "When is my dentist appointment?", max = 2)
        assertEquals(listOf(dentist), pick.sent)
        assertTrue(pick.leftOut.single().why.startsWith("matches only 0"))
    }

    @Test
    fun anOldTimeReply_andTheSameQuestion_areLeftOut() {
        val oldReply = msg(3, MemoryMessage.ROLE_RUBY, "The time right now is 3:15 PM.")
        val oldQuestion = msg(4, MemoryMessage.ROLE_USER, "What time is it?")
        val pick = NotePicking.lite(listOf(oldReply, oldQuestion), "What time is it?", max = 2)
        assertTrue(pick.sent.isEmpty())
        assertEquals(listOf("an old reply of Ruby's with a time in it", "the same question asked before"), pick.leftOut.map { it.why })
    }

    @Test
    fun projectKnowledge_thatMatches_goes_andTheLimitIsKept() {
        val creator = msg(5, MemoryMessage.ROLE_KNOWLEDGE, "Project knowledge, from \"Ruby\", section \"Who made Ruby\":\nMartin created Ruby and is her architect.")
        val other = msg(6, MemoryMessage.ROLE_USER, "Martin created a playlist called Ruby's drive")
        val third = msg(7, MemoryMessage.ROLE_USER, "Who created the playlist, Martin?")
        val pick = NotePicking.lite(listOf(creator, other, third), "Who created Ruby? Was it Martin?", max = 2)
        assertEquals(listOf(creator, other), pick.sent)
        assertEquals("the lite prompt takes at most 2", pick.leftOut.single().why)
    }

    @Test
    fun wordForms_match() {
        assertEquals(listOf("reminders"), NotePicking.matched(listOf("reminders"), "Remind me to call Mom"))
        assertEquals(listOf("parked"), NotePicking.matched(listOf("parked"), "I'm parking on level 3"))
        assertEquals(listOf("36"), NotePicking.matched(listOf("36"), "36 psi"))
    }

    @Test
    fun theLog_saysWhereEachNoteCameFrom() {
        val dentist = msg(812, MemoryMessage.ROLE_USER, "My dentist appointment moved to Tuesday at 9:30")
        val knowledge = msg(9, MemoryMessage.ROLE_KNOWLEDGE, "Project knowledge, from \"Ruby\", section \"To-do list\":\nCalendar by voice, then the dentist plan.")
        val summary = MemoryRecall.Recalled.Summary(DaySummary(id = 4, day = "2026-11-20", text = "Talked about the dentist and tires.", messageCount = 12, createdMillis = friday))
        val pick = NotePicking.Pick(listOf(dentist, knowledge), listOf(NotePicking.LeftOut(summary, "the lite prompt takes at most 2")))
        val lines = NotePicking.log("Gemma 4 E2B (on phone)", lite = true, message = "When is the dentist appointment?", pick = pick, zone = zone)
        assertEquals("Notes: 2 sent to Gemma 4 E2B (on phone) (lite prompt), 1 left out. Searched for: dentist, appointment.", lines[0])
        assertEquals(
            "Notes: sent 1: memory #812, Fri, Nov 27, 2026, 6:02 PM, the user said; matched dentist, appointment: \"My dentist appointment moved to Tuesday at 9:30\"",
            lines[1],
        )
        assertEquals("Notes: sent 2: project knowledge, section \"To-do list\" (#9); matched dentist: \"Calendar by voice, then the dentist plan.\"", lines[2])
        assertEquals(
            "Notes: left out (the lite prompt takes at most 2): day summary of Fri, Nov 20, 2026 (#4); matched dentist: \"Talked about the dentist and tires.\"",
            lines[3],
        )
    }

    @Test
    fun noNotes_isSaidToo() {
        val lines = NotePicking.log("Claude", lite = false, message = "Hi there", pick = NotePicking.all(emptyList()))
        assertEquals(listOf("Notes: 0 sent to Claude. Searched for: nothing (no meaningful words)."), lines)
    }
}
