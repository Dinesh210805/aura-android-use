package com.aura.aura_ui.agentcore

import io.modelcontextprotocol.kotlin.sdk.types.Tool
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * How risky a connector tool is, from what its server declares.
 *
 * - Contract: a tool its server marks `readOnlyHint` is [ToolRisk.READ] and runs unchecked. Every
 *   other tool is [ToolRisk.COMMIT], so `EffectCheck` says at each call what it does, from its name
 *   and values. No name is guessed at here.
 * - Composio's own meta-tools are that service's protocol: a `COMPOSIO_MULTI_EXECUTE_TOOL` call runs
 *   app tools named by slug ([slugs], `GMAIL_SEND_EMAIL`), and each one is checked. Code-running
 *   tools ([HIDDEN]) are never offered: they reach the user's accounts with no per-action check.
 */
object ConnectorRisk {
    /** Tools that run arbitrary code on the provider's side; never listed. */
    val HIDDEN = setOf("COMPOSIO_REMOTE_WORKBENCH", "COMPOSIO_REMOTE_BASH_TOOL")

    /** Tools that run other tools named in their arguments. */
    private val META_EXECUTE = setOf("COMPOSIO_MULTI_EXECUTE_TOOL", "COMPOSIO_EXECUTE_TOOL")

    /**
     * Composio tools that change nothing in the user's accounts. `MANAGE_CONNECTIONS` only returns
     * a sign-in link: the user approves on the provider's own page, so a card before it is noise.
     */
    private val META_READ = setOf("COMPOSIO_SEARCH_TOOLS", "COMPOSIO_GET_TOOL_SCHEMAS", "COMPOSIO_WAIT_FOR_CONNECTIONS", "COMPOSIO_MANAGE_CONNECTIONS")

    fun of(tool: Tool): ToolRisk = when {
        tool.name in META_READ -> ToolRisk.READ
        tool.name in META_EXECUTE -> ToolRisk.COMMIT
        tool.annotations?.readOnlyHint == true -> ToolRisk.READ
        else -> ToolRisk.COMMIT
    }

    /**
     * True when the server itself says [tool] changes something, so no answer of the checker can make
     * it a read. Not for a tool that runs others: its label says nothing about the one it runs.
     */
    fun declaresWrite(tool: Tool): Boolean = tool.name !in META_READ && tool.name !in META_EXECUTE &&
        (tool.annotations?.readOnlyHint == false || tool.annotations?.destructiveHint == true) && tool.annotations?.readOnlyHint != true

    /** True for a Composio tool that returns only its own catalog or a sign-in link, never app data. */
    fun isCatalog(tool: String): Boolean = tool in META_READ

    /** True for a tool that runs the app tools named in its arguments. */
    fun isMeta(tool: String): Boolean = tool in META_EXECUTE

    /** Every `tool_slug` value anywhere in the arguments. */
    internal fun slugs(args: JsonObject): List<String> {
        val out = mutableListOf<String>()
        fun walk(e: JsonElement) {
            when (e) {
                is JsonObject -> e.forEach { (k, v) ->
                    if (k == "tool_slug" || k == "slug") (v as? JsonPrimitive)?.contentOrNull?.let(out::add) else walk(v)
                }
                is JsonArray -> e.forEach(::walk)
                else -> Unit
            }
        }
        walk(args)
        return out
    }
}
