package com.aura.mcp.tools

import com.aura.mcp.bridge.DeviceBridge
import com.aura.mcp.bridge.TextField
import com.aura.mcp.bridge.WriteResult
import com.aura.mcp.cache.PerceptionCache
import com.aura.mcp.server.ResourceRequired
import com.aura.mcp.server.SensitivePolicy
import com.aura.mcp.server.scopedTool
import com.aura.mcp.text.EditPlan
import com.aura.mcp.text.TextAction
import com.aura.mcp.text.TextEdits
import com.aura.mcp.text.TextPlace
import com.aura.mcp.text.TextState
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.ToolSchema
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * `edit_text`: every edit of a text field short of replacing it whole, which `type_text` does.
 *
 * - Contract: the result holds what the phone says after the edit (text, selection, clipboard), never what
 *   was meant to happen. A plan that is refused changes nothing.
 * - Fails: a password field is refused; a clip is screened by [SensitivePolicy] before it is pasted or returned.
 */
internal fun Server.registerTextTools(bridge: DeviceBridge, perceptionCache: PerceptionCache) {
    val undo = LastEdit()
    scopedTool(
        name = "edit_text",
        description = "Change part of a text field, or select, copy and paste in it. Acts on find (exact words); " +
            "without find, on the selection, else on the whole field. Returns the field's text, selection and clipboard " +
            "as they are now, so no look is needed. new_line never submits.",
        inputSchema = ToolSchema(
            properties = JsonObject(
                mapOf(
                    "action" to stringSchema(TextAction.entries.joinToString(" | ") { it.wire }),
                    "find" to stringSchema("The words to act on, or to insert next to"),
                    "text" to stringSchema("For replace, insert, new_line"),
                    "at" to stringSchema("For insert, new_line, paste: start | end | cursor"),
                    "nth" to numberSchema("Which match of find, from 1"),
                    "som_id" to numberSchema("The field; omit for the focused one"),
                ),
            ),
            required = listOf("action"),
        ),
    ) { request ->
        val args = request.arguments
        val action = TextAction.parse(args?.stringArg("action"))
            ?: return@scopedTool errorResult("edit_text action must be one of ${TextAction.entries.joinToString { it.wire }}")
        val place = args?.stringArg("at")?.let { at ->
            TextPlace.entries.firstOrNull { it.name.equals(at.trim(), ignoreCase = true) }
                ?: return@scopedTool errorResult("at must be start, end or cursor, not '$at'")
        } ?: TextPlace.CURSOR
        val text = args?.stringArg("text")
        if (text == null && (action == TextAction.REPLACE || action == TextAction.INSERT)) {
            return@scopedTool errorResult("edit_text ${action.wire} needs 'text'")
        }
        val at = args?.intArg("som_id")?.let {
            when (val res = perceptionCache.resolveForGesture(it)) {
                is SomResolveOutcome.Error -> return@scopedTool res.result
                is SomResolveOutcome.Coords -> res
            }
        }
        val field = bridge.openTextField(at?.x, at?.y) ?: return@scopedTool noField(bridge)
        if (field.password) {
            return@scopedTool errorResult("This is a password field. AURA does not read, copy or edit it; ask the user to.")
        }
        val before = field.read()
            ?: return@scopedTool errorResult("This app does not tell what the field holds, so part of it cannot be edited. type_text replaces all of it.")
        field.show(action)

        val edit = when (action) {
            TextAction.READ -> return@scopedTool report(action, before, clip = clipOf(bridge))
            TextAction.UNDO -> undo.of(before)?.let { EditPlan.Edit(0, before.text.length, it.text) }
                ?: return@scopedTool errorResult("There is no edit of AURA to undo in this field, or the text changed since.")
            else -> {
                if (action == TextAction.NEW_LINE && !field.multiLine) {
                    return@scopedTool errorResult("This field holds one line only. press_enter submits it; nothing changed.")
                }
                val put = if (action == TextAction.PASTE) {
                    val clip = bridge.readClipboard()
                        ?: return@scopedTool errorResult("The clipboard is empty, holds no text, or holds something marked sensitive. Nothing changed.")
                    SensitivePolicy.screenText(clip).let { if (it is SensitivePolicy.Decision.Block) return@scopedTool errorResult(it.message) }
                    clip
                } else {
                    text.orEmpty()
                }
                when (val plan = TextEdits.plan(action, before, args?.stringArg("find"), put, args?.intArg("nth"), place)) {
                    is EditPlan.Refused -> return@scopedTool errorResult(plan.why)
                    is EditPlan.Edit -> plan
                }
            }
        }

        if (!field.select(edit.start, edit.end)) return@scopedTool errorResult("The app did not let AURA select that text. Nothing changed.")
        val copies = action == TextAction.COPY || action == TextAction.CUT
        if (copies) {
            val copied = before.text.substring(edit.start, edit.end)
            if (copied.isEmpty()) return@scopedTool errorResult("The field is empty: there is nothing to copy.")
            SensitivePolicy.screenText(copied).let { if (it is SensitivePolicy.Decision.Block) return@scopedTool errorResult(it.message) }
            if (!bridge.writeClipboard(copied)) return@scopedTool errorResult("Android refused the copy. Nothing changed.")
        }
        val put = edit.insert
        if (put != null) {
            // Undo puts back a whole field: typing it out again would take as long as writing it did.
            val asKeys = action != TextAction.PASTE && action != TextAction.UNDO
            val wrote = field.write(put, asKeys)
            val now = field.read()
            if (wrote != WriteResult.DONE) return@scopedTool notWritten(wrote, now)
            if (action == TextAction.UNDO) undo.forget() else undo.remember(before, now)
        }
        val expected = edit.applyTo(before)
        report(action, settled(field, expected), expected, if (copies || action == TextAction.PASTE) clipOf(bridge) else null)
    }
}

