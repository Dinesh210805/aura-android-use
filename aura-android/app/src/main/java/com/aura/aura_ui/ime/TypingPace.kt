package com.aura.aura_ui.ime

import java.text.BreakIterator

/**
 * How AURA types a text: which pieces, and how long to wait after each.
 *
 * - Contract: the pieces join to the text, no piece splits a character, and the waits add up to at most [MAX_MS].
 * - A line break never stands alone unless the text is nothing else: Chrome turns a lone one into the Enter key,
 *   which submits forms and sends chat messages.
 */
object TypingPace {
    data class Stroke(val piece: String, val pauseMs: Long)

    const val MAX_MS = 4_000L
    private const val NATURAL_MS = 55L
    private const val FAST_MS = 25L

    fun of(text: String): List<Stroke> {
        val letters = withLineBreaks(characters(text))
        if (letters.size * (NATURAL_MS + SWING) <= MAX_MS) {
            // An even beat looks like a machine; a fixed uneven one needs no randomness.
            return letters.mapIndexed { i, c -> Stroke(c, NATURAL_MS + (i * 7L) % (2 * SWING + 1) - SWING) }
        }
        val perStroke = (letters.size * FAST_MS + MAX_MS - 1) / MAX_MS
        return letters.chunked(perStroke.toInt()).map { Stroke(it.joinToString(""), FAST_MS) }
    }

    private fun characters(text: String): List<String> {
        val breaks = BreakIterator.getCharacterInstance().apply { setText(text) }
        return generateSequence(breaks.first()) { breaks.next().takeIf { it != BreakIterator.DONE } }
            .zipWithNext { a, b -> text.substring(a, b) }.toList()
    }

    /** Joins each line break to the character after it, and one at the very end to the character before. */
    private fun withLineBreaks(chars: List<String>): List<String> {
        val out = mutableListOf<String>()
        var held = ""
        chars.forEach { c -> if (c == "\n") held += c else { out += held + c; held = "" } }
        if (held.isEmpty()) return out
        return if (out.isEmpty()) listOf(held) else out.dropLast(1) + (out.last() + held)
    }

    private const val SWING = 15L
}
