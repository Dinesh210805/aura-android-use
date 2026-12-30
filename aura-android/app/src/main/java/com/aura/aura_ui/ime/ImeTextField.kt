package com.aura.aura_ui.ime

import android.text.InputType
import android.view.inputmethod.EditorInfo
import com.aura.aura_ui.services.ControlLockStore
import com.aura.aura_ui.services.SelfActionWindow
import com.aura.mcp.bridge.TextField
import com.aura.mcp.bridge.WriteResult
import com.aura.mcp.text.TextAction
import com.aura.mcp.text.TextState
import kotlinx.coroutines.delay

/**
 * The field AURA's keyboard is bound to.
 *
 * - Contract: [write] presses the keys one by one. Before each it checks that the person has not paused AURA and
 *   that the same field still has the focus.
 */
internal class ImeTextField(private val keyboard: AuraKeyboardService, private val field: EditorInfo) : TextField {

    private val kind = field.inputType and InputType.TYPE_MASK_CLASS
    private val variation = field.inputType and InputType.TYPE_MASK_VARIATION

    override val password = when (kind) {
        InputType.TYPE_CLASS_TEXT -> variation in setOf(
            InputType.TYPE_TEXT_VARIATION_PASSWORD, InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD, InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
        )
        InputType.TYPE_CLASS_NUMBER -> variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
        else -> false
    }
    override val multiLine = kind == InputType.TYPE_CLASS_TEXT &&
        field.inputType and (InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_IME_MULTI_LINE) != 0
    private val web = kind == InputType.TYPE_CLASS_TEXT && variation == InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT

    private val connection get() = keyboard.currentInputConnection.takeIf { same() }

    private fun same(): Boolean = keyboard.boundField(anyKind = true)?.let { it.packageName == field.packageName && it.fieldId == field.fieldId } == true

    override suspend fun read(): TextState? {
        if (field.inputType == InputType.TYPE_NULL) return null
        val now = connection ?: return null
        val before = now.getTextBeforeCursor(MAX_TEXT, 0)?.toString() ?: return null
        val selected = now.getSelectedText(0)?.toString().orEmpty()
        val after = now.getTextAfterCursor(MAX_TEXT, 0)?.toString() ?: return null
        return TextState(before + selected + after, before.length, before.length + selected.length)
    }

    override suspend fun select(start: Int, end: Int): Boolean {
        val now = connection ?: return false
        now.finishComposingText()
        return now.setSelection(start, end)
    }

    override suspend fun write(text: String, asKeys: Boolean): WriteResult {
        try {
            if (text.isEmpty()) {
                if (read()?.selected?.isEmpty() == true) return WriteResult.DONE
                keyboard.press("")
                val deleted = commit("")
                delay(KEY_SHOWN_MS)
                return if (deleted) WriteResult.DONE else WriteResult.FAILED
            }
            if (text.all { it == '\n' } && web) return breakLineInPage(text)
            // A password shows no keys.
            if (!asKeys || password) return if (commit(text)) WriteResult.DONE else WriteResult.FAILED
            for ((piece, pause) in TypingPace.of(text)) {
                if (ControlLockStore.shared.isPausedByHuman) return WriteResult.STOPPED
                keyboard.press(piece)
                if (!commit(piece)) return WriteResult.FAILED
                delay(pause)
            }
            return WriteResult.DONE
        } finally {
            keyboard.press(null)
        }
    }

    override fun show(action: TextAction) = keyboard.showEdit(action)

    /**
     * Chrome turns a lone line break into the Enter key, which can submit the page. Written together with the
     * character before it, it stays text; with nothing before it, it is refused.
     */
    private suspend fun breakLineInPage(breaks: String): WriteResult {
        val now = read() ?: return WriteResult.FAILED
        val before = now.text.take(now.start).lastOrNull()?.takeUnless { it.isSurrogate() || it == '\n' } ?: return WriteResult.FAILED
        return if (select(now.start - 1, now.end) && commit(before + breaks)) WriteResult.DONE else WriteResult.FAILED
    }

    private fun commit(text: String): Boolean {
        val now = connection ?: return false
        // Before the text goes: the app's echo of it must be known as AURA's, or AURA pauses itself.
        ControlLockStore.shared.noteDispatch(SelfActionWindow.ActionKind.TYPE)
        return now.commitText(text, 1)
    }

    private companion object {
        const val MAX_TEXT = 100_000
        const val KEY_SHOWN_MS = 120L
    }
}
