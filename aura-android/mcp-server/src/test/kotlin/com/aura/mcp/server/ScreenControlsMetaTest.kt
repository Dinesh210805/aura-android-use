package com.aura.mcp.server

import com.aura.mcp.bridge.BBox
import com.aura.mcp.bridge.DetectedElement
import com.aura.mcp.cache.FrontApp
import com.aura.mcp.cache.PerceptionCache
import com.aura.mcp.cache.ScreenControlsJson
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.server.ServerOptions
import io.modelcontextprotocol.kotlin.sdk.types.CallToolRequest
import io.modelcontextprotocol.kotlin.sdk.types.CallToolRequestParams
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.RequestMeta
import io.modelcontextprotocol.kotlin.sdk.types.ServerCapabilities
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** What a client on a computer is told about the screen, through the real `scopedTool` pipeline. */
class ScreenControlsMetaTest {
    private val cache = PerceptionCache()
    private val chat = FrontApp("com.whatsapp", "WhatsApp", isBrowser = false)
    private var failing = false

    private val server = Server(
        Implementation(name = "controls-test", version = "0"),
        ServerOptions(capabilities = ServerCapabilities(tools = ServerCapabilities.Tools(listChanged = true))),
    ).apply {
        installSinks(ServerSinks(controls = ScreenControls(cache) { chat }))
        scopedTool("read_screen", "test look") { _ ->
            cache.update(listOf(DetectedElement(somId = 7, bbox = BBox(10, 20, 110, 80), elementType = "button", label = "Send", confidence = 0.9f)))
            CallToolResult(content = listOf(TextContent("[7] Send")), isError = failing)
        }
        scopedTool("press_key", "test action") { _ -> CallToolResult(content = listOf(TextContent("ok"))) }
    }

    private fun call(tool: String, asks: Boolean): CallToolResult = runBlocking {
        val meta = if (asks) RequestMeta(JsonObject(mapOf(ScreenControlsJson.KEY to JsonPrimitive(true)))) else null
        server.tools.getValue(tool).handler(CallToolRequest(CallToolRequestParams(name = tool, arguments = null, meta = meta)))
    }

    private fun factsOf(result: CallToolResult) = ScreenControlsJson.decode(result.meta!!.getValue(ScreenControlsJson.KEY).jsonObject)!!

    @Test
    fun `a call that asks gets the controls`() {
        val facts = factsOf(call("read_screen", asks = true))
        assertEquals(chat, facts.app)
        assertEquals(cache.controls(), facts.controls)
        assertEquals("Send", facts.controls!!.single().line)
    }

    @Test
    fun `another call's result is unchanged`() {
        assertEquals(CallToolResult(content = listOf(TextContent("[7] Send")), isError = false), call("read_screen", asks = false))
    }

    @Test
    fun `an action that did not look tells the app but not the controls`() {
        call("read_screen", asks = false)
        val facts = factsOf(call("press_key", asks = true))
        assertEquals(chat, facts.app)
        assertNull(facts.controls)
    }

    @Test
    fun `a failed call tells nothing`() {
        failing = true
        assertNull(call("read_screen", asks = true).meta)
    }
}
