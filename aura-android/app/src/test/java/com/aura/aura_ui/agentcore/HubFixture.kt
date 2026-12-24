package com.aura.aura_ui.agentcore

import ai.koog.agents.core.tools.Tool
import ai.koog.agents.core.tools.ToolDescriptor
import ai.koog.serialization.JSONObject
import ai.koog.serialization.kotlinx.toKoogJSONObject
import com.aura.mcp.bridge.BBox
import com.aura.mcp.cache.ScreenControl
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** A control on a fake screen; every 100 px row holds one. */
fun control(id: Int, label: String?, interactive: Boolean = true, focused: Boolean = false, editable: Boolean = false, bounds: BBox = BBox(0, id * 100, 1000, id * 100 + 99)) = ScreenControl(
    somId = id, line = label ?: "ImageButton, bottom right", named = label != null, interactive = interactive,
    focused = focused, editable = editable, bounds = bounds,
)

/** Tools that record what reached them; [replies] is what each one returns. */
class FakeTools(override val id: String, private val specs: List<ToolSpec>, private val replies: (String, JsonObject) -> SourceResult = { _, _ -> SourceResult("done") }) : ToolSource {
    val calls = mutableListOf<Pair<String, JsonObject>>()
    override suspend fun list() = specs
    override suspend fun call(name: String, args: JsonObject, turn: TurnState): SourceResult {
        calls += name to args
        return replies(name, args)
    }
}

fun toolSpec(name: String, risk: ToolRisk = ToolRisk.ACT, origin: ToolOrigin = ToolOrigin.PHONE, toolset: String = ToolHub.CORE) =
    ToolSpec(ToolDescriptor(name, name, emptyList(), emptyList()), risk, origin, toolset, null)

/** Calls [name] through the hub's gate, as the model would. */
suspend fun ToolHub.callAs(turn: TurnState, name: String, args: String = "{}"): ToolOutcome {
    refresh()
    @Suppress("UNCHECKED_CAST")
    val tool = registry(turn).getTool(name) as Tool<JSONObject, ToolOutcome>
    return tool.execute((Json.parseToJsonElement(args) as JsonObject).toKoogJSONObject())
}
