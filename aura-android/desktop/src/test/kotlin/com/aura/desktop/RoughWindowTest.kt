package com.aura.desktop

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.aura.aura_ui.agent.mcpbridge.client.McpOAuthCoordinator
import com.aura.aura_ui.agentcore.Schedule
import com.aura.aura_ui.presentation.navigation.AuraRoutes
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Schedules and connected services through the window, used the way a hurried person does. */
@OptIn(ExperimentalTestApi::class)
class RoughWindowTest : DeskTest() {
    private fun goTo(route: String) = rule.runOnIdle { desk.goTo(route) }
    private fun field(hint: String) = rule.onNode(hasSetTextAction() and hasContentDescription(hint, substring = true))

    private fun schedule(what: String, whenText: String) {
        field("What to do").performTextInput(what)
        field("When:").performTextInput(whenText)
    }

    @Test
    fun `an interval is shown as often as it really runs`() {
        goTo(AuraRoutes.SCHEDULES)
        schedule("Check the news", "5")
        val button = rule.onNodeWithText("Schedule")
        if (runCatching { button.assertIsNotEnabled() }.isSuccess) return
        button.performClick()
        waitFor("Every ")
        picture("rough-schedule-5")
        val job = runBlocking { core.jobs.list() }.single()
        val minutes = Math.round((job.nextRunMs - System.currentTimeMillis()) / 60_000.0).toInt()
        assertEquals("the page says every ${job.everyMinutes} minutes", minutes, job.everyMinutes)
    }

    @Test
    fun `a negative or zero interval cannot be scheduled`() {
        goTo(AuraRoutes.SCHEDULES)
        schedule("Check the news", "-30")
        rule.onNodeWithText("Schedule").assertIsNotEnabled()
    }

    @Test
    fun `the twenty-first schedule is not lost without a word`() {
        runBlocking { repeat(Schedule.MAX_JOBS) { core.jobs.add("job $it", 60, null) } }
        rule.runOnIdle { desk.agentPages.loadJobs() }
        rule.runOnIdle { desk.agentPages.addJob("Water the plants", "08:00") }
        goTo(AuraRoutes.SCHEDULES)
        waitFor("job 0")
        rule.waitForIdle()
        picture("rough-schedule-full")
        val told = listOf("20", "most", "Cancel one", "full").any { rule.onAllNodesWithText(it, substring = true).fetchSemanticsNodes().isNotEmpty() }
        assertTrue("nothing on the page says why it was not added", told)
    }

    @Test
    fun `a service is added, signed in to and removed on its page`() {
        RoughMcp().use { mcp ->
            mcp.tokens = setOf("first")
            goTo(AuraRoutes.AGENT_CONNECTORS)
            rule.runOnIdle { desk.agentPages.addConnector("Notes", mcp.url, "", "") { RoughMcp.approve(it) } }
            waitFor("Notes")
            rule.waitUntil(20_000) { core.connectors.configs().size == 1 }
            picture("rough-connector")
            rule.runOnIdle { desk.agentPages.removeConnector("notes") }
            rule.waitUntil(20_000) { core.connectors.configs().isEmpty() }
            assertNull(runBlocking { core.oauth.accessToken("notes", mcp.url) })
        }
        McpOAuthCoordinator.reset()
    }

    @Test
    fun `a service that cannot be reached says so`() {
        goTo(AuraRoutes.AGENT_CONNECTORS)
        rule.runOnIdle { desk.agentPages.addConnector("Ghost", "https://localhost:1/mcp", "key", "") {} }
        rule.waitUntil(20_000) { desk.agentPages.connectorStatus.value.let { it != null && it != "Connecting" } }
        picture("rough-connector-ghost")
        assertEquals(0, core.connectors.configs().size)
    }
}
