package com.aura.aura_ui.agentcore

import com.aura.mcp.bridge.BBox
import com.aura.mcp.cache.ScreenControl
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the checker is shown for each kind of press, and that the agent's own word is taken off the call. */
class ToolHubEffectTest {
    private val screen = listOf(control(1, "Back"), control(2, "Send"), control(3, null), control(4, "Message", focused = true, editable = true), control(5, "Joyboy", interactive = false), control(6, "Wi-Fi"))

    private fun args(json: String) = Json.parseToJsonElement(json) as JsonObject
    private fun press(tool: String, json: String = "{}", controls: List<ScreenControl> = screen): Press =
        (Presses.onScreen(tool, args(json), controls, "WhatsApp", "com.whatsapp") as Presses.Built.Check).presses.single()

    @Test
    fun `a tap is the control's label, with the rest of the screen around it`() {
        val p = press("tap", """{"som_id":2}""")
        assertEquals(Press("WhatsApp", "Send", "com.whatsapp", words = "Joyboy", lines = listOf("Back", "Wi-Fi")), p)
        assertEquals("Long press: Send", press("tap", """{"som_id":2,"style":"long"}""").pressed)
        assertEquals("Double tap: Send", press("tap", """{"som_id":2,"style":"double"}""").pressed)
    }

    @Test
    fun `the control judged is the one the phone server taps`() {
        // The server's intArg rounds; so must this.
        assertEquals("ImageButton, bottom right", press("tap", """{"som_id":2.6}""").pressed)
        assertEquals("Send", press("tap", """{"som_id":"2"}""").pressed)
    }

    @Test
    fun `an unlabelled control is its type and place and is marked unnamed`() {
        val p = press("tap", """{"som_id":3}""")
        assertEquals("ImageButton, bottom right", p.pressed)
        assertFalse(p.named)
    }

    @Test
    fun `Enter names the focused field`() {
        assertEquals("Enter key, in the field Message", press("press_enter").pressed)
        val none = press("press_enter", controls = listOf(control(1, "Back")))
        assertEquals("Enter key", none.pressed)
        assertFalse(none.named)
    }

    @Test
    fun `a swipe names what the finger starts on, and a drawing every place it comes down`() {
        assertEquals("Swipe right: Send", press("swipe", """{"som_id":2,"direction":"right"}""").pressed)
        assertEquals("Swipe a finger: Send", press("swipe", """{"x1":10,"y1":250,"x2":900,"y2":250}""").pressed)
        val drawing = Presses.onScreen("swipe", args("""{"strokes":[[[10,150]],[[10,250]]]}"""), screen, "WhatsApp", null) as Presses.Built.Check
        assertEquals(listOf("Back", "Send"), drawing.presses.map { it.pressed })
        val across = Presses.onScreen("swipe", args("""{"strokes":[[[10,150],[90,150]]]}"""), screen, "WhatsApp", null) as Presses.Built.Check
        assertEquals("Swipe a finger: Back", across.presses.single().pressed)
    }

    @Test
    fun `typing and focusing a field are harmless, a switch is a press`() {
        fun built(tool: String, json: String) = Presses.onScreen(tool, args(json), screen, "WhatsApp", null)
        assertEquals(Presses.Built.Harmless, built("set_value", """{"som_id":4,"value":"hi"}"""))
        assertEquals(Presses.Built.Harmless, built("tap", """{"som_id":4}"""))
        assertEquals("Turn on: Wi-Fi", press("set_value", """{"som_id":6,"value":"on"}""").pressed)
        assertEquals(Presses.Built.Unknown, built("tap", """{"som_id":99}"""))
    }

    @Test
    fun `a control inside the target is judged where the finger lands`() {
        val row = listOf(control(1, "Order 12", bounds = BBox(0, 0, 1000, 200)), control(2, "Pay", bounds = BBox(400, 50, 600, 150)), control(3, "Details", bounds = BBox(0, 0, 100, 50)))
        val tap = Presses.onScreen("tap", args("""{"som_id":1}"""), row, "Shop", null) as Presses.Built.Check
        assertEquals(listOf("Order 12", "Pay"), tap.presses.map { it.pressed })
        // Strokes inside an element are fractions of it.
        val stroke = Presses.onScreen("swipe", args("""{"som_id":1,"strokes":[[[0.5,0.5]]]}"""), row, "Shop", null) as Presses.Built.Check
        assertEquals("Pay", stroke.presses.single().pressed)
    }

    @Test
    fun `typing onto something that is not a field is the tap it would make`() {
        assertEquals("Send", press("type_text", """{"som_id":2,"text":"hi"}""").pressed)
        assertEquals(Presses.Built.Harmless, Presses.onScreen("type_text", args("""{"som_id":4,"text":"hi"}"""), screen, "WhatsApp", null))
        assertEquals(Presses.Built.Harmless, Presses.onScreen("type_text", args("""{"text":"hi"}"""), screen, "WhatsApp", null))
    }

    private val page = args("""{"generation":4,"url":"https://shop.example/cart?s=1#top","title":"Cart","text":"Total 499","elements":[{"el_id":1,"role":"button","label":"Pay"},{"el_id":2,"role":"textbox","label":"Coupon"}]}""")

