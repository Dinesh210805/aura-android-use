package com.aura.desktop

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import com.aura.aura_ui.agentcore.ToolFace
import com.aura.aura_ui.presentation.components.BubbleState
import com.aura.aura_ui.presentation.components.ToolBubble
import com.aura.aura_ui.presentation.components.ToolBubbles
import com.aura.aura_ui.ui.theme.AuraUITheme
import java.io.File
import javax.imageio.ImageIO
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** The bubbles' list logic, and a picture of them in both themes for a person to look at. */
@OptIn(ExperimentalTestApi::class)
class ToolBubblesTest {
    @get:Rule val rule = createComposeRule()

    private val gmail = ToolFace("Gmail · fetch emails", service = "gmail")
    private val search = ToolFace("Web search")

    @Test
    fun `calls keep their order, and a finished one keeps its place`() {
        var list = ToolBubbles.started(emptyList(), "a", "GMAIL_FETCH_EMAILS", gmail)
        list = ToolBubbles.started(list, "b", "web_search", search)
        list = ToolBubbles.finished(list, "a", ok = true)

        assertEquals(listOf("a", "b"), list.map { it.callId })
        assertEquals(listOf(BubbleState.DONE, BubbleState.RUNNING), list.map { it.state })
    }

    @Test
    fun `two calls at once are both running`() {
        var list = ToolBubbles.started(emptyList(), "a", "web_search", search)
        list = ToolBubbles.started(list, "b", "GMAIL_FETCH_EMAILS", gmail)

        assertEquals(listOf(BubbleState.RUNNING, BubbleState.RUNNING), list.map { it.state })
        list = ToolBubbles.finished(list, "b", ok = true)
        assertEquals(listOf(BubbleState.RUNNING, BubbleState.DONE), list.map { it.state })
    }

    @Test
    fun `at most three show, and a running call is never dropped for a finished one`() {
        var list = emptyList<ToolBubble>()
        listOf("d1", "d2", "d3").forEach { id ->
            list = ToolBubbles.started(list, id, "web_search", search)
            list = ToolBubbles.finished(list, id, ok = true)
        }
        list = ToolBubbles.started(list, "r1", "web_search", search)

        assertEquals(listOf("d2", "d3", "r1"), list.map { it.callId })
        assertEquals(BubbleState.RUNNING, list.last().state)

        // Four calls at once: only the newest three are kept, and they are all still running.
        list = listOf("r2", "r3", "r4").fold(list) { acc, id -> ToolBubbles.started(acc, id, "web_search", search) }
        assertEquals(listOf("r2", "r3", "r4"), list.map { it.callId })
        assertTrue(list.all { it.state == BubbleState.RUNNING })
    }

    @Test
    fun `a failed call stays in the list as failed`() {
        var list = ToolBubbles.started(emptyList(), "x", "GMAIL_FETCH_EMAILS", gmail)
        list = ToolBubbles.finished(list, "x", ok = false)

        assertEquals(BubbleState.FAILED, list.single().state)
        assertEquals("Gmail, fetch emails, failed", ToolBubbles.spoken(list.single()))
    }

    @Test
    fun `finishing an unknown call changes nothing`() {
        val list = ToolBubbles.started(emptyList(), "a", "web_search", search)
        assertEquals(list, ToolBubbles.finished(list, "nope", ok = true))
    }

    @Test
    fun `the thinking bubble shows while the run is active and no call is running`() {
        val running = ToolBubbles.started(emptyList(), "a", "web_search", search)
        val done = ToolBubbles.finished(running, "a", ok = true)

        assertTrue(ToolBubbles.thinking(emptyList(), active = true))
        assertFalse(ToolBubbles.thinking(running, active = true))
        assertTrue(ToolBubbles.thinking(done, active = true))
        assertFalse(ToolBubbles.thinking(emptyList(), active = false))
    }

    @Test
    fun `a screen reader hears the title as a list`() {
        val bubble = ToolBubble("a", "GMAIL_FETCH_EMAILS", gmail)
        assertEquals("Gmail, fetch emails", ToolBubbles.spoken(bubble))
        assertEquals("Gmail, fetch emails, done", ToolBubbles.spoken(bubble.copy(state = BubbleState.DONE)))
    }

    @Test
    fun `the bubbles look right in light and dark`() {
        listOf(false, true).forEach { dark ->
            rule.mainClock.autoAdvance = false
            rule.setContent {
                AuraUITheme(dark) {
                    Column(
                        Modifier.testTag("bubbles").width(392.dp).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        ToolBubbles(emptyList(), thinking = true)
                        ToolBubbles(
                            listOf(ToolBubble("g", "GMAIL_FETCH_EMAILS", gmail, BubbleState.RUNNING)),
                            thinking = false,
                        )
                        ToolBubbles(
                            listOf(
                                ToolBubble("a", "GMAIL_FETCH_EMAILS", gmail, BubbleState.DONE),
                                ToolBubble("b", "web_search", search, BubbleState.RUNNING),
                            ),
                            thinking = false,
                        )
                        ToolBubbles(
                            listOf(ToolBubble("n", "NOTION_CREATE_PAGE", ToolFace("Notion · create page", service = "notion"), BubbleState.FAILED)),
                            thinking = true,
                        )
                        ToolBubbles(
                            listOf(
                                ToolBubble("c", "resolve_contact", ToolFace("Contacts"), BubbleState.DONE),
                                ToolBubble("l", "launch_app", ToolFace("Opening an app", app = "WhatsApp", takesScreen = true), BubbleState.RUNNING),
                            ),
                            thinking = false,
                        )
                    }
                }
            }
            rule.mainClock.advanceTimeBy(900)
            val file = File("build/bubbles/bubbles-${if (dark) "dark" else "light"}.png").apply { parentFile.mkdirs() }
            ImageIO.write(rule.onNodeWithTag("bubbles").captureToImage().toAwtImage(), "png", file)
            assertTrue(file.length() > 0)
        }
    }
}
