package com.aura.mcp.bridge

/** A box on the screen, in pixels: left, top, right, bottom. */
data class BBox(
    val x1: Int,
    val y1: Int,
    val x2: Int,
    val y2: Int,
) {
    val centerX: Int get() = (x1 + x2) / 2
    val centerY: Int get() = (y1 + y2) / 2
    val width: Int get() = x2 - x1
    val height: Int get() = y2 - y1
    val area: Int get() = width * height
}
