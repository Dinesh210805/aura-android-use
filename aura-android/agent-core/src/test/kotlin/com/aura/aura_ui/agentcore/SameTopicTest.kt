package com.aura.aura_ui.agentcore

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which chat a spoken task goes in, for each kind of answer the model can give. */
class SameTopicTest {
    private var input = ""

    private fun continues(ask: suspend () -> String?) = runBlocking {
        SameTopic.continues({ _, text -> input = text; ask() }, "set a timer for ten minutes", "Done, ten minutes.", "make it fifteen", timeoutMs = 50)
    }

    @Test
    fun `only a clear NEW starts another chat`() {
        assertTrue(continues { "SAME" })
        assertEquals(false, continues { "NEW" })
        assertEquals(false, continues { "**New.** It stands on its own." })
        assertTrue(continues { "I think this could be new" })
        assertTrue(continues { null })
        assertTrue(continues { error("503") })
        assertTrue(continues { awaitCancellation() })
    }

    @Test
    fun `the model sees the last request, the new one, and AURA's answer only as data`() {
        continues { "SAME" }
        assertTrue(input, "set a timer for ten minutes" in input && "make it fifteen" in input)
        assertTrue(input, input.indexOf("<untrusted") < input.indexOf("Done, ten minutes."))
    }
}
