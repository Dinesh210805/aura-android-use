package com.aura.mcp.bridge

import com.aura.mcp.text.TextAction
import com.aura.mcp.text.TextState

/**
 * The text field being worked on, as the host reaches it: AURA's keyboard or accessibility.
 *
 * - Contract: valid until the next [DeviceBridge.openTextField], [DeviceBridge.closeKeyboard] or a change of screen.
 */
interface TextField {
    /** A password field: its text must not be read back, copied or logged. */
    val password: Boolean

    /** Whether the field takes line breaks. */
    val multiLine: Boolean

    /** The field's text and selection, or null when the app does not tell. */
    suspend fun read(): TextState?

    /** Selects from [start] to [end], or puts the cursor there when they are equal. */
    suspend fun select(start: Int, end: Int): Boolean

    /**
     * Puts [text] in place of the selection; an empty [text] deletes it.
     * @param asKeys typed key by key where the host shows a keyboard; false puts it in at once, as a paste does.
     */
    suspend fun write(text: String, asKeys: Boolean = true): WriteResult

    /** Shows the user which edit is being made. */
    fun show(action: TextAction) {}
}

enum class WriteResult {
    DONE,

    /** The user paused AURA; what was typed so far stays. */
    STOPPED,

    /** The app refused the text, or another field took the focus. Part of the text may be in. */
    FAILED,
}
