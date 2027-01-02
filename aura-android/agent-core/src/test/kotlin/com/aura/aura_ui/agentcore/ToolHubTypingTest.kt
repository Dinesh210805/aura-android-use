package com.aura.aura_ui.agentcore

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Text on its way into a website, which can read it before anything is submitted. */
class ToolHubTypingTest {
    private var site = "shop.example"
    private val browser = FakeTools("phone", listOf(toolSpec("browser_read", ToolRisk.READ), toolSpec("browser_act"), toolSpec("type_text"), toolSpec("edit_text"))) { tool, _ ->
        if (tool == "edit_text") SourceResult("""{"success":true,"field_text":"Meet on Friday\nBob"}""") else SourceResult("""{"generation":1,"url":"https://$site/form","title":"Form","text":"Address","elements":[{"el_id":1,"role":"textbox","label":"Address"}]}""")
    }
    private val cards = mutableListOf<String>()
    private val options = mutableListOf<List<String>>()
    private val turn = TurnState("t", RunMode.FOREGROUND, sink = {})
    private val address = "14 Lake View Road"

    /** [private] is the checker's word on any text; null is no answer. */
    private fun hub(answer: String?, private: String? = "YES", mode: ApprovalMode = ApprovalMode.ASK, inBrowser: Boolean = false) = ToolHub(
        sources = { listOf(browser) },
        broker = UserBroker { _, card -> cards += card.question; options += card.options; Result.success(answer) },
        effects = EffectCheck({ system, _ -> if (system == EffectCheck.PRIVATE_SYSTEM) private else """{"pressed":"none","others":{},"depends":[]}""" }),
        settings = { SafetySettings(mode) },
        appLabel = { "Chrome" },
        browserInFront = { inBrowser },
    )

    /** Reads the page, then types [text] into it. True when it ran. */
    private fun ToolHub.typeOnPage(text: String = address): Boolean = runBlocking {
        callAs(turn, "browser_read")
        !callAs(turn, "browser_act", """{"action":"type","el_id":1,"value":"$text"}""").isError
    }

    @Test
    fun `text from the screen asks before it goes into a page`() {
        assertFalse(hub("Cancel").typeOnPage())
        assertEquals("Type this into shop.example?\n\n\u201C$address\u201D", cards.single())
        assertEquals(listOf("Allow", "Allow all on this site", "Cancel"), options.single())
        assertTrue(hub("Allow").typeOnPage())
    }

    @Test
    fun `an edit in a browser asks like typing does, and a paste is refused`() = runBlocking {
        val hub = hub("Cancel", inBrowser = true)
        assertTrue(hub.callAs(turn, "edit_text", """{"action":"insert","text":"$address"}""").isError)
        assertEquals(1, cards.size)
        assertTrue("clipboard" in hub.callAs(turn, "edit_text", """{"action":"paste"}""").text)
        assertEquals("a refused paste shows no card", 1, cards.size)
        assertEquals(0, browser.calls.size)
        assertFalse(hub("Cancel").callAs(turn, "edit_text", """{"action":"paste"}""").isError)
    }

    @Test
    fun `after an edit the card of the next press shows the whole field`() = runBlocking {
        hub(null).callAs(turn, "edit_text", """{"action":"replace","find":"Monday","text":"Friday"}""")
        assertEquals("Meet on Friday\nBob", turn.lastTyped)
    }

    @Test
    fun `an option to select asks too, because the page gets it`() {
        val hub = hub("Cancel")
        runBlocking { hub.callAs(turn, "browser_read") }
        assertTrue(runBlocking { hub.callAs(turn, "browser_act", """{"action":"select","el_id":1,"value":"$address"}""") }.isError)
        assertEquals(1, cards.size)
        assertEquals(1, browser.calls.size)
    }

    @Test
    fun `the user's own words never ask`() {
        turn.heard("my address is 14 lake  view road, fill it in")
        assertTrue(hub(null).typeOnPage())
        assertEquals(0, cards.size)
        // AURA's own question is not the user's words.
        turn.heard("yes", "Shall I use 9 Hill Street?")
        assertFalse(hub(null).typeOnPage("9 Hill Street"))
        // Nor is a piece of one of their numbers.
        assertFalse(turn.userSaid("4"))
        assertTrue(turn.userSaid("14"))
    }

    @Test
    fun `a phrase the checker calls harmless runs`() {
        assertTrue(hub(null, private = "NO").typeOnPage("wireless earbuds"))
        assertEquals(0, cards.size)
    }

    @Test
    fun `no answer from the checker asks`() {
        listOf(null, "maybe", "").forEach { assertFalse(hub(null, private = it).typeOnPage()) }
        assertEquals(3, cards.size)
    }

    @Test
    fun `allow all on this site covers that site only`() {
        val hub = hub("Allow all on this site")
        assertTrue(hub.typeOnPage() && hub.typeOnPage("9876543210"))
        assertEquals(1, cards.size)
        // It is not "Send all", and it moves along with the task.
        assertFalse(turn.sendAll)
        assertTrue("shop.example" in TurnState("t", RunMode.FOREGROUND, sink = {}).apply { continueFrom(turn) }.typingAllowed)
        site = "other.example"
        hub.typeOnPage()
        assertEquals(2, cards.size)
    }

    @Test
    fun `bypass types without asking`() {
        assertTrue(hub(null, mode = ApprovalMode.BYPASS).typeOnPage())
        assertEquals(0, cards.size)
    }

    @Test
    fun `typing in a browser app asks for each text, and in another app never`() {
        fun type(hub: ToolHub) = runBlocking { !hub.callAs(turn, "type_text", """{"text":"$address"}""").isError }
        assertTrue(type(hub(null)))
        assertEquals(0, cards.size)
        repeat(2) { assertTrue(type(hub("Allow", inBrowser = true))) }
        assertEquals(2, cards.size)
        assertTrue(cards.first(), cards.first().startsWith("Type this into Chrome?"))
        assertEquals(listOf("Allow", "Cancel"), options.first())
    }
}
