package com.aura.mcp.cache

import com.aura.mcp.bridge.BBox
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** The app in front. [isBrowser] is true for AURA's own window too, which can have its browser in it. */
data class FrontApp(val packageName: String, val label: String?, val isBrowser: Boolean)

/**
 * What a client that judges a press before it happens needs to know after a call.
 * - [app] is null when the phone cannot tell; [controls] is null when the call did not look at the
 *   screen, so the last ones still describe what the som_ids mean.
 */
data class ScreenFacts(val app: FrontApp?, val controls: List<ScreenControl>?)

/**
 * [ScreenFacts] in the `_meta` of a tool result, for AURA on a computer.
 *
 * - Contract: sent only on a call whose own `_meta` holds [KEY]: true. [decode] returns null for
 *   anything it cannot read, and the client then treats the screen as unknown.
 * - Why `_meta`: the bridge between the two passes it on untouched, both ways, and clients never show it to a model.
 */
object ScreenControlsJson {
    const val KEY = "aura/controls"

    fun encode(facts: ScreenFacts): JsonObject = buildJsonObject {
        facts.app?.let { app ->
            put("app", buildJsonObject { put("package", app.packageName); put("label", app.label); put("browser", app.isBrowser) })
        }
        facts.controls?.let { list -> put("controls", JsonArray(list.map(::encode))) }
    }

    private fun encode(c: ScreenControl) = buildJsonObject {
        put("id", c.somId)
        put("line", c.line)
        put("named", c.named)
        put("interactive", c.interactive)
        put("focused", c.focused)
        put("editable", c.editable)
        put("bounds", JsonArray(listOf(c.bounds.x1, c.bounds.y1, c.bounds.x2, c.bounds.y2).map(::JsonPrimitive)))
        put("at", JsonArray(listOf(c.at.first, c.at.second).map(::JsonPrimitive)))
    }

    fun decode(json: JsonObject): ScreenFacts? = runCatching {
        ScreenFacts(
            app = json["app"]?.jsonObject?.let { app ->
                FrontApp(app.getValue("package").jsonPrimitive.content, app["label"]?.jsonPrimitive?.contentOrNull, app.flag("browser"))
            },
            controls = json["controls"]?.jsonArray?.map { control(it.jsonObject) },
        )
    }.getOrNull()

    private fun control(o: JsonObject): ScreenControl {
        val (x1, y1, x2, y2) = o.getValue("bounds").jsonArray.map { it.jsonPrimitive.int }
        val (x, y) = o.getValue("at").jsonArray.map { it.jsonPrimitive.int }
        return ScreenControl(
            somId = o.getValue("id").jsonPrimitive.int,
            line = o.getValue("line").jsonPrimitive.content,
            named = o.flag("named"),
            interactive = o.flag("interactive"),
            focused = o.flag("focused"),
            editable = o.flag("editable"),
            bounds = BBox(x1, y1, x2, y2),
            at = x to y,
        )
    }

    /** Throws when the flag is missing: a control read halfway must not be judged. */
    private fun JsonObject.flag(key: String): Boolean = getValue(key).jsonPrimitive.booleanOrNull ?: error("$key is not a flag")
}