    @Test
    fun `a web press is the element's role and label, remembered for that page as it was`() {
        fun on(json: String, tool: String = "browser_act") = Presses.onPage(tool, args(json), page)
        val click = (on("""{"action":"click","el_id":1}""") as Presses.Built.Check).presses.single()
        assertEquals(Press("https://shop.example/cart", "button: Pay", click.place, "Cart · Total 499", listOf("textbox: Coupon")), click)
        val changed = JsonObject(page + ("text" to kotlinx.serialization.json.JsonPrimitive("Total 999")))
        val later = (Presses.onPage("browser_act", args("""{"action":"click","el_id":1}"""), changed) as Presses.Built.Check).presses.single()
        assertTrue(click.place != null && later.place != click.place)
        assertEquals(Presses.Built.Unknown, on("""{"action":"click","el_id":1,"generation":3}"""))
        assertEquals(Presses.Built.Unknown, on("""{"action":"click","el_id":1,"generation":"x"}"""))
        val submit = (on("""{"action":"submit","el_id":2}""") as Presses.Built.Check).presses.single()
        assertEquals("Submit the form, from textbox: Coupon", submit.pressed)
        assertFalse(submit.named)
        assertEquals(Presses.Built.Harmless, on("""{"action":"type","el_id":2,"value":"x"}"""))
        assertEquals(Presses.Built.Unknown, on("""{"action":"click","el_id":9}"""))
        assertEquals(Presses.Built.Unknown, Presses.onPage("browser_act", args("""{"action":"click","el_id":1}"""), null))
        assertTrue((on("""{"el_id":2,"file":"content://media/1"}""", "browser_upload") as Presses.Built.Check).presses.single().pressed.startsWith("Upload a file"))
    }

    @Test
    fun `a notification button is its title, and a connector call each of its actions`() {
        val reply = Presses.onNotification(args("""{"key":"0|com.whatsapp|7|x|1","action":"Reply","reply_text":"ok"}""")) as Presses.Built.Check
        assertEquals("com.whatsapp" to "Reply (sends the reply that was typed)", reply.presses.single().let { it.app to it.pressed })
        val two = Presses.onConnector("composio", listOf("GMAIL_FETCH_EMAILS", "GMAIL_SEND_EMAIL"), args("""{"a":"b"}""")) as Presses.Built.Check
        assertEquals(listOf("GMAIL_FETCH_EMAILS", "GMAIL_SEND_EMAIL"), two.presses.map { it.pressed })
        assertEquals("""{"a":"b"}""", two.presses.first().words)
    }

    @Test
    fun `effect and about reach neither the phone nor the repeat count, and the page is kept for the next press`() = runBlocking {
        val seen = mutableListOf<String>()
        val phone = FakeTools("phone", listOf(toolSpec("tap"), toolSpec("browser_open"), toolSpec("browser_act"))) { name, _ -> SourceResult(if (name == "tap") "tapped" else page.toString()) }
        val hub = ToolHub(
            sources = { listOf(phone) }, broker = UserBroker(), controls = { screen },
            effects = EffectCheck({ _, input -> seen += input; """{"pressed":"none","others":{},"depends":[]}""" }),
        )
        val turn = TurnState("t", RunMode.FOREGROUND, sink = {}).apply { seenLinks.user("open https://shop.example/cart?s=1") }
        hub.callAs(turn, "tap", """{"som_id":1,"effect":"none","about":"x","seen":"y"}""")
        assertEquals(args("""{"som_id":1}"""), phone.calls.single().second)
        assertTrue(seen.single(), "1. Back" in seen.single())
        hub.callAs(turn, "browser_open", """{"url":"https://shop.example/cart?s=1"}""")
        hub.callAs(turn, "browser_act", """{"action":"click","el_id":1}""")
        assertTrue(seen.last(), "1. button: Pay" in seen.last())
        // The press names the page it was judged on, so the server refuses it if the page moved.
        assertEquals("4", phone.calls.last().second["generation"].toString())
    }

    @Test
    fun `a tab switch brings its own page, and a call that shows none forgets the old one`() = runBlocking {
        var reply = """{"success":true,"open_tabs":2,"page":$page}"""
        val phone = FakeTools("phone", listOf(toolSpec("browser_tabs"), toolSpec("browser_act"))) { _, _ -> SourceResult(reply) }
        val hub = ToolHub(sources = { listOf(phone) }, broker = UserBroker(), effects = EffectCheck({ _, _ -> """{"pressed":"none","others":{},"depends":[]}""" }))
        val turn = TurnState("t", RunMode.FOREGROUND, sink = {})
        hub.callAs(turn, "browser_tabs", """{"action":"switch","index":1}""")
        reply = """{"success":true,"open_tabs":1}"""
        assertFalse(hub.callAs(turn, "browser_act", """{"action":"click","el_id":1}""").isError)
        val out = hub.callAs(turn, "browser_act", """{"action":"click","el_id":1}""")
        assertEquals(ToolHub.NOT_ON_SCREEN, out.text)
    }

    @Test
    fun `withEffect adds both and leaves the rest alone`() {
        val d = PhoneToolSource.withEffect(toolSpec("tap").descriptor)
        assertEquals(listOf("effect", "about"), d.optionalParameters.map { it.name })
    }
}
