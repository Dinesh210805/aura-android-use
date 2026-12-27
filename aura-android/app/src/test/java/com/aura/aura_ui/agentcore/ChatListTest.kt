package com.aura.aura_ui.agentcore

import org.junit.Assert.assertEquals
import org.junit.Test

/** Where a task's end is drawn in its chat, and the word a chat's last task gets. */
class ChatListTest {
    private var id = 0L

    private fun row(kind: ItemKind, text: String, end: String? = null) = ItemRow(rowid = ++id, threadId = "t", atMs = id, kind = kind.name, text = text, tool = end)

    private fun drawn(vararg rows: ItemRow) = inTaskOrder(rows.toList()).map { it.text }

    private fun user(text: String) = row(ItemKind.USER, text)
    private fun run(text: String) = row(ItemKind.RUN, text, "ANSWERED")
    private fun aura(text: String) = row(ItemKind.ASSISTANT, text)

    @Test
    fun `a task's log sits at its end, under what was added while it ran`() {
        assertEquals(listOf("ask", "answer", "r1"), drawn(user("ask"), run("r1"), aura("answer")))
        assertEquals(
            listOf("one", "also this", "done one", "r1", "two", "done two", "r2"),
            drawn(user("one"), run("r1"), user("also this"), aura("done one"), user("two"), run("r2"), aura("done two")),
        )
    }

    @Test
    fun `a stopped task keeps its log, also when nothing came after it or a quiet turn follows`() {
        assertEquals(listOf("ask", "r1"), drawn(user("ask"), run("r1")))
        assertEquals(listOf("goal", "part one", "r1", "part two", "r2"), drawn(user("goal"), run("r1"), aura("part one"), run("r2"), aura("part two")))
        assertEquals(listOf("old", "answer"), drawn(user("old"), aura("answer")))
    }

    @Test
    fun `a chat says how its last task went, and nothing when it answered or is from before`() {
        fun head(end: String?, hasRun: Boolean = true) = ThreadHead("t", "Cab", 0, false, hasRun = hasRun, lastEnd = end)
        assertEquals(TaskState.STOPPED, head("CANCELLED").state(emptySet()))
        assertEquals(TaskState.RUNNING, head(null).state(setOf("t")))
        assertEquals(TaskState.INTERRUPTED, head(null).state(emptySet()))
        assertEquals(null, head("ANSWERED").state(emptySet()))
        assertEquals(null, head(null, hasRun = false).state(emptySet()))
    }
}
