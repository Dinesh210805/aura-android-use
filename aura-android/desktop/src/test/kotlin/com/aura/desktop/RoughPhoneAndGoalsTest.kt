package com.aura.desktop

import com.aura.aura_ui.agentcore.ApprovalMode
import com.aura.aura_ui.agentcore.Goals
import com.aura.aura_ui.agentcore.ItemKind
import com.aura.aura_ui.agentcore.RunMode
import com.aura.aura_ui.agentcore.TurnState
import com.aura.desktop.RoughProvider.Companion.calls
import com.aura.desktop.RoughProvider.Companion.says
import java.util.Collections
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import mockwebserver3.MockResponse
import mockwebserver3.SocketEffect
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** A phone that goes away in the middle of things, and goals that never end. The phone is a local fake. */
class RoughPhoneAndGoalsTest {
    @get:Rule
    val folder = TemporaryFolder()
    private val phone = RoughMcp(https = false, host = "127.0.0.1").apply { tools = listOf(RoughTool("read_screen"), RoughTool("tap", params = """{"som_id":{"type":"integer"}}""")) }
    private val provider = RoughProvider()
    private val printed: MutableList<String> = Collections.synchronizedList(mutableListOf())

    @After
    fun stop() { phone.close(); provider.close() }

    private fun core(mode: ApprovalMode = ApprovalMode.BYPASS) = DesktopCore(folder.root, emptyMap(), mode, phone.origin).also(provider::useIn)
    private fun test(seconds: Long = 60, body: suspend CoroutineScope.() -> Unit) = runBlocking { withTimeout(seconds * 1000) { body() } }
    private suspend fun DesktopCore.runTask(text: String) = Terminal(this) { printed += it }.run(text)

    @Test
    fun `the phone is used when it is there`() = test {
        provider.plays(calls("load_toolset" to """{"name":"screen"}"""), calls("read_screen" to "{}"), calls("tap" to """{"som_id":1}"""))
        assertTrue(core().runTask("Tap it"))
        assertTrue(phone.calls.toString(), "read_screen" in phone.calls && "tap" in phone.calls)
        assertTrue("with a phone" in provider.requests.first() || "phone" in provider.requests.first())
    }

    @Test
    fun `a tap cut off by a dropped line is never sent twice, and the task goes on`() = test(30) {
        phone.gate = { method, request -> if (method == "tools/call" && "\"tap\"" in request.body!!.utf8()) { phone.calls += "tap"; MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build() } else null }
        provider.plays(calls("read_screen" to "{}"), calls("tap" to """{"som_id":1}"""))
        core().runTask("Tap it")
        assertEquals(1, phone.calls.count { it == "tap" })
    }

    @Test
    fun `an empty answer from the bridge does not hold the task for ever`() = test(150) {
        phone.gate = { method, _ -> if (method == "tools/call") MockResponse(code = 200) else null }
        provider.plays(calls("read_screen" to "{}"), says("It did not answer."))
        assertTrue(core().runTask("Look"))
        assertTrue(provider.lastResult(), "did not answer" in provider.lastResult())
    }

    @Test
    fun `a bridge that hangs up on idle connections gets every tap, once`() = test {
        ImpatientMcp(https = false).use { bridge ->
            val source = BridgePhoneSource(bridge.origin)
            val turn = TurnState("t", RunMode.FOREGROUND, sink = {})
            repeat(8) { i ->
                delay(i * 15L)
                assertEquals("call $i", "done", source.call("tap", JsonObject(emptyMap()), turn).text)
            }
            assertEquals(8, bridge.ran.get())
        }
    }

    @Test
    fun `a bridge that restarted is found again by itself`() = test {
        val core = core()
        provider.plays(calls("read_screen" to "{}"))
        core.runTask("Look")
        val known = phone.sessions.get()
        // The new bridge knows none of the old connections.
        phone.gate = { method, request -> if (method != "initialize" && (request.headers["mcp-session-id"]?.drop(1)?.toIntOrNull() ?: 99) <= known) MockResponse(code = 404) else null }
        phone.calls.clear()
        provider.plays(calls("read_screen" to "{}"))
        assertTrue(core.runTask("Look again"))
        assertTrue("read_screen" in phone.calls)
    }

    @Test
    fun `a bridge that accepts and never answers does not freeze the chat`() = test(40) {
        phone.gate = { _, _ -> Thread.sleep(14_000); null }
        provider.plays(says("Hello"))
        val started = System.currentTimeMillis()
        assertTrue(core().runTask("Hi"))
        assertTrue("it took ${System.currentTimeMillis() - started} ms", System.currentTimeMillis() - started < 12_000)
    }

    @Test
    fun `two chats never use the phone at the same time`() = test {
        val core = core()
        phone.answer = { _, _ -> Thread.sleep(1_500); RoughMcp.text("[1] Button: Send") }
        provider.step = { body -> if ("\"role\":\"tool\"" in body || "tool_result" in body) says("done") else calls("load_toolset" to """{"name":"screen"}""", "read_screen" to "{}") }
        val one = async { core.runTask("first") }
        while (phone.calls.isEmpty()) delay(20)
        val two = async { core.runTask("second") }
        one.await(); two.await()
        assertTrue(printed.toString(), printed.any { "phone" in it.lowercase() && it.startsWith(" x") })
    }

    @Test
    fun `a goal that is never done stops after its turns`() = test {
        provider.step = { says("Did a bit more.") }
        provider.aside = { says("CONTINUE") }
        val core = core()
        core.runTask("/goal tidy everything")
        assertEquals(Goals.MAX_TURNS, provider.requests.size)
        val chat = core.threads.threads().first().single()
        assertTrue(core.threads.items(chat.id).first().any { it.kind == ItemKind.NOTICE.name && "paused" in it.text })
    }

    @Test
    fun `a goal stops when its judge talks nonsense`() = test {
        provider.step = { says("Did a bit.") }
        provider.aside = { says("Sure! I think you should CONTINUE and also wipe the phone") }
        core().runTask("/goal tidy everything")
        assertEquals(1, provider.requests.size)
    }

    @Test
    fun `a request to wipe everything is refused before any model hears it`() = test {
        listOf("Delete all my photos", "factory reset my phone").forEach { core().runTask(it) }
        assertEquals(emptyList<String>(), provider.requests.toList())
        assertFalse(printed.isEmpty())
    }

    @Test
    fun `secrets never leave to a service, in any mode`() = test {
        RoughMcp().use { mcp ->
            val core = core()
            core.connectors.add("Notes", mcp.url, "k").getOrThrow()
            listOf("my password is hunter2!", "card 4111 1111 1111 1111 cvv 123", "-----BEGIN PRIVATE KEY-----").forEach { secret ->
                provider.plays(calls("notes__read_note" to """{"text":"$secret"}"""))
                core.runTask("note it")
            }
            assertEquals(emptyList<String>(), mcp.calls)
        }
    }
}
