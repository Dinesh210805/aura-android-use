package com.aura.aura_ui.agentcore

import io.modelcontextprotocol.kotlin.sdk.types.Tool
import io.modelcontextprotocol.kotlin.sdk.types.ToolAnnotations
import io.modelcontextprotocol.kotlin.sdk.types.ToolSchema
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectorRiskTest {
    private fun tool(name: String, annotations: ToolAnnotations? = null) =
        Tool(name = name, inputSchema = ToolSchema(), description = "", annotations = annotations)

    @Test
    fun `a tool that declares nothing is left to the checker`() {
        assertEquals(ToolRisk.READ, ConnectorRisk.of(tool("anything", ToolAnnotations(readOnlyHint = true))))
        assertEquals(ToolRisk.COMMIT, ConnectorRisk.of(tool("create_label", ToolAnnotations(readOnlyHint = false, destructiveHint = false))))
        assertEquals(ToolRisk.COMMIT, ConnectorRisk.of(tool("list_things", ToolAnnotations(readOnlyHint = false))))
        assertEquals(ToolRisk.COMMIT, ConnectorRisk.of(tool("list_issues")))
        assertEquals(ToolRisk.COMMIT, ConnectorRisk.of(tool("create_issue")))
    }

    @Test
    fun `a server's own word that a tool writes is kept`() {
        assertTrue(ConnectorRisk.declaresWrite(tool("sync", ToolAnnotations(readOnlyHint = false))))
        assertTrue(ConnectorRisk.declaresWrite(tool("sync", ToolAnnotations(destructiveHint = true))))
        assertFalse(ConnectorRisk.declaresWrite(tool("sync")))
        assertFalse(ConnectorRisk.declaresWrite(tool("sync", ToolAnnotations(readOnlyHint = true))))
        assertFalse(ConnectorRisk.declaresWrite(tool("COMPOSIO_MULTI_EXECUTE_TOOL", ToolAnnotations(readOnlyHint = false, destructiveHint = true))))
    }

    @Test
    fun `a Composio call is checked by the app tools it runs, and its own lookups are reads`() {
        fun call(vararg slugs: String) = Json.parseToJsonElement(
            """{"tools":[${slugs.joinToString { """{"tool_slug":"$it","arguments":{}}""" }}]}""",
        ) as JsonObject
        assertEquals(ToolRisk.COMMIT, ConnectorRisk.of(tool("COMPOSIO_MULTI_EXECUTE_TOOL", ToolAnnotations(readOnlyHint = true))))
        assertEquals(listOf("GMAIL_FETCH_EMAILS", "GMAIL_SEND_EMAIL"), ConnectorRisk.slugs(call("GMAIL_FETCH_EMAILS", "GMAIL_SEND_EMAIL")))
        assertEquals(ToolRisk.READ, ConnectorRisk.of(tool("COMPOSIO_SEARCH_TOOLS")))
    }
}
