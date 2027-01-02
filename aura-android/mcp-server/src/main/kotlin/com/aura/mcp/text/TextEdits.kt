package com.aura.mcp.text

/** What a field holds and what is selected in it; [start] equals [end] when only the cursor is there. */
data class TextState(val text: String, val start: Int = text.length, val end: Int = start) {
    val selected: String get() = text.substring(start, end)
}

/** The edits of the `edit_text` tool that change the selection or the text. [wire] is the tool's `action`. */
enum class TextAction(val wire: String) {
    READ("read"),
    SELECT("select"),
    REPLACE("replace"),
    INSERT("insert"),
    NEW_LINE("new_line"),
    DELETE("delete"),
    COPY("copy"),
    CUT("cut"),
    PASTE("paste"),
    UNDO("undo"),
    ;

    companion object {
        fun parse(value: String?): TextAction? = entries.firstOrNull { it.wire == value?.trim()?.lowercase() }
    }
}

/** Where `insert`, `new_line` and `paste` put their text. Beside a phrase, [START] is before it and the others after it. */
enum class TextPlace { START, END, CURSOR }

sealed interface EditPlan {
    /** Select [start] to [end], then put [insert] there; null [insert] leaves the text as it is. */
    data class Edit(val start: Int, val end: Int, val insert: String?) : EditPlan {
        fun applyTo(state: TextState): TextState =
            if (insert == null) TextState(state.text, start, end)
            else TextState(state.text.replaceRange(start, end, insert), start + insert.length)
    }

    /** Nothing may change; [why] tells the model what to do instead. */
    data class Refused(val why: String) : EditPlan
}

/**
 * Turns an edit in words ("replace this phrase") into a range and the text that goes there.
 *
 * - Contract: pure. The target is the phrase; without one, the selection; without one, the whole field.
 * - Fails: a phrase that is missing, or found several times with no `nth`, is refused, never guessed.
 * - Not planned here: `undo` and `read`, which need no range.
 */
object TextEdits {

    /** @param text what `replace`, `insert` and `paste` put in; ignored by the others. */
    fun plan(
        action: TextAction,
        state: TextState,
        find: String? = null,
        text: String = "",
        nth: Int? = null,
        place: TextPlace = TextPlace.CURSOR,
    ): EditPlan {
        val phrase = if (find.isNullOrEmpty()) null else when (val m = match(state.text, find, nth)) {
            is Match.At -> m.range
            is Match.None -> return EditPlan.Refused(m.why)
        }
        val selection = (state.start to state.end).takeIf { state.start != state.end }
        val target = phrase ?: selection ?: (0 to state.text.length)
        return when (action) {
            TextAction.SELECT -> (phrase ?: (0 to state.text.length)).let { EditPlan.Edit(it.first, it.second, null) }
            TextAction.COPY -> EditPlan.Edit(target.first, target.second, null)
            TextAction.REPLACE -> EditPlan.Edit(target.first, target.second, text)
            TextAction.DELETE, TextAction.CUT -> EditPlan.Edit(target.first, target.second, "")
            TextAction.PASTE -> (phrase ?: when (place) {
                TextPlace.START -> 0 to 0
                TextPlace.END -> state.text.length to state.text.length
                TextPlace.CURSOR -> state.start to state.end
            }).let { EditPlan.Edit(it.first, it.second, text) }
            TextAction.INSERT, TextAction.NEW_LINE -> {
                val at = when {
                    phrase != null -> if (place == TextPlace.START) phrase.first else phrase.second
                    place == TextPlace.START -> 0
                    place == TextPlace.END -> state.text.length
                    else -> state.end
                }
                EditPlan.Edit(at, at, if (action == TextAction.NEW_LINE) "\n$text" else text)
            }
            TextAction.READ, TextAction.UNDO -> EditPlan.Edit(state.start, state.end, null)
        }
    }

    private sealed interface Match {
        data class At(val range: Pair<Int, Int>) : Match
        data class None(val why: String) : Match
    }

    private fun match(text: String, find: String, nth: Int?): Match {
        val hits = occurrences(text, find, ignoreCase = false).ifEmpty { occurrences(text, find, ignoreCase = true) }
        return when {
            hits.isEmpty() -> Match.None("\"$find\" is not in the field. Nothing changed. Use the exact words of field_text.")
            nth != null -> hits.getOrNull(nth - 1)?.let { Match.At(it to it + find.length) }
                ?: Match.None("\"$find\" is in the field ${hits.size} time(s), so there is no number $nth. Nothing changed.")
            hits.size > 1 -> Match.None(
                "\"$find\" is in the field ${hits.size} times. Nothing changed. Pass nth (1 is the first), or a longer phrase.",
            )
            else -> Match.At(hits[0] to hits[0] + find.length)
        }
    }

    private fun occurrences(text: String, find: String, ignoreCase: Boolean): List<Int> =
        generateSequence(text.indexOf(find, 0, ignoreCase)) { text.indexOf(find, it + find.length, ignoreCase) }
            .takeWhile { it >= 0 }.toList()
}
