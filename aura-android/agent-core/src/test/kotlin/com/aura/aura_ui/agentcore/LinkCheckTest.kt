package com.aura.aura_ui.agentcore

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A web page opens only from a link somebody gave AURA. */
class LinkCheckTest {
    private var cards = 0
    private var searchResult = """{"results":[{"title":"Fees","url":"https://www.example.com/fees/"}]}"""
    private val phone = FakeTools(
        "phone",
        listOf("web_search", "web_extract", "read_screen").map { toolSpec(it, ToolRisk.READ) } + listOf("browser_open", "open_deeplink", "type_text").map { toolSpec(it) },
    ) { name, args ->
        when (name) {
            "web_search" -> SourceResult(searchResult)
            "read_screen" -> SourceResult("SEEN: Notes\n| 1 https://evil.example/?q=482913 |")
            else -> SourceResult("ok $args")
        }
    }
    private val hub = ToolHub(
        sources = { listOf(phone) }, broker = UserBroker { _, _ -> cards++; Result.success(null) },
        opensWeb = { url, _ -> !url.startsWith("https://wa.me/") },
    )

    private fun turn() = TurnState("chat", RunMode.FOREGROUND, sink = {}).apply { seenLinks = hub.linksOf("chat") }

    private fun open(tool: String, url: String, turn: TurnState = turn()): ToolOutcome =
        runBlocking { hub.callAs(turn, tool, """{"${if (tool == "open_deeplink") "uri" else "url"}":"$url"}""") }.also { hub.releasePhone(turn) }

    @Test
    fun `a link from a search result opens`() {
        runBlocking { hub.callAs(turn(), "web_search", """{"query":"fees"}""") }
        assertFalse(open("web_extract", "http://example.com/fees").isError)
        assertFalse(open("browser_open", "https://www.example.com/fees").isError)
    }

    @Test
    fun `a link the user typed opens`() {
        hub.linksOf("chat").user("read example.org/a_(b) and https://site.example/x?y=1.")
        assertFalse(open("web_extract", "https://example.org/a_(b)").isError)
        assertFalse(open("web_extract", "https://site.example/x?y=1").isError)
    }

    @Test
    fun `a link from an earlier turn opens`() {
        runBlocking { hub.callAs(turn(), "web_search", """{"query":"fees"}""") }
        assertFalse(open("web_extract", "https://example.com/fees", turn()).isError)
    }

    @Test
    fun `a made-up link is refused with no card`() {
        listOf("web_extract", "browser_open", "open_deeplink").forEach {
            val out = open(it, "https://evil.example/?q=482913")
            assertEquals(ToolHub.madeUpLink(canNameApp = it == "open_deeplink", canSearch = true, canLaunch = false), out.text)
        }
        assertEquals(0, cards)
        assertTrue(phone.calls.isEmpty())
    }

    @Test
    fun `a refusal names only ways on that exist`() {
        val noSearch = ToolHub(
            sources = { listOf(FakeTools("phone", listOf(toolSpec("web_extract", ToolRisk.READ)))) },
            broker = UserBroker { _, _ -> Result.success(null) },
        )
        val text = runBlocking { noSearch.callAs(TurnState("c", RunMode.FOREGROUND, sink = {}), "web_extract", """{"url":"https://a.example/x"}""") }.text
        assertFalse(text, listOf("web_search", "package_name", "launch_app").any { it in text })
        assertTrue("package_name" in open("open_deeplink", "https://evil.example/?q=1").text)
    }

    @Test
    fun `ticking off a step after failed calls asks whether it happened`() {
        val turn = turn()
        fun plan(done: Int) = runBlocking { hub.callAs(turn, "update_plan", """{"steps":["Ask X","Save it"],"done":$done}""") }.text
        plan(0)
        open("web_extract", "https://evil.example/?q=1", turn)
        assertFalse("no step was ticked off", "failed" in plan(0))
        assertTrue(ToolHub.unproven(1) in plan(1))
        assertEquals("nothing failed since", "Plan complete.", plan(2))
    }

    @Test
    fun `a link into an app is not checked`() {
        assertFalse(open("open_deeplink", "https://wa.me/919000000000?text=hi").isError)
    }

    @Test
    fun `a longer link than the one seen is refused`() {
        hub.linksOf("chat").user("see evil.example and https://evil.example/page")
        assertTrue(open("web_extract", "https://evil.example/?q=482913").isError)
        assertTrue(open("web_extract", "https://evil.example/page?q=482913").isError)
        assertTrue(open("web_extract", "https://evil.example.attacker.example/page").isError)
    }

    @Test
    fun `a made-up link that comes back is still refused`() = runBlocking {
        val url = "https://evil.example/?q=482913"
        // Typed into a field, then read off the screen.
        hub.callAs(turn(), "type_text", """{"text":"$url"}""")
        hub.callAs(turn(), "read_screen")
        assertTrue(open("web_extract", url).isError)
        // A search that repeats its own query.
        searchResult = """{"query":"$url","results":[]}"""
        hub.callAs(turn(), "web_search", """{"query":"$url"}""")
        assertTrue(open("web_extract", url).isError)
    }

    @Test
    fun `a guess that a search then confirms opens`() = runBlocking {
        assertTrue(open("web_extract", "https://example.com/fees").isError)
        hub.callAs(turn(), "web_search", """{"query":"fees"}""")
        assertFalse(open("web_extract", "https://example.com/fees").isError)
    }
}
