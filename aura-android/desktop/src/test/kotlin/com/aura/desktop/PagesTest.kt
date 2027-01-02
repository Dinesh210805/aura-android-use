package com.aura.desktop

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.aura.aura_ui.agentcore.MemoryKind
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.rightClick
import com.aura.aura_ui.presentation.navigation.AuraRoutes
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The agent's own pages, in the window. */
@OptIn(ExperimentalTestApi::class)
class PagesTest : DeskTest() {
    private fun open(route: String) = rule.runOnIdle { desk.goTo(route) }

    /** The list itself: its words are in the list of chats too, so waiting for those proves nothing. */
    private fun waitForRuns() {
        rule.waitUntil(20_000) { !desk.agentPages.log.value.isNullOrEmpty() }
        waitFor("Keep logs")
        rule.waitForIdle()
    }

    @Test
    fun `a drafted skill can be kept`() {
        assertNull(core.learning.drafts.save("pay-the-bill", "Pays the power bill", "1. Open the power company's page\n2. Pay"))
        open(AuraRoutes.AGENT_SKILLS)
        waitFor("AURA drafted 1 skill")
        assertTrue("no Keep before the steps were seen", rule.onAllNodesWithText("Keep").fetchSemanticsNodes().isEmpty())
        rule.onNodeWithText("pay-the-bill").performClick()
        waitFor("Open the power company's page")
        picture("skills")
        rule.onNodeWithText("Keep").performClick()
        // Not by reading the folder over and over: Windows does not delete a file somebody is reading.
        rule.waitUntil(20_000) { desk.agentPages.drafts.value.isEmpty() }
        assertEquals(listOf("pay-the-bill"), core.skills.list().map { it.name })
        assertTrue(core.learning.drafts.list().isEmpty())
    }

    @Test
    fun `a memory is edited and pinned`() {
        runBlocking {
            core.memory.save(MemoryKind.USER, "Prefers tea over coffee")
            core.memory.save(MemoryKind.USER, "Works in Goa in January", staged = true)
        }
        open(AuraRoutes.AGENT_MEMORY)
        waitFor("Prefers tea over coffee")
        picture("memory")
        rule.onNodeWithText("Prefers tea over coffee").performClick()
        rule.onNode(hasSetTextAction()).performTextReplacement("Prefers green tea")
        rule.onNodeWithText("Pin this memory").performClick()
        rule.onNodeWithText("Save").performClick()
        waitFor("Pinned")
        assertTrue(runBlocking { core.memory.all() }.any { it.text == "Prefers green tea" && it.pinned })
        rule.onNodeWithText("Keep").performClick()
        rule.waitUntil(20_000) { runBlocking { core.memory.staged() }.isEmpty() }
    }

    @Test
    fun `a run opens with its steps`() {
        provider.calls("memory", """{"ops":[{"action":"add","kind":"user","text":"Is called Sam"}]}""").says("Noted, Sam.")
        send("My name is Sam")
        waitFor("Noted, Sam.")
        rule.waitUntil(20_000) { core.telemetry.recent(1).singleOrNull()?.end != null }
        open(AuraRoutes.RUN_LOGS)
        waitForRuns()
        picture("run-logs")
        rule.onAllNodesWithText("My name is Sam").onLast().performClick()
        waitFor("AURA'S ANSWER")
        waitFor("Noted, Sam.")
        picture("run")
        rule.onAllNodesWithText("Actions").onLast().performClick()
        rule.waitUntil(20_000) { rule.onAllNodesWithText("memory", substring = true, ignoreCase = true).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun `a schedule is added and cancelled`() {
        open(AuraRoutes.SCHEDULES)
        waitFor("Nothing scheduled")
        rule.onNode(hasSetTextAction() and hasContentDescription("What to do")).performTextInput("Tell me the top news")
        rule.onNode(hasSetTextAction() and hasContentDescription("When:", substring = true)).performTextInput("08:30")
        rule.onNodeWithText("Schedule").performClick()
        waitFor("Daily at 08:30")
        assertEquals(8 * 60 + 30, runBlocking { core.jobs.list() }.single().dailyAtMinute)
        picture("schedules")
        rule.onNodeWithContentDescription("Cancel this task").performClick()
        rule.waitUntil(20_000) { runBlocking { core.jobs.list() }.isEmpty() }
    }

    @Test
    fun `deleting logs removes them`() {
        provider.says("Paris.")
        send("Capital of France?")
        waitFor("Paris.")
        rule.waitUntil(20_000) { core.telemetry.recent(1).singleOrNull()?.end != null }
        open(AuraRoutes.RUN_LOGS)
        waitForRuns()
        rule.onAllNodesWithText("Capital of France?").onLast().performMouseInput { rightClick() }
        waitFor("1 selected")
        rule.onNodeWithText("Delete").performClick()
        waitFor("are removed from this PC")
        rule.onAllNodesWithText("Delete").onLast().performClick()
        waitFor("No runs yet")
        assertTrue(core.telemetry.recent().isEmpty())
    }
}
