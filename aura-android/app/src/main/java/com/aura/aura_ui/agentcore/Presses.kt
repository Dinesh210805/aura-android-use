package com.aura.aura_ui.agentcore

import com.aura.mcp.bridge.BrowserAction
import com.aura.mcp.cache.ScreenControl
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlin.math.roundToInt

/**
 * Turns a tool call into the [Press] that [EffectCheck] judges.
 *
 * - Contract: pure. [Built.Harmless] means the call cannot commit anything whatever is on the
 *   screen (it types, or scrolls a page); [Built.Unknown] means its target is not on the last look,
 *   so nothing can be said about it and it must not run.
 * - Why a line carries the gesture ("Long press: Hello"): a long press opens a menu where a tap opens
 *   the item, so one must not answer for the other.
 * - Change together: `EffectCheck.EFFECT_SYSTEM`, which explains these lines to the model, and
 *   `benchmark/agenttest/effects.json`, which measures them.
 */
object Presses {
    sealed interface Built {
        data object Harmless : Built
        data object Unknown : Built
        data class Check(val presses: List<Press>) : Built
    }

    /** Phone and browser tools whose call can commit the user; they carry `effect` and `about`. */
    val TOOLS = setOf("tap", "press_enter", "swipe", "set_value", "browser_act", "browser_upload", "notification_action")

    /**
     * A gesture on the phone's screen.
     * - [app] is the name of the app in front, [place] what answers are remembered under (null in a
     *   browser app or when the app is unknown).
     */
    fun onScreen(tool: String, args: JsonObject, controls: List<ScreenControl>, app: String, place: String?): Built {
        val target = args.int("som_id")?.let { id -> controls.firstOrNull { it.somId == id } ?: return Built.Unknown }
        fun one(line: String, named: Boolean): Press {
            val others = controls.filter { it !== target }
            return Press(
                app, line, place,
                words = others.filter { it.named && !it.interactive }.joinToString(" · ") { it.line },
                lines = others.filter { it.named && it.interactive && !it.editable }.map { it.line },
                named = named,
            )
        }
        fun press(line: String, named: Boolean) = Built.Check(listOf(one(line, named)))
        return when (tool) {
            "tap" -> {
                val t = target ?: return Built.Unknown
                when (args.text("style")?.trim()?.lowercase()) {
                    "long" -> press("Long press: ${t.line}", t.named)
                    "double" -> press("Double tap: ${t.line}", t.named)
                    // Focusing a field sends nothing; what it holds is judged when it is submitted.
                    else -> if (t.editable) Built.Harmless else press(t.line, t.named)
                }
            }
            "press_enter" -> controls.firstOrNull { it.focused }.let { field ->
                press("Enter key" + field?.let { ", in the field ${it.line}" }.orEmpty(), field?.named == true)
            }
            "set_value" -> {
                val t = target ?: return Built.Unknown
                if (t.editable) Built.Harmless else press("Turn ${args.text("value").orEmpty()}: ${t.line}", t.named)
            }
            "swipe" -> {
                // A drawing can put the finger down in many places, and a stroke of one point is a tap.
                val how = args.text("direction") ?: "a finger"
                val starts = if (target != null) listOf(target) else fingerDowns(args).map { (x, y) -> under(x, y, controls) }.distinct().ifEmpty { listOf(null) }
                Built.Check(starts.map { one("Swipe $how: ${it?.line ?: "the screen"}", it?.named == true) })
            }
            else -> Built.Harmless
        }
    }

    /** Where a swipe given in pixels touches the screen: the start of each of its `strokes`, else `x1`, `y1`. */
    private fun fingerDowns(args: JsonObject): List<Pair<Int, Int>> {
        val strokes = (args["strokes"] as? JsonArray).orEmpty().mapNotNull { stroke ->
            val point = ((stroke as? JsonArray)?.firstOrNull() as? JsonArray)?.map { it.whole() }
            point?.takeIf { it.size == 2 }?.let { (x, y) -> if (x != null && y != null) x to y else null }
        }
        val start = args.int("x1")?.let { x -> args.int("y1")?.let { y -> x to y } }
        return strokes.ifEmpty { listOfNotNull(start) }
    }

