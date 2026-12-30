package com.aura.aura_ui.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TypingPaceTest {
    private fun joined(text: String) = TypingPace.of(text).joinToString("") { it.piece }

    @Test fun `short text goes key by key at a natural pace`() {
        val strokes = TypingPace.of("Friday")
        assertEquals("Friday".map(Char::toString), strokes.map { it.piece })
        assertTrue(strokes.all { it.pauseMs in 40..70 })
        assertTrue("an even beat looks like a machine", strokes.map { it.pauseMs }.distinct().size > 1)
    }

    @Test fun `any length is planned within four seconds and stays whole`() {
        listOf(1, 57, 58, 80, 160, 161, 500, 10_000).forEach { n ->
            val text = "abcde fghi".repeat(n / 10 + 1).take(n)
            assertTrue("$n characters", TypingPace.of(text).sumOf { it.pauseMs } <= TypingPace.MAX_MS)
            assertEquals(text, joined(text))
        }
    }

    @Test fun `an emoji is never split`() {
        val text = "hi 🎉 there 👍".repeat(30)
        assertEquals(text, joined(text))
        assertFalse(TypingPace.of(text).any { it.piece.last().isHighSurrogate() || it.piece.first().isLowSurrogate() })
    }

    @Test fun `a line break never goes alone, or Chrome would press Enter`() {
        listOf("a\nb", "a\n", "\na", "a\n\nb\n").forEach { text ->
            assertEquals(text, joined(text))
            assertFalse(TypingPace.of(text).any { it.piece.isNotEmpty() && it.piece.all { c -> c == '\n' } })
        }
        assertEquals("\n", joined("\n"))
        assertEquals("", joined(""))
    }
}
