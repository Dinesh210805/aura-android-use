package com.aura.aura_ui.agentcore

import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The question turn's chat is deleted however the question ends; the answer is what the turn ended with. */
class AgentQuestionTest {
    private val deleted = CopyOnWriteArrayList<String>()
    private val cancelled = java.util.concurrent.atomic.AtomicBoolean(false)

    private suspend fun ask(turn: (String, String) -> kotlinx.coroutines.flow.Flow<AgentEvent>, timeMs: Long = AgentQuestion.TIME_MS) =
        AgentQuestion.ask(
            "What time is it?",
            create = { "chat-1" },
            delete = { deleted += it },
            turn = turn,
            timeMs = timeMs,
        )

    @Test fun `the answer comes back and the temporary chat is deleted`() = runBlocking {
        val answer = ask({ _, _ -> flowOf(AgentEvent.TurnEnded(TurnEnd.ANSWERED, "It is 3 pm.")) })
        assertEquals("It is 3 pm.", answer)
        assertEquals(listOf("chat-1"), deleted.toList())
    }

    @Test fun `a turn that did not finish with an answer gives none, and the chat is still deleted`() = runBlocking {
        assertNull(ask({ _, _ -> flowOf(AgentEvent.TurnEnded(TurnEnd.LIMIT, "partial")) }))
        assertEquals(listOf("chat-1"), deleted.toList())
    }

    @Test fun `no answer in time gives none, and the chat is deleted`() = runBlocking {
        val answer = ask({ _, _ -> flow { awaitCancellation() } }, timeMs = 50)
        assertNull(answer)
        assertEquals(listOf("chat-1"), deleted.toList())
    }

    @Test fun `a question cancelled while it is answered deletes its chat and cancels its turn`() = runBlocking {
        val job = launch(Dispatchers.Default) {
            ask({ _, _ -> flow { try { awaitCancellation() } finally { cancelled.set(true) } } })
        }
        delay(100)
        job.cancelAndJoin()
        assertTrue(cancelled.get())
        assertEquals(listOf("chat-1"), deleted.toList())
    }
}
