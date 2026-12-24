package com.aura.aura_ui.agentcore

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** A connector that lost its connection, and one that cannot be reached at all. */
class ReconnectingTest {
    private class Gone : Exception()

    private var opened = 0
    private val closed = mutableListOf<Int>()
    private val line = Reconnecting(open = { ++opened }, close = { closed += it }, neverRan = { it is Gone })

    @Test
    fun `a session the server forgot is opened again and the call repeated once`() = runBlocking {
        assertEquals("on 2", line.use { if (it == 1) throw Gone() else "on $it" })
        assertEquals("on 2", line.use { "on $it" })
        assertEquals(listOf(1), closed)
    }

    @Test
    fun `any other failure is never repeated, but the next call gets a new connection`() = runBlocking {
        var calls = 0
        try {
            line.use { calls++; throw IOException("timed out") }
            fail("the error must reach the caller")
        } catch (e: IOException) {
            assertEquals(1, calls)
        }
        assertEquals("on 2", line.use { "on $it" })
    }

    @Test
    fun `stopping one call leaves the connection open for the others`() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val stopped = launch { line.use { started.complete(Unit); awaitCancellation() } }
        started.await()
        stopped.cancelAndJoin()
        assertEquals("on 1", line.use { "on $it" })
        assertEquals(emptyList<Int>(), closed)
    }

    @Test
    fun `a dead connector is left alone for a while, then asked again`() = runBlocking {
        var clock = 1_000L
        val dead = ConnectorToolSource(ConnectorConfig("x", "X", "https://127.0.0.1:1/mcp"), token = { null }, now = { clock })
        suspend fun error() = runCatching { dead.list() }.exceptionOrNull()?.message.orEmpty()
        val first = error()
        assertTrue(first, "a moment ago" !in first)
        assertTrue("a moment ago" in error())
        clock += ConnectorToolSource.RETRY_AFTER_MS
        assertTrue("a moment ago" !in error())
    }

    @Test
    fun `side jobs avoid a provider that is down, for a while and for that provider only`() {
        val outage = Outage("gemini", atMs = 1_000)
        assertTrue(outage.covers("gemini", 1_000 + Outage.RETRY_MS - 1))
        assertEquals(false, outage.covers("gemini", 1_000 + Outage.RETRY_MS))
        assertEquals(false, outage.covers("groq", 1_000))
    }
}
