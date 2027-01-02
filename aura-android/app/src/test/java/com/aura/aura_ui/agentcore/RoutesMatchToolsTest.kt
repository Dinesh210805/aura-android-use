package com.aura.aura_ui.agentcore

import com.aura.mcp.server.McpToolScopes
import com.aura.mcp.tools.SystemIntentPlanner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The routes promise only what the tools do. */
class RoutesMatchToolsTest {
    private val routes = SystemPrompt.build(profile = null, toolsetMenu = "", host = Host.PHONE).substringAfter("<routes>").substringBefore("</routes>")

    private val everyday = mapOf(
        "set_alarm" to "an alarm", "set_timer" to "a timer", "dial" to "a call", "compose_sms" to "a text message",
        "compose_email" to "an email draft", "add_calendar_event" to "a calendar event", "navigate" to "directions",
        "open_settings" to "a settings page", "go_home" to "the home screen", "share_text" to "handing text to an app",
    )

    @Test
    fun `every action Android does itself is in the system_intent route, and nothing else is`() {
        assertEquals(SystemIntentPlanner.SUPPORTED_ACTIONS.toSet() - "show_alarms", everyday.keys)
        val route = routes.lines().first { "system_intent, for" in it }
        everyday.values.forEach { assertTrue("$it is missing in: $route", it in route) }
        assertEquals(everyday.size, route.substringAfter("itself: ").split(", ").size)
    }

    @Test
    fun `every tool the routes name exists`() {
        val own = setOf("find_tools", "web_extract")
        Regex("\\b[a-z]+(?:_[a-z]+)+\\b").findAll(routes).map { it.value }.toSet().minus(own).forEach {
            assertTrue("$it is no phone tool", it in McpToolScopes.toolScopeMap)
        }
    }
}
