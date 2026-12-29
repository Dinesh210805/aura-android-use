package com.aura.mcp.cache

import com.aura.mcp.bridge.BBox

/**
 * One element of the last look, for a host that judges a press before it happens.
 *
 * - Contract: [line] is never blank. It is the element's label, or, when it has none, its type and
 *   place on the screen ("ImageButton, bottom right"); [named] tells the two apart, because a place
 *   says nothing about what another screen has there.
 */
data class ScreenControl(
    val somId: Int,
    val line: String,
    val named: Boolean,
    /** The app says it can be acted on. False also covers targets whose app forgot to say so. */
    val interactive: Boolean,
    val focused: Boolean,
    val editable: Boolean,
    val bounds: BBox,
    /** Where a tap on it lands, in screen pixels: a control inside it can be what the finger hits. */
    val at: Pair<Int, Int> = bounds.centerX to bounds.centerY,
)
