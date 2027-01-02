package com.aura.aura_ui.agentcore

import ai.koog.agents.core.tools.ToolDescriptor
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** `find_tools` ranking, and what a big connector costs the prompt before and after `load_tools`. */
class ToolSearchTest {
    private fun spec(name: String, description: String, toolset: String = "gws") = ToolSpec(
        ToolDescriptor(name, description, emptyList(), emptyList()), ToolRisk.READ, ToolOrigin.CONNECTOR, toolset, Origin.CONNECTOR,
    )

    private val big = (1..30).map { spec("gws__DOCS_TOOL_$it", "Edits a document, part $it.") } + listOf(
        spec("gws__GMAIL_SEND_EMAIL", "Send an email to one or more recipients."),
        spec("gws__GMAIL_FETCH_EMAILS", "Fetch emails from the inbox."),
        spec("gws__GOOGLECALENDAR_CREATE_EVENT", "Create a calendar event."),
    )

    @Test
    fun `the query's words rank name matches first`() {
        val hits = ToolSearch.rank("send email", big)
        assertEquals("gws__GMAIL_SEND_EMAIL", hits.first().spec.name)
        assertTrue(hits.size <= ToolSearch.MAX_HITS)
        assertTrue(ToolSearch.rank("", big).isEmpty())
        assertEquals("Open an app (e.g. Maps)", ToolSearch.hint("Open an app (e.g. Maps). Then more."))
        assertEquals("Send an email to one or more recipients", ToolSearch.hint("Send an email to one or more recipients. Supports cc."))
    }

    @Test
    fun `a big connector is a count in the menu, and load_tools appends one schema`() = runBlocking {
        val source = object : ToolSource {
            override val id = "gws"
            override suspend fun list() = big
            override suspend fun call(name: String, args: JsonObject, turn: TurnState) = SourceResult("ok")
        }
        val hub = ToolHub(sources = { listOf(source) }, broker = UserBroker())
        hub.refresh()
        assertTrue(hub.toolsetMenu(), "gws: 33 tools; search them with find_tools" in hub.toolsetMenu())
        val turn = TurnState("t", RunMode.FOREGROUND, sink = {})
        val before = hub.visible(turn).map { it.name }
        assertFalse(before.any { it.startsWith("gws__") })
        turn.loadTool("gws__GMAIL_SEND_EMAIL")
        val after = hub.visible(turn).map { it.name }
        assertEquals(before, after.dropLast(1))
        assertEquals("gws__GMAIL_SEND_EMAIL", after.last())
    }

    private fun phone(name: String, description: String, toolset: String = ToolHub.CORE) =
        ToolSpec(ToolDescriptor(name, description, emptyList(), emptyList()), ToolRisk.READ, ToolOrigin.PHONE, toolset, null)

    private val phoneTools = listOf(
        phone("resolve_contact", "Find a contact on the phone, by name or by number."),
        phone("launch_app", "Open an app on the phone."),
        phone("tap", "Tap the element on the screen.", ToolHub.SCREEN),
        phone("volume", "Change the volume of the phone.", "phone"),
    )

    private val composio = listOf(
        "COMPOSIO_SEARCH_TOOLS" to "Find the action for a use case.",
        "COMPOSIO_MULTI_EXECUTE_TOOL" to "Run actions.",
        "COMPOSIO_SUBMIT_FEEDBACK" to "Tell us what you think.",
    ).map { (name, description) -> spec("composio__$name", description, "composio") }

    private fun find(query: String): Pair<String, List<String>> = runBlocking {
        val hub = ToolHub(
            sources = { listOf(FakeTools("phone", phoneTools), FakeTools("composio", composio)) },
            broker = UserBroker(),
            toolsetApps = { if (it == "composio") listOf("Gmail", "Google Calendar") else emptyList() },
        )
        val turn = TurnState("t", RunMode.FOREGROUND, sink = {})
        val said = hub.callAs(turn, "find_tools", """{"query":"$query"}""").text
        said to hub.visible(turn).map { it.name }
    }

    @Test
    fun `a tool the agent already has is an answer too`() {
        listOf("search contacts", "contacts", "contact name for a number").forEach { query ->
            val (said, _) = find(query)
            assertTrue(said, said.startsWith("Already callable:\nresolve_contact"))
        }
    }

    @Test
    fun `naming a signed-in app loads the way into it, and nothing else of it`() {
        val (said, callable) = find("gmail today's emails")
        assertTrue(said, "composio__COMPOSIO_SEARCH_TOOLS" in callable && "composio__COMPOSIO_MULTI_EXECUTE_TOOL" in callable)
        assertFalse("composio__COMPOSIO_SUBMIT_FEEDBACK" in callable)
    }

    @Test
    fun `a search never takes the screen, and a miss shows what there is`() {
        val (said, callable) = find("tap the element")
        assertTrue(said, "load_toolset(\"screen\")" in said)
        assertFalse("tap" in callable)
        assertTrue("signed in: Gmail, Google Calendar" in find("unicorn").first)
    }

    @Test
    fun `a common word is no reason to pick a tool`() {
        assertEquals("volume", ToolSearch.rank("the volume of the phone", phoneTools).first().spec.name)
        assertTrue(ToolSearch.same("contacts", "contact") && ToolSearch.same("send", "sending"))
        assertFalse(ToolSearch.same("cat", "category") || ToolSearch.same("mail", "mailchimp"))
    }
}
