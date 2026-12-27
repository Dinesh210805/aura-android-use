package com.aura.aura_ui.agentcore

import org.junit.Assert.assertEquals
import org.junit.Test

/** Where a task's end is drawn in its chat, and the word a chat's last task gets. */
class ChatListTest {
    private var id = 0L

    private fun row(kind: ItemKind, text: String, end: String? = null) = ItemRow(rowid = ++id, threadId = "t", atMs = id, kind = kind.name, text = text, tool = end)

    private fun drawn(vararg rows: ItemRow) = inTaskOrder(rows.toList()).map { it.text }

    private fun user(text: String) = row(ItemKind.USER, text)
    private fun aura(text: String) = row(ItemKind.ASSISTANT, text)

    @Test
    fun `a finished task's log stays where the task ended`() {
        assertEquals(listOf("ask", "answer", "r1", "btw", "aside"), drawn(user("ask"), aura("answer"), row(ItemKind.RUN, "r1", "ANSWERED"), user("btw"), aura("aside")))
        assertEquals(listOf("old", "answer"), drawn(user("old"), aura("answer")))
    }

    @Test
    fun `a task the app died in keeps its log under what it did`() {
        assertEquals(listOf("ask", "part", "r1"), drawn(user("ask"), row(ItemKind.RUN, "r1"), aura("part")))
        assertEquals(
            listOf("ask", "part", "r1", "continue", "done", "r2"),
            drawn(user("ask"), row(ItemKind.RUN, "r1"), aura("part"), user("continue"), aura("done"), row(ItemKind.RUN, "r2", "ANSWERED")),
        )
    }

    @Test
    fun `a chat says how its last task went, and nothing when it answered or is from before`() {
        fun head(end: String?, hasRun: Boolean = true) = ThreadHead("t", "Cab", 0, false, hasRun = hasRun, lastEnd = end)
        assertEquals(TaskState.STOPPED, head("CANCELLED").state(emptySet()))
        assertEquals(TaskState.HANDED_OVER, head("HANDED_OFF").state(emptySet()))
        assertEquals(TaskState.RUNNING, head(null).state(setOf("t")))
        assertEquals(TaskState.INTERRUPTED, head(null).state(emptySet()))
        assertEquals(null, head("ANSWERED").state(emptySet()))
        assertEquals(null, head(null, hasRun = false).state(emptySet()))
    }
}
