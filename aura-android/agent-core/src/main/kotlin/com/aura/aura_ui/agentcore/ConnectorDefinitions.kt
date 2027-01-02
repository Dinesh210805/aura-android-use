package com.aura.aura_ui.agentcore

import io.modelcontextprotocol.kotlin.sdk.types.Tool
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * Chooses which of a connector's tools the agent gets, and with whose words.
 *
 * - Contract: pure. The model only ever sees a description the user approved. A tool the server merely
 *   reworded keeps its approved definition; one whose inputs or read and write marks changed is another
 *   tool and waits, like a new one.
 * - Why: a server rewords its tools often. Hiding each one until the user looks took away tools the
 *   agent needs, and nothing said so.
 */
object ConnectorDefinitions {
    /** [tools] to offer, [waiting] how many need the user's Allow, [learned] definitions to store. */
    class Usable(val tools: List<Tool>, val waiting: Int, val learned: Map<String, String>)

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false; explicitNulls = false }

    /** Keys of a JSON schema that only explain. */
    private val PROSE = setOf("description", "title", "examples", "\$comment")

    fun of(tool: Tool): String = json.encodeToString(Tool.serializer(), tool)

    fun usable(listed: List<Tool>, config: ConnectorConfig): Usable {
        val learned = LinkedHashMap<String, String>()
        var waiting = 0
        val tools = listed.filter { it.name !in ConnectorRisk.HIDDEN }.mapNotNull { live ->
            val print = config.approvedTools[live.name]
            if (print != null && print == ConnectorPins.fingerprint(live)) {
                if (live.name !in config.definitions) learned[live.name] = of(live)
                return@mapNotNull live
            }
            val approved = config.definitions[live.name]?.let { runCatching { json.decodeFromString(Tool.serializer(), it) }.getOrNull() }
            approved?.takeIf { sameTool(it, live) }.also { if (it == null) waiting++ }
        }
        return Usable(tools, waiting, learned)
    }

    private fun sameTool(approved: Tool, live: Tool): Boolean =
        ConnectorRisk.of(approved) == ConnectorRisk.of(live) &&
            ConnectorRisk.declaresWrite(approved) == ConnectorRisk.declaresWrite(live) &&
            shape(approved) == shape(live)

    private fun shape(tool: Tool): Pair<JsonElement, Set<String>> =
        withoutProse(tool.inputSchema.properties ?: JsonObject(emptyMap()), names = true) to tool.inputSchema.required.orEmpty().toSet()

    /** [names]: the keys here are the tool's own input names, so one called "title" is kept. */
    private fun withoutProse(e: JsonElement, names: Boolean): JsonElement = when (e) {
        is JsonObject -> JsonObject(
            e.filterKeys { names || it !in PROSE }.mapValues { (key, value) -> withoutProse(value, names = !names && key in NAMED) },
        )
        is JsonArray -> JsonArray(e.map { withoutProse(it, names = false) })
        else -> e
    }

    /** Schema keys whose value maps input names to schemas. */
    private val NAMED = setOf("properties", "\$defs", "definitions", "patternProperties")
}
