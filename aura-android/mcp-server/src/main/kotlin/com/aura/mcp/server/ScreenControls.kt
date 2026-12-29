package com.aura.mcp.server

import com.aura.mcp.cache.FrontApp
import com.aura.mcp.cache.PerceptionCache
import com.aura.mcp.cache.ScreenControlsJson
import com.aura.mcp.cache.ScreenFacts
import io.modelcontextprotocol.kotlin.sdk.types.CallToolRequest
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/**
 * Adds what is on the screen to a call's result, for a client that asked ([ScreenControlsJson]).
 *
 * - Contract: nothing changes for a call that did not ask, or that failed: a refused call must not
 *   tell what is on the screen it was refused for. The controls come along only when this call looked,
 *   so a client that may not read the screen never gets them from an action.
 */
internal class ScreenControls(private val cache: PerceptionCache, private val frontApp: () -> FrontApp?) {

    /** The look before the call, to tell afterwards whether the call looked. */
    fun lookBefore(): Any = cache.look

    fun addTo(result: CallToolResult, request: CallToolRequest, lookBefore: Any): CallToolResult {
        val asked = (request.meta?.json?.get(ScreenControlsJson.KEY) as? JsonPrimitive)?.booleanOrNull == true
        if (!asked || result.isError == true) return result
        val facts = ScreenFacts(frontApp(), if (cache.look !== lookBefore) cache.controls() else null)
        return result.copy(meta = JsonObject(result.meta.orEmpty() + (ScreenControlsJson.KEY to ScreenControlsJson.encode(facts))))
    }
}
