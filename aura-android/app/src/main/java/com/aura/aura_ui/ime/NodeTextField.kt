package com.aura.aura_ui.ime

import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import com.aura.aura_ui.services.ControlLockStore
import com.aura.aura_ui.services.SelfActionWindow
import com.aura.mcp.bridge.TextField
import com.aura.mcp.bridge.WriteResult
import com.aura.mcp.text.TextState

/**
 * A text field reached through accessibility, for phones where AURA's keyboard is off or cannot be switched to.
 *
 * - Contract: the text lands at once, with nothing to watch. The selection is remembered here as well as set in the
 *   app, because an app may drop one in a field that does not have the focus.
 */
internal class NodeTextField(private val node: AccessibilityNodeInfo) : TextField {
    override val password: Boolean = node.isPassword
    override val multiLine: Boolean = node.isMultiLine
    private var selection: Pair<Int, Int>? = null

    override suspend fun read(): TextState? {
        if (!node.refresh()) return null
        val text = text()
        val (start, end) = selection ?: (node.textSelectionStart to node.textSelectionEnd).takeIf { it.first >= 0 && it.second >= 0 } ?: (text.length to text.length)
        return TextState(text, minOf(start, end).coerceAtMost(text.length), maxOf(start, end).coerceAtMost(text.length))
    }

    override suspend fun select(start: Int, end: Int): Boolean {
        selection = start to end
        act(
            AccessibilityNodeInfo.ACTION_SET_SELECTION,
            Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, start)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, end)
            },
        )
        return true
    }

    override suspend fun write(text: String, asKeys: Boolean): WriteResult {
        val now = read() ?: return WriteResult.FAILED
        val whole = now.text.replaceRange(now.start, now.end, text)
        if (!act(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, whole) })) {
            return WriteResult.FAILED
        }
        (now.start + text.length).let { select(it, it) }
        return WriteResult.DONE
    }

    /** The hint is what an empty field shows, not what it holds. */
    private fun text(): String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && node.isShowingHintText) "" else node.text?.toString().orEmpty()

    private fun act(action: Int, arguments: Bundle): Boolean {
        ControlLockStore.shared.noteDispatch(SelfActionWindow.ActionKind.TYPE)
        return node.performAction(action, arguments)
    }
}
