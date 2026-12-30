package com.aura.aura_ui.voice.live

import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The pure parts of what Live is told: the abilities' changes, the answer's news and the setup's instruction. */
class CallToolsTest {
    @Test fun `a change says what is new and what is gone, and nothing when the list is the same`() {
        assertEquals("What the agent can do has just changed. New: a; b.", abilitiesChange(null, "a\nb"))
        assertEquals("What the agent can do has just changed. New: c. Removed: a.", abilitiesChange("a\nb", "b\nc"))
        assertNull(abilitiesChange("a\nb", "a\nb"))
        assertNull(abilitiesChange("a", " a. \n"))
    }

    @Test fun `a phone number in an answer is not read out unless the question asks for the number`() {
        val answer = "Call Anna on +44 7911 123456 tomorrow."
        assertTrue("a phone number" in answerNews("When is Anna free?", answer))
        assertFalse("7911" in answerNews("When is Anna free?", answer))
        assertTrue("7911 123456" in answerNews("What is Anna's number?", answer))
    }

    @Test fun `a date is not taken for a phone number`() {
        assertTrue("2026-12-30" in answerNews("What date?", "It is 2026-12-30."))
    }

    @Test fun `an answer that was not found says so`() {
        assertTrue("could not find out" in answerNews("Who?", null))
    }

    @Test fun `the instruction carries the list, or says it is not known yet`() {
        val now = ZonedDateTime.parse("2026-12-30T10:00:00+00:00")
        val known = CallTools.instruction("phone", null, "Gmail: fetch emails", now)
        assertTrue("Gmail: fetch emails" in known)
        assertFalse("not known yet" in known)
        val unknown = CallTools.instruction("phone", null, null, now)
        assertTrue("not known yet" in unknown)
        assertFalse("Gmail" in unknown)
        assertTrue("ask_agent" in known && "ask_agent" in unknown)
    }

    @Test fun `ask_agent is refused before the person speaks, and waits when too many are open`() = kotlinx.coroutines.runBlocking {
        val host = object : CallHost {
            override fun task(): CallTask? = null
            override suspend fun abilities() = ""
            override suspend fun start(request: String) = false
            override suspend fun change(change: String) = false
            override suspend fun control(action: TaskAction) = false
            override suspend fun answer(answer: String) = AnswerResult.NO_QUESTION
            override suspend fun ask(question: String): String? = null
        }
        val call = CallEvent.ToolCall("c1", CallTools.ASK, mapOf("question" to "What time?"))
        assertTrue(CallTools.run(call, host, personSpoke = false).text.startsWith("Refused"))
        val asked = CallTools.run(call, host, personSpoke = true)
        assertEquals("What time?", asked.ask)
        assertTrue(asked.routine)
        assertTrue(CallTools.run(call, host, personSpoke = true, asking = CallTools.MAX_QUESTIONS).text.startsWith("Not asked"))
    }
}
