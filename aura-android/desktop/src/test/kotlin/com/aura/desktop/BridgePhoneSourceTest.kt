package com.aura.desktop

import com.aura.aura_ui.agentcore.ApprovalMode
import com.aura.aura_ui.agentcore.EffectCheck
import com.aura.aura_ui.agentcore.RunMode
import com.aura.aura_ui.agentcore.SafetySettings
import com.aura.aura_ui.agentcore.ToolHub
import com.aura.aura_ui.agentcore.TurnState
import com.aura.aura_ui.agentcore.UserBroker
import com.aura.aura_ui.agentcore.callAs
import com.aura.mcp.bridge.BBox
import com.aura.mcp.cache.FrontApp
import com.aura.mcp.cache.ScreenControl
import com.aura.mcp.cache.ScreenControlsJson
import com.aura.mcp.cache.ScreenFacts
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A bridge with a phone behind it, as MCP over HTTP on this computer. */
internal class FakeBridge(private val tellsControls: Boolean, private val tools: List<String> = listOf("read_screen", "tap")) : AutoCloseable {
    private val server = MockWebServer()
    val calls = CopyOnWriteArrayList<String>()

    private val screen = ScreenFacts(
        FrontApp("com.whatsapp", "WhatsApp", isBrowser = false),
        listOf(
            ScreenControl(1, "Send", named = true, interactive = true, focused = false, editable = false, bounds = BBox(0, 0, 100, 100)),
            ScreenControl(2, "Back", named = true, interactive = true, focused = false, editable = false, bounds = BBox(0, 200, 100, 300)),
        ),
    )

    init {
        // Trust must be in place before the first client of any kind is made.
        LocalHttps.context
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                // No stream from the server's side, as the real bridge may answer.
                if (request.method != "POST") return MockResponse(code = 405)
                val message = Json.parseToJsonElement(request.body!!.utf8()).jsonObject
                val id = message["id"] ?: return MockResponse(code = 202)
                return MockResponse.Builder().addHeader("Content-Type", "application/json").addHeader("mcp-session-id", "s1")
                    .body("""{"jsonrpc":"2.0","id":$id,"result":${answer(message)}}""").build()
            }
        }
        server.start()
    }

    private fun answer(message: JsonObject): String = when (message.getValue("method").jsonPrimitive.content) {
        "initialize" -> """{"protocolVersion":"2025-06-18","capabilities":{"tools":{}},"serverInfo":{"name":"fake","version":"1"}}"""
        "tools/list" -> """{"tools":[${tools.joinToString(",") { """{"name":"$it","description":"$it","inputSchema":{"type":"object","properties":{"som_id":{"type":"integer"}}}}""" }}]}"""
        else -> {
            val params = message.getValue("params").jsonObject
            calls += params.getValue("name").jsonPrimitive.content
            val asked = params["_meta"]?.jsonObject?.get(ScreenControlsJson.KEY) == JsonPrimitive(true)
            val facts = if (calls.last() == "read_screen") screen else screen.copy(controls = null)
            val meta = if (tellsControls && asked) ""","_meta":{"${ScreenControlsJson.KEY}":${ScreenControlsJson.encode(facts)}}""" else ""
            """{"content":[{"type":"text","text":"done"}]$meta}"""
        }
    }

    val url get() = server.url("/").toString().trimEnd('/')

    override fun close() = server.close()
}

class BridgePhoneSourceTest {
    private var bridge = FakeBridge(tellsControls = true)
    private val cards = CopyOnWriteArrayList<String>()
    private val judged = CopyOnWriteArrayList<String>()

    @After
    fun stop() = bridge.close()

    private val turn = TurnState("t", RunMode.FOREGROUND, sink = {})

    /** The user refuses every card, so a tap that reaches the phone had none. */
    private fun hub(phone: BridgePhoneSource, mode: ApprovalMode) = ToolHub(
        sources = { listOf(phone) },
        broker = UserBroker { _, card -> cards += card.question; Result.success("Cancel") },
        // The checker gives no answer, so nobody confirms the press and it asks.
        effects = EffectCheck({ _, input -> judged += input; null }),
        controls = phone::controls,
        settings = { SafetySettings(mode) },
        appLabel = { phone.frontApp?.label },
    )

    @Test
    fun `a labelled press is judged by its label`() = runBlocking {
        val phone = BridgePhoneSource(bridge.url)
        val hub = hub(phone, ApprovalMode.ASK)
        assertFalse(hub.callAs(turn, "read_screen").isError)
        assertEquals(listOf(1), phone.idsFor("send"))
        assertEquals("Back", phone.labelAt(2))

        assertTrue(hub.callAs(turn, "tap", """{"som_id":1,"effect":"message"}""").isError)
        assertTrue(judged.toString(), judged.any { "Send" in it && "WhatsApp" in it })
        assertTrue(cards.single(), "Send" in cards.single() && "WhatsApp" in cards.single())
        assertEquals("the refused tap never left", listOf("read_screen"), bridge.calls)

        val gone = hub.callAs(turn, "tap", """{"som_id":99}""")
        assertTrue("a number that is not on the screen is refused without a card", gone.isError && cards.size == 1)
        phone.close()
    }

    @Test
    fun `an action keeps the controls of the last look`() = runBlocking {
        val phone = BridgePhoneSource(bridge.url)
        val hub = hub(phone, ApprovalMode.BYPASS)
        hub.callAs(turn, "read_screen")
        assertFalse(hub.callAs(turn, "tap", """{"som_id":2}""").isError)
        assertEquals(2, phone.controls()!!.size)
        phone.close()
    }

    @Test
    fun `without controls a press asks`() {
        for (mode in listOf(ApprovalMode.ASK, ApprovalMode.AUTO)) runBlocking {
            bridge.close()
            bridge = FakeBridge(tellsControls = false)
            cards.clear()
            val phone = BridgePhoneSource(bridge.url)
            val hub = hub(phone, mode)
            hub.callAs(turn, "read_screen")
            assertTrue(hub.callAs(turn, "tap", """{"som_id":2,"effect":"none"}""").isError)
            assertEquals("$mode", 1, cards.size)
            assertEquals(listOf("read_screen"), bridge.calls)
            phone.close()
        }
    }

    @Test
    fun `no bridge means no phone tools`() = runBlocking {
        val url = bridge.url
        bridge.close()
        val phone = BridgePhoneSource(url)
        val hub = hub(phone, ApprovalMode.ASK)
        hub.refresh()
        assertEquals("", hub.toolsetMenu())
        assertFalse(phone.isConnected)
        phone.close()
    }
}
