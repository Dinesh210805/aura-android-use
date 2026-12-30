package com.aura.aura_ui.agentcore

import ai.koog.agents.core.tools.ToolDescriptor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** One phone: who may use it, what the model's looks are compared with, and what the run remembers of its calls. */
class ToolHubPhoneTest {
    private var failing = emptySet<String>()
    private val phone = FakeTools(
        "phone",
        listOf(toolSpec("read_screen", ToolRisk.READ, toolset = ToolHub.SCREEN), toolSpec("tap", toolset = ToolHub.SCREEN), toolSpec("launch_app"), toolSpec("media_control")),
    ) { name, _ -> if (name in failing) SourceResult("no", isError = true) else SourceResult("ok") }
    private var claims = 0
    private val drivenAfterCalls = mutableListOf<Int>()
    private val hub = ToolHub(
        sources = { listOf(phone) }, broker = UserBroker(), settings = { SafetySettings(ApprovalMode.BYPASS) },
        findTarget = { listOf(4) }, onPhoneClaimed = { claims++ }, onScreenDriven = { drivenAfterCalls += phone.calls.size },
    )

    private fun turn(mode: RunMode = RunMode.FOREGROUND) = TurnState("t", mode, sink = {})
    private fun TurnState.does(tool: String, args: String = "{}") = runBlocking { hub.callAs(this@does, tool, args) }
    private fun looksWithChanges() = phone.calls.filter { it.first == "read_screen" }.map { "changes_only" in it.second }

    @Test
    fun `the first gesture is announced before it lands, and nothing else is`() {
        val turn = turn()
        turn.does("launch_app")
        turn.does("read_screen")
        turn.does("media_control")
        assertEquals(emptyList<Int>(), drivenAfterCalls)
        turn.does("tap")
        assertEquals("told before the tap reached the phone", listOf(3), drivenAfterCalls)
        turn().does("tap")
        assertEquals("a refused tap drives nothing", 1, drivenAfterCalls.size)
    }

    @Test
    fun `one task has the phone until it ends, and others keep what needs no screen`() {
        val first = turn()
        val second = turn()
        assertFalse(first.does("launch_app").isError)
        assertEquals(ToolHub.PHONE_BUSY, second.does("tap").text)
        assertEquals(ToolHub.PHONE_BUSY, second.does("load_toolset", """{"name":"screen"}""").text)
        assertEquals(ToolHub.PHONE_BUSY, turn(RunMode.BACKGROUND).does("read_screen").text)
        assertFalse(second.does("media_control").isError)
        assertFalse(hub.releasePhone(second))
        assertTrue(hub.releasePhone(first))
        assertFalse(second.does("tap").isError)
        assertEquals(2, claims)
    }

    @Test
    fun `a chat hands over only while the phone is free, and does not take it itself`() {
        val busy = turn().also { it.does("tap") }
        val chat = TurnState("chat", RunMode.FOREGROUND, handsOffScreen = true, sink = {})
        assertEquals(ToolHub.PHONE_BUSY, chat.does("load_toolset", """{"name":"screen"}""").text)
        assertFalse(chat.handedOff)
        hub.releasePhone(busy)
        chat.does("load_toolset", """{"name":"screen"}""")
        assertTrue(chat.handedOff)
        assertFalse(hub.hasPhone(chat))
    }

    @Test
    fun `a question names the chat that asked it`() = runBlocking {
        val broker = UserBroker()
        val answer = async(Dispatchers.Default) { broker.ask(TurnState("chat a", RunMode.FOREGROUND, sink = {}), "Which one?", listOf("A", "B")) }
        val asked = withTimeout(20_000) { broker.pending.first { it.isNotEmpty() } }.single()
        assertEquals("chat a", asked.threadId)
        broker.answer(asked.id, "B")
        assertEquals("B", answer.await())
    }

    @Test
    fun `a background look never keeps the phone from the user`() {
        assertFalse(turn(RunMode.BACKGROUND).does("read_screen").isError)
        assertFalse(turn().does("tap").isError)
    }

    @Test
    fun `changes only are asked for only against a look the model was shown whole`() {
        val changes = """{"changes_only":true}"""
        val t = turn()
        t.does("read_screen", changes)
        t.does("read_screen", changes)
        t.does("read_screen", """{"query":"Total"}""")
        t.does("read_screen", changes)
        assertEquals(listOf(false, true, false, false), looksWithChanges())
        // do_steps looks for itself; the model never sees those looks.
        phone.calls.clear()
        t.does("do_steps", """{"steps":[{"action":"tap","target":"Next"}]}""")
        t.does("read_screen", changes)
        assertEquals(listOf(false, false), looksWithChanges())
    }

    @Test
    fun `every change is in the ledger, steps of a chain too, and reads are not`() {
        val t = turn()
        t.does("read_screen")
        t.does("media_control", """{"action":"pause"}""")
        t.does("do_steps", """{"steps":[{"action":"tap","target":"Next"}]}""")
        val ledger = t.ledger.render("r", 1, 0, null)
        assertTrue(ledger, "media_control {\"action\":\"pause\"} -> ok" in ledger && "tap {\"som_id\":4} -> ok" in ledger && "read_screen" !in ledger)
    }

    @Test
    fun `a failing call is stopped, and counted afresh once something changed`() {
        val t = turn()
        failing = setOf("tap")
        val tap = """{"som_id":5}"""
        repeat(4) { t.does("tap", tap) }
        // A look that works is no change: the same button still fails.
        t.does("read_screen")
        assertTrue("Stop repeating" in t.does("tap", tap).text)
        t.does("launch_app")
        assertEquals("no", t.does("tap", tap).text)
        repeat(3) { t.does("tap", tap) }
        assertTrue("Stop repeating" in t.does("tap", tap).text)
        t.heard("I turned it on, try now")
        assertEquals("no", t.does("tap", tap).text)
    }

    @Test
    fun `loading one screen tool loads the set with its guide`() {
        val t = turn()
        val out = t.does("load_tools", """{"names":["tap"]}""")
        assertTrue(out.text, "<screen_guide>" in out.text && ToolHub.SCREEN in t.loaded())
    }

    @Test
    fun `words added late go with a hand-off, and a closed turn takes none`() {
        val chat = turn()
        assertTrue(chat.drainSteering().isEmpty())
        assertTrue(chat.steer("and hurry"))
        assertEquals(listOf("and hurry"), chat.drainSteeringOrClose().map { it.text })
        assertTrue(chat.steer("to Ravi"))
        val overlay = turn().apply { continueFrom(chat) }
        assertEquals(listOf("to Ravi"), overlay.drainSteering().map { it.text })
        assertFalse(chat.steer("late"))
        assertTrue(overlay.drainSteeringOrClose().isEmpty())
        assertFalse(overlay.steer("late"))
    }
}
