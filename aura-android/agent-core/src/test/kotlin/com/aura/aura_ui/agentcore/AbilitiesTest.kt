package com.aura.aura_ui.agentcore

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject

class AbilitiesTest {
    private class Service(override val id: String, override val label: String, private val specs: List<ToolSpec>, override val trouble: String? = null) : ToolSource {
        override suspend fun list() = if (trouble != null && specs.isEmpty()) error("down") else specs
        override suspend fun call(name: String, args: JsonObject, turn: TurnState) = SourceResult("ok")
    }

    private fun connector(id: String, vararg tools: String) = tools.map { toolSpec("${id}__$it", ToolRisk.READ, ToolOrigin.CONNECTOR, id) }

    private val phone = FakeTools("phone", listOf(toolSpec("resolve_contact"), toolSpec("tap", toolset = ToolHub.SCREEN), toolSpec("volume", toolset = "phone")))

    @Test
    fun `a service added between two looks shows up by itself`() = runBlocking {
        val sources = mutableListOf<ToolSource>(phone)
        val apps = mutableMapOf<String, List<String>>()
        val hub = ToolHub(sources = { sources }, broker = UserBroker(), toolsetApps = { apps[it].orEmpty() })
        hub.refresh()
        assertTrue("Connected services: none." in hub.abilities())
        assertTrue("resolve contact" in hub.abilities())
        assertFalse("find tools" in hub.abilities(), "the agent's own bookkeeping is not an ability")

        sources += Service("composio", "Composio", connector("composio", "COMPOSIO_MULTI_EXECUTE_TOOL"))
        apps["composio"] = listOf("Gmail", "Notion")
        hub.refresh()
        assertTrue("- Composio; signed in: Gmail, Notion" in hub.abilities(), hub.abilities())
        assertTrue("composio: composio__COMPOSIO_MULTI_EXECUTE_TOOL (signed in: Gmail, Notion)" in hub.toolsetMenu(), hub.toolsetMenu())
    }

    @Test
    fun `a service that is down or waits for the user says so`() = runBlocking {
        val down = Service("linear", "Linear", emptyList(), "not answering now")
        val waiting = Service("notion", "Notion", connector("notion", "search"), "1 tool changed")
        val hub = ToolHub(sources = { listOf(phone, down, waiting) }, broker = UserBroker())
        hub.refresh()
        assertTrue("linear: [not answering now]" in hub.toolsetMenu(), hub.toolsetMenu())
        assertTrue("notion: notion__search [1 tool changed]" in hub.toolsetMenu())
        assertTrue("- Linear; not answering now" in hub.abilities(), hub.abilities())
    }

    @Test
    fun `a big service costs one short line that says what it is about`() {
        val tools = (1..20).flatMap { connector("github", "create_issue_$it", "list_repositories_$it") }.toList()
        val menu = Abilities.menu(listOf(Abilities.Group("github", "GitHub", tools)))
        assertEquals(1, menu.lines().size)
        assertTrue(menu.length < 300)
        assertTrue("40 tools" in menu && "issue" in menu && "repositories" in menu, menu)
    }
}
