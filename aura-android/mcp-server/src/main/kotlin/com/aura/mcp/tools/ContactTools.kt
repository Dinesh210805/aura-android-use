package com.aura.mcp.tools

import com.aura.mcp.bridge.ContactResolution
import com.aura.mcp.bridge.ContactsBridge
import com.aura.mcp.server.scopedTool
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import io.modelcontextprotocol.kotlin.sdk.types.ToolSchema
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * `resolve_contact`: a contact by name or by number, on the phone.
 *
 * This closes the loop that `system_intent` opens: dial/SMS demand a real
 * number and tell the agent to "resolve contact names to a number first" —
 * this is the tool that does it. READ scope: pure inspection, no device
 * mutation. The name arg and the resulting number are PII — the tool is
 * read-only in PathStepSanitizer so neither ever enters learnings.
 */
internal fun Server.registerContactTools(bridge: ContactsBridge) {
    scopedTool(
        name = "resolve_contact",
        description = "Find a contact on the phone, by name or by phone number: a name gives the number, a number gives " +
            "the name. Handles misspellings and partial names. phone_number comes back in international form, ready for " +
            "a call, a message or a chat app's link. status: auto (one match, use it), disambiguate (ask the user which), " +
            "none, permission_denied. Never say or save a number unless the user asked for it.",
        inputSchema = ToolSchema(
            properties = JsonObject(
                mapOf(
                    "name" to stringSchema(
                        "The name as the user said it, or a phone number.",
                    ),
                ),
            ),
            required = listOf("name"),
        ),
    ) { request ->
        val name = request.arguments?.stringArg("name")?.trim()
        if (name.isNullOrEmpty()) {
            return@scopedTool errorResult("resolve_contact requires a non-empty 'name'")
        }

        val byNumber = looksLikeNumber(name)
        val r = if (byNumber) bridge.resolveNumber(name) else bridge.resolveContact(name)
        val payload = buildJsonObject {
            put("status", r.status)
            r.number?.let { put("phone_number", it) }
            put(
                "candidates",
                buildJsonArray {
                    for (c in r.candidates) {
                        add(
                            buildJsonObject {
                                put("contact_id", c.contactId)
                                put("display_name", c.displayName)
                                put("phone_number", c.phoneNumber)
                                put("score", c.score)
                            },
                        )
                    }
                },
            )
            put("next_step", nextStep(r.status, byNumber))
        }
        CallToolResult(
            content = listOf(TextContent(payload.toString())),
            isError = r.status == ContactResolution.STATUS_PERMISSION_DENIED && !byNumber,
        )
    }
}

/** Five digits or more and nothing but what people write between digits. */
internal fun looksLikeNumber(text: String): Boolean =
    text.count(Char::isDigit) >= 5 && text.all { it.isDigit() || it in "+()-. \u00a0" }

private fun nextStep(status: String, byNumber: Boolean): String = when {
    status == ContactResolution.STATUS_PERMISSION_DENIED && byNumber ->
        "AURA may not read contacts, so the name is unknown. phone_number can still be used."
    status == ContactResolution.STATUS_PERMISSION_DENIED ->
        "Tell the user AURA needs Contacts permission (Settings > Apps > AURA > Permissions > Contacts), then stop."
    status == ContactResolution.STATUS_NONE && byNumber ->
        "Nobody is saved under this number. Say so, or use phone_number as it is."
    byNumber -> "This is who the number belongs to. Several names mean the number is saved more than once."
    status == ContactResolution.STATUS_AUTO ->
        "Use candidates[0].phone_number directly in system_intent or a chat app's link. Do not read it aloud."
    status == ContactResolution.STATUS_DISAMBIGUATE ->
        "Ask the user which of these contacts they meant (say the names only, never the numbers), then use that candidate's phone_number."
    else -> "No contact matched. Ask the user for the number or the exact name, then retry."
}