/**
 * Replaces everything in the field with [text], as `type_text` and `set_value` do.
 *
 * - [continueLine]: on a fresh line, one that Enter just started, the text goes in there and the lines above stay. That
 *   is how anyone writes several lines; replacing would wipe each line with the next.
 * - Contract: null when no field took the focus or it refused the text; the caller then tries [DeviceBridge.typeTextAt].
 */
internal suspend fun typeWhole(bridge: DeviceBridge, text: String, x: Int?, y: Int?, continueLine: Boolean = false): Typed? {
    val field = bridge.openTextField(x, y) ?: return null
    field.show(TextAction.REPLACE)
    // A game or terminal does not tell what it holds: there the text goes in at the cursor.
    val before = field.read()
    val goesOn = continueLine && before != null && before.start == before.end && before.text.take(before.start).endsWith('\n')
    if (before != null && !goesOn && !field.select(0, before.text.length)) return null
    val wrote = field.write(text)
    if (wrote == WriteResult.FAILED) return null
    if (field.password) return Typed(wrote, null, text)
    val expected = if (goesOn) before!!.text.replaceRange(before.start, before.start, text) else text
    return Typed(wrote, settled(field, TextState(expected))?.text, expected, before?.text?.takeIf { !goesOn && it.isNotBlank() && it != text })
}

/**
 * What [typeWhole] did. [holds] is what the field itself says it holds now, or null when it does not tell.
 * [replaced] is the text that was there before and is gone.
 * - Why not a look at the screen: the keyboard moved the app about, so the field is no longer where the last look saw it.
 */
internal class Typed(val result: WriteResult, val holds: String?, val expected: String, val replaced: String? = null)

/** Whether a field holds [expected]. Web editors keep an empty last line of their own, which is no mismatch. */
internal fun holds(now: String, expected: String): Boolean = now.startsWith(expected) && now.drop(expected.length).all { it == '\n' }

/** What the model is told when the user pauses AURA in the middle of typing. */
internal fun notWritten(result: WriteResult, now: TextState?): CallToolResult = errorResult(
    (if (result == WriteResult.STOPPED) "The user paused AURA while it typed." else "The app stopped taking the text.") +
        now?.let { " The field now holds \"${it.text.take(MAX_FIELD)}\"." }.orEmpty() + " Check it before you go on.",
)

/** The field as it was before AURA's last edit. Holds only while the field still holds what that edit left. */
private class LastEdit {
    private var before: TextState? = null
    private var after: String? = null

    fun remember(before: TextState, after: TextState?) {
        this.before = before
        this.after = after?.text
    }

    fun forget() {
        before = null
    }

    fun of(now: TextState): TextState? = before.takeIf { after == now.text }
}

/** The clipboard for the model: its text, or why it is not shown. */
private fun clipOf(bridge: DeviceBridge): String {
    val clip = bridge.readClipboard() ?: return "(empty, not text, or marked sensitive)"
    return if (SensitivePolicy.screenText(clip) is SensitivePolicy.Decision.Block) "(hidden: looks like a secret)" else clip
}

/** Reads until the field holds what was meant, because apps take text a moment after it is sent. */
private suspend fun settled(field: TextField, expected: TextState): TextState? {
    repeat(READ_POLLS) {
        field.read()?.let { if (holds(it.text, expected.text) && it.selected == expected.selected) return it }
        delay(READ_POLL_MS)
    }
    return field.read()
}

private fun report(action: TextAction, now: TextState?, expected: TextState? = null, clip: String? = null): CallToolResult = jsonOkPayload(
    buildJsonObject {
        put("success", true)
        put("action", "edit_${action.wire}")
        if (now == null) {
            put("hint", "The field could not be read back. Check it on the next screen.")
        } else {
            put("field_text", now.text.take(MAX_FIELD))
            if (now.text.length > MAX_FIELD) put("field_length", now.text.length)
            if (now.selected.isNotEmpty()) put("selected", now.selected.take(MAX_FIELD))
        }
        clip?.let { put("clipboard", it.take(MAX_FIELD)) }
        if (now != null && expected != null && !holds(now.text, expected.text)) {
            put("mismatch", true)
            put("hint", "The field does not hold exactly what this edit should have left: it may cut or format text. Check field_text.")
        }
    },
)

private fun noField(bridge: DeviceBridge): CallToolResult = if (bridge.isTextInjectionKeyboardEnabled()) {
    errorResult("No text field is focused. Pass the field's som_id, or tap it first.")
} else {
    jsonOk(
        false,
        mapOf(
            "action" to "edit_text",
            "error" to ResourceRequired.ERROR_CODE,
            "resource" to ResourceRequired.Resource.AURA_KEYBOARD,
            "fixable_by" to ResourceRequired.Fixer.USER.id,
            "hint" to "This field can only be edited with AURA's keyboard, which is off. Only the user can turn it on: " +
                "Settings, Permissions, AURA Keyboard. Do not retry.",
        ),
    )
}

private const val READ_POLLS = 4
private const val READ_POLL_MS = 100L
private const val MAX_FIELD = 2_000
