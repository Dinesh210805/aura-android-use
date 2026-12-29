package com.aura.desktop

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.input.key.Key
import com.aura.aura_ui.agentcore.ItemKind
import com.aura.aura_ui.agentcore.MemoryKind
import com.aura.aura_ui.agentcore.TurnEnd
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.rightClick
import com.aura.aura_ui.presentation.navigation.AuraRoutes
import org.junit.Assert.assertFalse
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The chat and the list beside it, in the window. */
@OptIn(ExperimentalTestApi::class)
class WindowTest : DeskTest() {
    @Test
    fun `sending a message shows the reply`() {
        provider.says("The capital is **Paris**.\n- On the Seine\n- About 2 million people\n```\ncurl https://example.org\n```")
        send("What is the capital of France?")
        waitFor("The capital is Paris.")
        waitFor("View log")
        assertTrue("\"stream\":true" in provider.requests.first())
        picture("chat")
        rule.waitUntil(20_000) { core.telemetry.recent(1).single().modelCalls == 1 }
        rule.onNodeWithText("View log").performClick()
        waitFor("Run log")
        waitFor("What is the capital of France?")
        picture("log")
        rule.onNodeWithContentDescription("Back").performClick()
        waitFor("On the Seine")
    }

    @Test
    fun `Enter sends`() {
        provider.says("Hello.")
        val box = rule.onNode(hasSetTextAction() and hasContentDescription("Message"))
        box.performTextInput("Hi")
        box.performKeyInput { pressKey(Key.Enter) }
        waitFor("Hello.")
    }

    @Test
    fun `a card's Cancel refuses it`() {
        provider.calls("schedule_task", """{"prompt":"Tell me the top story","daily_at":"08:00"}""").says("Okay, I won't.")
        send("Every day at 8, tell me the top story")
        waitFor("Needs your OK")
        // On the card and in the status line, which must not say the step was done.
        rule.waitUntil(20_000) { rule.onAllNodesWithText("Waiting for you").fetchSemanticsNodes().size == 2 }
        picture("card")
        rule.onNodeWithText("Cancel").performClick()
        waitFor("Okay, I won't.")
        assertTrue(runBlocking { core.jobs.list() }.isEmpty())
    }

    @Test
    fun `stop ends the task`() {
        provider.hangs()
        send("Write a long story")
        rule.waitUntil(20_000) { provider.requests.isNotEmpty() }
        rule.onNodeWithContentDescription("Stop").performClick()
        waitFor("Stopped")
        rule.waitUntil(20_000) { !desk.chat.running.value }
        assertEquals(TurnEnd.CANCELLED.name, items(ItemKind.RUN).single().tool)
    }

    @Test
    fun `chats are renamed, found and deleted from the list`() {
        val id = runBlocking {
            core.threads.create("Trip to Goa")
            core.threads.create("Rent").id
        }
        waitFor("Rent")
        picture("empty")
        rule.onNodeWithText("Rent").performMouseInput { rightClick() }
        rule.onNodeWithText("Rename").performClick()
        rule.onNode(hasSetTextAction() and hasContentDescription("Name")).performTextReplacement("July rent")
        rule.onNodeWithText("Save").performClick()
        rule.waitUntil(20_000) { runBlocking { core.threads.thread(id)!!.title } == "July rent" }
        rule.onNodeWithText("View all").performClick()
        waitFor("Today")
        picture("chats")
        rule.onNode(hasSetTextAction() and hasContentDescription("Search chats")).performTextInput("July")
        // The list beside the page still names every chat; the page only what was found.
        rule.waitUntil(20_000) { rule.onAllNodesWithText("Trip to Goa").fetchSemanticsNodes().size == 1 }
        rule.onAllNodesWithText("July rent").onLast().performMouseInput { rightClick() }
        rule.onNodeWithText("Delete").performClick()
        waitFor("is removed from this PC")
        rule.onAllNodesWithText("Delete").onLast().performClick()
        rule.waitUntil(20_000) { runBlocking { core.threads.thread(id) } == null }
    }

    @Test
    fun `editing the last message replaces it`() {
        provider.says("Berlin.").says("Paris.")
        send("Capital of Germany?")
        waitFor("Berlin.")
        waitFor("View log")
        rule.onNodeWithContentDescription("Edit message").performClick()
        rule.onNode(hasSetTextAction() and hasContentDescription("Message")).performTextReplacement("Capital of France?")
        rule.onNodeWithContentDescription("Send").performClick()
        waitFor("Paris.")
        assertEquals(listOf("Capital of France?"), items(ItemKind.USER).map { it.text })
        assertEquals(listOf("Paris."), items(ItemKind.ASSISTANT).map { it.text })
        assertFalse("Germany" in provider.requests.last())
    }

    @Test
    fun `find goes to the match`() {
        val id = runBlocking {
            core.threads.create("Long chat").id.also { id ->
                core.threads.append(id, ItemKind.USER, "Where is the lighthouse?")
                repeat(40) { core.threads.append(id, ItemKind.ASSISTANT, "Line $it of a long talk") }
            }
        }
        rule.runOnIdle { desk.openChat(id) }
        waitFor("Line 39")
        assertTrue("the first message is scrolled away", rule.onAllNodesWithText("Where is the lighthouse?").fetchSemanticsNodes().isEmpty())
        rule.onNodeWithContentDescription("Find in chat").performClick()
        rule.onAllNodes(hasSetTextAction()).onFirst().performTextInput("lighthouse")
        waitFor("1 of 1")
        rule.waitUntil(20_000) { rule.onAllNodesWithText("Where is the lighthouse?").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("Where is the lighthouse?").assertIsDisplayed()
    }

    @Test
    fun `the model sheet changes the model`() {
        waitFor("fake")
        rule.onNodeWithText("fake").performClick()
        waitFor("fake-large")
        rule.onNodeWithText("fake-large").performClick()
        rule.waitUntil(20_000) { core.keys.getSelectedModel(FakeProvider.ID) == "fake-large" }
        provider.says("Hello.")
        send("Hi")
        waitFor("Hello.")
        assertTrue("\"model\":\"fake-large\"" in provider.requests.single())
    }

    @Test
    fun `settings show what AURA has`() {
        runBlocking {
            core.memory.save(MemoryKind.USER, "Prefers tea over coffee")
            core.memory.save(MemoryKind.USER, "Works in Goa in January", staged = true)
            core.jobs.add("Tell me the top news", null, 8 * 60)
        }
        rule.runOnIdle { desk.goTo(AuraRoutes.SETTINGS) }
        waitFor("Prefers tea over coffee")
        waitFor("Not connected")
        waitFor("Daily at 08:00")
        picture("settings")
        rule.onNodeWithText("Keep").performScrollTo().performClick()
        rule.waitUntil(20_000) { runBlocking { core.memory.staged() }.isEmpty() }
        picture("settings-end")
    }
}
