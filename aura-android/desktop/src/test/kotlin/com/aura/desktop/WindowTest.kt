package com.aura.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.unit.dp
import com.aura.aura_ui.agentcore.ItemKind
import com.aura.aura_ui.agentcore.MemoryKind
import com.aura.aura_ui.agentcore.TurnEnd
import com.aura.aura_ui.ui.theme.AuraUITheme
import com.aura.desktop.ui.Desk
import com.aura.desktop.ui.DeskView
import com.aura.desktop.ui.Page
import java.io.File
import javax.imageio.ImageIO
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The window with the real engine and database behind it; only the provider is a local fake. */
@OptIn(ExperimentalTestApi::class)
class WindowTest {
    @get:Rule
    val folder = TemporaryFolder()

    @get:Rule
    val rule = createComposeRule()

    private val provider = FakeProvider()
    private lateinit var core: DesktopCore
    private lateinit var desk: Desk
    private var dark by mutableStateOf(false)

    @Before
    fun open() {
        // Nothing listens on port 1, so a phone bridge running on this PC stays out of the test.
        core = DesktopCore(folder.root, emptyMap(), bridgeUrl = "http://127.0.0.1:1")
        provider.useIn(core)
        rule.setContent {
            val scope = rememberCoroutineScope()
            desk = androidx.compose.runtime.remember { Desk(core, scope) }
            AuraUITheme(dark) { Box(Modifier.requiredSize(1000.dp, 740.dp).testTag("window")) { DeskView(desk) } }
        }
    }

    @After
    fun close() = provider.close()

    private fun send(text: String) {
        rule.onNode(hasSetTextAction() and hasContentDescription("Message")).performTextInput(text)
        rule.onNodeWithContentDescription("Send").performClick()
    }

    private fun waitFor(text: String) = rule.waitUntil(20_000) { rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }

    private fun picture(name: String) = listOf(false, true).forEach { theme ->
        dark = theme
        rule.waitForIdle()
        val file = File("build/window/$name-${if (theme) "dark" else "light"}.png").apply { parentFile.mkdirs() }
        ImageIO.write(rule.onNodeWithTag("window").captureToImage().toAwtImage(), "png", file)
    }

    private fun items(kind: ItemKind) = runBlocking { core.threads.items(desk.chat!!).first() }.filter { it.kind == kind.name }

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
        waitFor("What is the capital of France?")
        waitFor("Back to the chat")
        picture("log")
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
        waitFor("Waiting for you")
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
        rule.waitUntil(20_000) { desk.working.isEmpty() }
        assertEquals(TurnEnd.CANCELLED.name, items(ItemKind.RUN).single().tool)
    }

    @Test
    fun `chats are renamed, found and deleted from the list`() {
        val id = runBlocking {
            core.threads.create("Trip to Goa")
            core.threads.create("Rent").id
        }
        waitFor("Rent")
        rule.onNodeWithContentDescription("Options for Rent").performClick()
        rule.onNodeWithText("Rename").performClick()
        rule.onNode(hasSetTextAction() and hasContentDescription("Chat name")).performTextInput("July ")
        rule.onNodeWithText("Save").performClick()
        rule.waitUntil(20_000) { "July" in runBlocking { core.threads.thread(id)!!.title } }
        rule.onNode(hasSetTextAction() and hasContentDescription("Search chats")).performTextInput("July")
        rule.waitUntil(20_000) { rule.onAllNodesWithText("Trip to Goa").fetchSemanticsNodes().isEmpty() }
        rule.onNode(hasContentDescription("Options for", substring = true)).performClick()
        rule.onNodeWithText("Delete").performClick()
        rule.onNode(hasText("Delete") and !hasText("undone", substring = true)).performClick()
        rule.waitUntil(20_000) { runBlocking { core.threads.thread(id) } == null }
    }

    @Test
    fun `settings show what AURA has`() {
        runBlocking {
            core.memory.save(MemoryKind.USER, "Prefers tea over coffee")
            core.memory.save(MemoryKind.USER, "Works in Goa in January", staged = true)
            core.jobs.add("Tell me the top news", null, 8 * 60)
        }
        rule.runOnIdle { desk.page = Page.Settings }
        waitFor("Prefers tea over coffee")
        waitFor("Not connected")
        waitFor("Daily at 08:00")
        picture("settings")
        rule.onNodeWithText("Keep").performScrollTo().performClick()
        rule.waitUntil(20_000) { runBlocking { core.memory.staged() }.isEmpty() }
        picture("settings-end")
    }
}