    /** The smallest thing at a point, or null when nothing is there. */
    private fun under(x: Int, y: Int, controls: List<ScreenControl>): ScreenControl? =
        controls.filter { x in it.bounds.x1..it.bounds.x2 && y in it.bounds.y1..it.bounds.y2 }
            .minByOrNull { (it.bounds.x2 - it.bounds.x1).toLong() * (it.bounds.y2 - it.bounds.y1) }

    /**
     * A click, submit or upload on a web page; [page] is the last result of that browser session.
     * - Why the address without its query is the place: it is the page, and a site's other pages can
     *   use the same button words for something else.
     */
    fun onPage(tool: String, args: JsonObject, page: JsonObject?): Built {
        val action = if (tool == "browser_upload") null else BrowserAction.parse(args.text("action"))
        if (tool == "browser_act" && action != BrowserAction.CLICK && action != BrowserAction.SUBMIT) return Built.Harmless
        val elements = (page?.get("elements") as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        val id = args.int("el_id")
        val target = elements.firstOrNull { it.int("el_id") == id && id != null } ?: return Built.Unknown
        fun named(e: JsonObject) = !e.text("label").isNullOrBlank()
        fun line(e: JsonObject) = "${e.text("role").orEmpty().ifBlank { "element" }}: ${e.text("label").orEmpty().trim().ifEmpty { "no label" }}"
        val url = page?.text("url").orEmpty().substringBefore('#').substringBefore('?')
        val (pressed, lasting) = when {
            tool == "browser_upload" -> "Upload a file to the page, with ${line(target)}" to false
            // What a submit does is a fact about the form, not about the field it starts from.
            action == BrowserAction.SUBMIT -> "Submit the form, from ${line(target)}" to false
            else -> line(target) to named(target)
        }
        return Built.Check(
            listOf(
                Press(
                    app = url.ifEmpty { "web page" }, pressed = pressed, place = url.ifEmpty { null },
                    words = listOfNotNull(page?.text("title"), page?.text("text")).joinToString(" · "),
                    lines = elements.filter { it !== target && named(it) }.map(::line),
                    named = lasting,
                ),
            ),
        )
    }

    /** A notification's button. Its app is the package inside Android's key (`0|com.whatsapp|…`). */
    fun onNotification(args: JsonObject): Built {
        val reply = args.text("reply_text")?.takeIf(String::isNotBlank)
        val line = args.text("action").orEmpty().trim() + if (reply != null) " (sends the reply that was typed)" else ""
        val app = args.text("key").orEmpty().split('|').getOrNull(1).orEmpty().ifEmpty { "an app" }
        return Built.Check(listOf(Press(app, line, words = "A button on a notification")))
    }

    /**
     * A connector call: one press per action it runs. The call's values are the words around it,
     * because a general tool ("update_item") only shows what it does in them.
     * - Fails: a call whose actions cannot be read is [Built.Check] with no press, so nobody
     *   confirms it and the user is asked.
     */
    fun onConnector(connector: String, actions: List<String>, args: JsonObject): Built = Built.Check(
        actions.distinct().map { Press(connector, it, place = connector, words = args.toString(), lines = actions - it) },
    )

    internal fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.int(key: String): Int? = this[key]?.whole()

    /** Rounds as the phone server's `intArg` does; cutting 3.6 to 3 would judge one control and tap another. */
    private fun JsonElement.whole(): Int? = (this as? JsonPrimitive)?.contentOrNull
        ?.let { raw -> raw.toIntOrNull() ?: raw.toDoubleOrNull()?.takeIf { it.isFinite() }?.roundToInt() }

    private fun JsonArray?.orEmpty(): List<JsonElement> = this ?: emptyList()
}
