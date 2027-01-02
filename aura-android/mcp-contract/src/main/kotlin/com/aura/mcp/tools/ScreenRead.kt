package com.aura.mcp.tools

/**
 * One screen as read.
 * - [contentKey] equal ⇒ nothing visible changed; [layoutKey] equal ⇒ same screen, data may
 *   differ. Both mean nothing when [blind] (WebView, game, canvas): compare by [pkg] instead.
 */
data class ScreenRead(
    val pkg: String,
    val text: String,
    val contentKey: Long,
    val layoutKey: Long,
    val blind: Boolean,
    /**
     * Every element's box, label and flags as a `ScreenFrame` JSON (`{"w","h","e":[[x1,y1,x2,y2,label,flags,class]…]}`),
     * for drawing the screen as a picture. Empty when there are no elements.
     */
    val frame: String = "",
)
