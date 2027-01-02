package com.aura.aura_ui.agentcore

import com.aura.mcp.bridge.BBox
import com.aura.mcp.bridge.BrowserAction
import com.aura.mcp.cache.ScreenControl
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import java.security.MessageDigest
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
     * The calls that are judged: [TOOLS], and `type_text` and `edit_text`, which tap their target when that is not a
     * text field. It gets no `effect` parameter, because it is meant to type.
     */
    val CHECKED = TOOLS + setOf("type_text", "edit_text")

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
        /** Everything a tap on [t] can hit: itself, and a control inside it at the point it lands on. */
        fun tapped(t: ScreenControl, gesture: String): Built {
            val hit = under(t.at.first, t.at.second, controls.filter { it.interactive && !it.editable })
            return Built.Check(listOfNotNull(t, hit?.takeIf { it.somId != t.somId && it.bounds.inside(t.bounds) }).map { one(gesture + it.line, it.named) })
        }
        return when (tool) {
            "tap" -> {
                val t = target ?: return Built.Unknown
                when (args.text("style")?.trim()?.lowercase()) {
                    "long" -> tapped(t, "Long press: ")
                    "double" -> tapped(t, "Double tap: ")
                    // Focusing a field sends nothing; what it holds is judged when it is submitted.
                    else -> if (t.editable) Built.Harmless else tapped(t, "")
                }
            }
            "type_text", "edit_text" -> if (target == null || target.editable) Built.Harmless else tapped(target, "")
            "press_enter" -> controls.firstOrNull { it.focused }.let { field ->
                press("Enter key" + field?.let { ", in the field ${it.line}" }.orEmpty(), field?.named == true)
            }
            "set_value" -> {
                val t = target ?: return Built.Unknown
                if (t.editable) Built.Harmless else press("Turn ${args.text("value").orEmpty()}: ${t.line}", t.named)
            }
            "swipe" -> {
                val how = args.text("direction") ?: "a finger"
                val downs = fingerDowns(args, target?.bounds)
                if (downs.isEmpty()) {
                    press("Swipe $how: ${target?.line ?: "the screen"}", target?.named == true)
                } else {
                    // A drawing puts the finger down in many places, and a stroke of one point is a tap.
                    val starts = downs.map { d -> under(d.x, d.y, controls) to if (d.isTap) "" else "Swipe $how: " }.distinct()
                    Built.Check(starts.map { (c, gesture) -> one(gesture + (c?.line ?: "the screen"), c?.named == true) })
                }
            }
            else -> Built.Harmless
        }
    }

    private class Down(val x: Int, val y: Int, val isTap: Boolean)

    /**
     * Where a swipe touches the screen, when it says so itself: the start of each of its `strokes`,
     * else `x1`, `y1`. Empty for a swipe across [inside], an element named by its som_id.
     * - Change together: `Strokes.parse` (`:mcp-server`): inside an element a point is a fraction of
     *   its size, otherwise pixels.
     */
    private fun fingerDowns(args: JsonObject, inside: BBox?): List<Down> {
        val strokes = (args["strokes"] as? JsonArray).orEmpty().mapNotNull { stroke ->
            val points = stroke as? JsonArray ?: return@mapNotNull null
            val (x, y) = (points.firstOrNull() as? JsonArray)?.map { (it as? JsonPrimitive)?.doubleOrNull?.takeIf(Double::isFinite) ?: return@mapNotNull null }
                ?.takeIf { it.size == 2 } ?: return@mapNotNull null
            if (inside == null) {
                Down(x.roundToInt(), y.roundToInt(), points.size == 1)
            } else {
                Down((inside.x1 + x * (inside.x2 - inside.x1)).roundToInt(), (inside.y1 + y * (inside.y2 - inside.y1)).roundToInt(), points.size == 1)
            }
        }
        if (strokes.isNotEmpty() || inside != null) return strokes
        return listOfNotNull(args.int("x1")?.let { x -> args.int("y1")?.let { y -> Down(x, y, isTap = false) } })
    }

    private fun BBox.inside(o: BBox) = x1 >= o.x1 && y1 >= o.y1 && x2 <= o.x2 && y2 <= o.y2

    /** The smallest thing at a point, or null when nothing is there. */
    private fun under(x: Int, y: Int, controls: List<ScreenControl>): ScreenControl? =
        controls.filter { x in it.bounds.x1..it.bounds.x2 && y in it.bounds.y1..it.bounds.y2 }
            .minByOrNull { (it.bounds.x2 - it.bounds.x1).toLong() * (it.bounds.y2 - it.bounds.y1) }

    /**
     * A click, submit or upload on a web page; [page] is the last result of that browser session.
     * - Why the place is the address with a hash of the page's words: a site writes both its button
     *   words and what they do, so an answer holds only for the page exactly as it was judged.
     * - [Built.Unknown] too when the call names another `generation` than [page], or an unreadable one: its numbers then
     *   belong to a page that is gone.
     */
    fun onPage(tool: String, args: JsonObject, page: JsonObject?): Built {
        val action = if (tool == "browser_upload") null else BrowserAction.parse(args.text("action"))
        if (tool == "browser_act" && action != BrowserAction.CLICK && action != BrowserAction.SUBMIT) return Built.Harmless
        val elements = (page?.get("elements") as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        if ("generation" in args && args.int("generation") != page?.int("generation")) return Built.Unknown
        val id = args.int("el_id")
        val target = elements.firstOrNull { it.int("el_id") == id && id != null } ?: return Built.Unknown
        fun named(e: JsonObject) = !e.text("label").isNullOrBlank()
        fun line(e: JsonObject) = "${e.text("role").orEmpty().ifBlank { "element" }}: ${e.text("label").orEmpty().trim().ifEmpty { "no label" }}"
        val address = page?.text("url").orEmpty()
        val url = address.substringBefore('#').substringBefore('?')
        val words = listOfNotNull(page?.text("title"), page?.text("text")).joinToString(" · ")
        val (pressed, lasting) = when {
            tool == "browser_upload" -> "Upload a file to the page, with ${line(target)}" to false
            // What a submit does is a fact about the form, not about the field it starts from.
            action == BrowserAction.SUBMIT -> "Submit the form, from ${line(target)}" to false
            else -> line(target) to named(target)
        }
        return Built.Check(
            listOf(
                Press(
                    app = url.ifEmpty { "web page" }, pressed = pressed, place = address.ifEmpty { null }?.let { "$it ${hash(words)}" },
                    words = words,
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
     * because a general tool ("update_item") only shows what it does in them. For the same reason
     * the answer is never remembered.
     * - Fails: a call whose actions cannot be read is [Built.Check] with no press, so nobody
     *   confirms it and the user is asked.
     */
    fun onConnector(connector: String, actions: List<String>, args: JsonObject): Built = Built.Check(
        actions.distinct().map { Press(connector, it, words = args.toString(), wordsDecide = true) },
    )

    private fun hash(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    internal fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.int(key: String): Int? = this[key]?.whole()

    /** Rounds as the phone server's `intArg` does; cutting 3.6 to 3 would judge one control and tap another. */
    private fun JsonElement.whole(): Int? = (this as? JsonPrimitive)?.contentOrNull
        ?.let { raw -> raw.toIntOrNull() ?: raw.toDoubleOrNull()?.takeIf { it.isFinite() }?.roundToInt() }

    private fun JsonArray?.orEmpty(): List<JsonElement> = this ?: emptyList()
}
