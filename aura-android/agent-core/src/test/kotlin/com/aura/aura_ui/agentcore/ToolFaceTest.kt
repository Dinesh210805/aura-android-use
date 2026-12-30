package com.aura.aura_ui.agentcore

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ToolFaceTest {
    @Test
    fun `a Composio call shows the service it reaches`() {
        val face = ToolFace.of("composio__COMPOSIO_MULTI_EXECUTE_TOOL", """{"tools":[{"tool_slug":"GMAIL_FETCH_EMAILS","arguments":{"query":"secret"}}]}""")
        assertEquals("Gmail · fetch emails", face.title)
        assertEquals("gmail", face.service)
        assertFalse(face.takesScreen)
    }

    @Test
    fun `a connector added later needs no line here`() {
        val face = ToolFace.of("acme_crm__create-deal", "{}")
        assertEquals("Acme crm · create deal", face.title)
        assertEquals("acme_crm", face.service)
    }

    @Test
    fun `several actions in one call are counted`() {
        val face = ToolFace.of("composio__COMPOSIO_MULTI_EXECUTE_TOOL", """{"tools":[{"tool_slug":"GMAIL_FETCH_EMAILS"},{"tool_slug":"GITHUB_LIST_ISSUES"}]}""")
        assertEquals("Gmail · fetch emails +1", face.title)
    }

    @Test
    fun `an app the call names is kept, and cut arguments do no harm`() {
        assertEquals("WhatsApp", ToolFace.of("open_deeplink", """{"uri":"https://wa.me/1","app_name":"WhatsApp"}""").app)
        assertNull(ToolFace.of("launch_app", """{"app_name":"Wha""").app)
        assertEquals("Brand new tool", ToolFace.of("brand_new_tool", "{}").title)
    }

    @Test
    fun `only gestures drive the screen`() {
        listOf("composio__COMPOSIO_MULTI_EXECUTE_TOOL", "find_tools", "load_toolset", "web_search", "read_screen", "launch_app", "never_heard_of")
            .forEach { assertFalse(PhoneTools.drivesScreen(it), it) }
        listOf("tap", "type_text", "edit_text", "press_key", "browser_act").forEach { assertTrue(PhoneTools.drivesScreen(it), it) }
    }

    @Test
    fun `opening something takes the screen, a silent alarm does not`() {
        assertTrue(ToolFace.of("launch_app", "{}").takesScreen)
        assertTrue(ToolFace.of("system_intent", """{"action":"dial"}""").takesScreen)
        assertFalse(ToolFace.of("system_intent", """{"action":"set_alarm"}""").takesScreen)
        assertFalse(ToolFace.of("notion__search", "{}").takesScreen)
    }
}
