package com.aura.aura_ui.agentcore

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * A recorded screen drawn as a picture from its `ScreenFrame`: every element's box at its real
 * place and scale, its label inside, tappable ones in the accent colour. The way the UI-stream
 * viewer draws a frame, but live in the run page: nothing is stored as an image.
 *
 * - Contract: [ScreenPicture.parse] is pure and returns null for a frame it can't read, so the
 *   page falls back to the text grid.
 * - Change together: the frame shape in `ScreenFrame.encode` (`:mcp-server`).
 */
object ScreenPicture {

    data class Box(val x1: Int, val y1: Int, val x2: Int, val y2: Int, val label: String, val tappable: Boolean) {
        val area: Long get() = (x2 - x1).toLong() * (y2 - y1)
    }

    data class Frame(val width: Int, val height: Int, val boxes: List<Box>)

    /** `{"w","h","e":[[x1,y1,x2,y2,"label","flags","Class"], …]}` → boxes, largest first so small ones draw on top. */
    fun parse(frame: String?): Frame? = runCatching {
        val root = Json.parseToJsonElement(frame ?: return null).jsonObject
        val w = root["w"]?.jsonPrimitive?.intOrNull?.takeIf { it > 0 } ?: return null
        val h = root["h"]?.jsonPrimitive?.intOrNull?.takeIf { it > 0 } ?: return null
        val boxes = (root["e"] as? JsonArray).orEmpty().mapNotNull { el ->
            val a = el.jsonArray
            fun int(i: Int) = a.getOrNull(i)?.jsonPrimitive?.intOrNull
            fun str(i: Int) = a.getOrNull(i)?.jsonPrimitive?.contentOrNull.orEmpty()
            Box(int(0) ?: return@mapNotNull null, int(1) ?: return@mapNotNull null, int(2) ?: return@mapNotNull null, int(3) ?: return@mapNotNull null, str(4), '*' in str(5))
        }.filter { it.x2 > it.x1 && it.y2 > it.y1 }
        Frame(w, h, boxes.sortedByDescending { it.area })
    }.getOrNull()
}
