package com.aura.aura_ui.agentcore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The ids of connected services and the names of their tools. */
class ConnectorNamesTest {
    @Test
    fun `an id gives itself back`() {
        for (name in listOf("Notes", "My Notes", "  Work: Calendar & Mail! ", "a very long name, more than twenty", "nineteen characters_ more")) {
            val id = ConnectorStore.idFor(name)!!
            assertEquals(id, ConnectorStore.idFor(id))
            assertEquals(id, ConnectorStore.idFor(ConnectorStore.nameOf(id)))
        }
        assertEquals("my_notes", ConnectorStore.idFor("My Notes"))
    }

    @Test
    fun `a name AURA uses itself, and no name, have no id`() {
        for (name in listOf("phone", " Phone ", "", "!!!")) assertNull(ConnectorStore.idFor(name))
    }

    @Test
    fun `every tool has a name of its own that providers take, and the server's name comes back`() {
        val names = ToolNames("notes")
        val tools = listOf("add_note", "notes.add", "notes/add", "x".repeat(90), "x".repeat(91), "メモ", "追加", "a__b")
        val given = tools.map(names::of)
        assertEquals("notes__add_note", given.first())
        assertEquals(tools.size, given.toSet().size)
        given.forEach { assertTrue(it, Regex("[a-zA-Z0-9_-]{1,64}").matches(it)) }
        assertEquals(tools, given.map(names::serverName))
        assertNotEquals(names.of("notes.add"), names.of("notes/add"))
        assertEquals("the same after a restart", given, tools.map(ToolNames("notes")::of))
    }

    @Test
    fun `a cut never leaves half an emoji`() {
        for (edge in 18..22) {
            val cut = ContextAssembler.clamp("x".repeat(19) + "😀".repeat(20), edge)
            assertEquals(cut, ContextAssembler.wholeText(cut))
        }
        assertEquals("a?b😀", ContextAssembler.wholeText("a\uD83Db😀"))
    }
}
