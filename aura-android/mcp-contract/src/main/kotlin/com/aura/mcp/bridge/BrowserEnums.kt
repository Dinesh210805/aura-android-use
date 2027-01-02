package com.aura.mcp.bridge

enum class BrowserSessionMode {
    /** AURA-owned surface. No user cookies. */
    SCRATCH,

    /** The user's real logged-in browser. */
    MINE,
    ;

    companion object {
        /**
         * Parse a tool argument. Defaults to [SCRATCH] — the safe, cheap engine.
         * Escalating to the user's real session must be a deliberate model choice.
         */
        fun parse(raw: String?): BrowserSessionMode =
            if (raw?.trim()?.lowercase() == "mine") MINE else SCRATCH
    }
}

enum class BrowserAction {
    CLICK,
    TYPE,
    SELECT,
    SUBMIT,
    SCROLL_DOWN,
    SCROLL_UP,
    BACK,
    ;

    companion object {
        fun parse(raw: String?): BrowserAction? = when (raw?.trim()?.lowercase()) {
            "click", "tap" -> CLICK
            "type", "fill" -> TYPE
            "select" -> SELECT
            "submit" -> SUBMIT
            "scroll_down" -> SCROLL_DOWN
            "scroll_up" -> SCROLL_UP
            "back" -> BACK
            else -> null
        }
    }

    /** Actions that need an element to act on; the rest are page-level. */
    val needsElement: Boolean
        get() = this == CLICK || this == TYPE || this == SELECT || this == SUBMIT

    /** Actions that carry a payload. */
    val needsValue: Boolean
        get() = this == TYPE || this == SELECT
}
