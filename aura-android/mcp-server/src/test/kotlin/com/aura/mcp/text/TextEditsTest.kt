package com.aura.mcp.text

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class TextEditsTest {

    private val note = TextState("Meet Monday. Not monday night.")

    private fun after(action: TextAction, state: TextState, find: String? = null, text: String = "", nth: Int? = null, place: TextPlace = TextPlace.CURSOR) =
        assertIs<EditPlan.Edit>(TextEdits.plan(action, state, find, text, nth, place)).applyTo(state)

    private fun why(find: String, nth: Int? = null, state: TextState = note) =
        assertIs<EditPlan.Refused>(TextEdits.plan(TextAction.REPLACE, state, find, "x", nth)).why

    @Test fun `replaces only the phrase and leaves the cursor after it`() {
        val r = after(TextAction.REPLACE, note, "Monday", "Friday")
        assertEquals("Meet Friday. Not monday night.", r.text)
        assertEquals(11, r.start)
        assertEquals(r.start, r.end)
    }

    @Test fun `an exact match wins over one in another case, which is used when it is the only one`() {
        assertEquals("Meet Monday. Not Sunday night.", after(TextAction.REPLACE, note, "monday", "Sunday").text)
        assertEquals("Monday", after(TextAction.SELECT, TextState("Meet Monday"), "MONDAY").selected)
    }

    @Test fun `several matches change nothing unless nth picks one`() {
        val twice = TextState("a cat and a cat")
        assertTrue("2 times" in why("cat", state = twice))
        assertEquals("a cat and a dog", after(TextAction.REPLACE, twice, "cat", "dog", nth = 2).text)
        assertTrue("no number 3" in why("cat", 3, twice))
        assertTrue("no number 0" in why("cat", 0, twice))
    }

    @Test fun `a missing phrase is refused`() = assertTrue("not in the field" in why("Tuesday"))

    @Test fun `without a phrase the selection is the target, else the whole field`() {
        val selected = TextState("one two three", 4, 7)
        assertEquals("one 2 three", after(TextAction.REPLACE, selected, text = "2").text)
        assertEquals("two", after(TextAction.COPY, selected).selected)
        assertEquals("", after(TextAction.DELETE, TextState("one two")).text)
        assertEquals("one two three", after(TextAction.SELECT, selected).selected)
    }

    @Test fun `inserts at the start, the end, the cursor and beside a phrase`() {
        val s = TextState("bc", 1)
        assertEquals("abc", after(TextAction.INSERT, s, text = "a", place = TextPlace.START).text)
        assertEquals("bcd", after(TextAction.INSERT, s, text = "d", place = TextPlace.END).text)
        assertEquals("bXc", after(TextAction.INSERT, s, text = "X").text)
        assertEquals("bXc", after(TextAction.INSERT, s, find = "b", text = "X").text)
        assertEquals("bXc", after(TextAction.INSERT, s, find = "c", text = "X", place = TextPlace.START).text)
    }

    @Test fun `a new line can carry its text`() =
        assertEquals("milk\neggs", after(TextAction.NEW_LINE, TextState("milk"), text = "eggs", place = TextPlace.END).text)

    @Test fun `paste goes over the selection, never over the whole field`() {
        assertEquals("one 2 three", after(TextAction.PASTE, TextState("one two three", 4, 7), text = "2").text)
        assertEquals("one!", after(TextAction.PASTE, TextState("one"), text = "!").text)
        assertEquals("one!", after(TextAction.PASTE, TextState("one", 0, 2), text = "!", place = TextPlace.END).text)
    }

    @Test fun `emoji and an empty field`() {
        assertEquals("hi 🎉 bob", after(TextAction.REPLACE, TextState("hi 👩‍👩‍👧 bob"), "👩‍👩‍👧", "🎉").text)
        assertEquals("a", after(TextAction.REPLACE, TextState(""), text = "a").text)
    }
}
