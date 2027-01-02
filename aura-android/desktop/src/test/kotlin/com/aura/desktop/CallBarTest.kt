package com.aura.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.aura.aura_ui.presentation.components.CallBar
import com.aura.aura_ui.ui.theme.AuraShape
import com.aura.aura_ui.ui.theme.AuraUITheme
import com.aura.aura_ui.ui.theme.LocalAura
import com.aura.aura_ui.ui.theme.auraCard
import com.aura.aura_ui.voice.live.CallMic
import com.aura.aura_ui.voice.live.CallPhase
import com.aura.aura_ui.voice.live.CallState
import com.aura.aura_ui.voice.live.LiveProblem
import com.aura.aura_ui.voice.live.MicLook
import com.aura.aura_ui.voice.live.MicMode
import java.io.File
import javax.imageio.ImageIO
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** The call bar both apps draw, driven by the real mic rules. */
@OptIn(ExperimentalTestApi::class)
class CallBarTest {
    @get:Rule val rule = createComposeRule()
    private var mic by mutableStateOf(CallMic(MicMode.ALWAYS_OPEN))
    private var ended = 0
    private var typing = 0
    private var clock = 0L

    private fun show(mode: MicMode) {
        mic = CallMic(mode)
        rule.setContent {
            AuraUITheme(false) {
                CallBar(CallState(CallPhase.OPEN, mic.look), { 0.1f }, { ended++ }, { mic = mic.press(clock) }, { mic = mic.release(clock, it) }, { mic = mic.tap() }, Modifier.width(360.dp), onType = { typing++ })
            }
        }
    }

    private val button get() = rule.onNodeWithContentDescription("Microphone")
    private fun says() = button.fetchSemanticsNode().config[SemanticsProperties.StateDescription]

    @Test fun `a click mutes and says so, and End and typing are there`() {
        show(MicMode.ALWAYS_OPEN)
        assertEquals("on", says())
        rule.onNodeWithText("Listening").assertExists()
        button.performClick()
        rule.waitForIdle()
        assertEquals("muted", says())
        rule.onNodeWithText("Muted").performClick()
        rule.onNodeWithContentDescription("End call").performClick()
        rule.runOnIdle { assertEquals(1 to 1, typing to ended) }
    }

    @Test fun `each reason AURA mutes itself is named, and a click opens it anyway`() {
        show(MicMode.BETWEEN_TASKS)
        rule.runOnIdle { mic = mic.working(true) }
        rule.onNodeWithText("Muted while AURA works").assertExists()
        rule.runOnIdle { mic = mic.media(true) }
        rule.onNodeWithText("Muted while media plays").assertExists()
        button.performClick()
        rule.runOnIdle { assertEquals(MicLook.OPEN, mic.look) }
    }

    @Test fun `push to talk is open while held, even when the finger slides off`() {
        show(MicMode.PUSH_TO_TALK)
        rule.onNodeWithText("Hold to talk").assertExists()
        button.performTouchInput { down(center) }
        rule.runOnIdle { assertEquals(MicLook.OPEN, mic.look); clock = 2_000 }
        button.performTouchInput { moveTo(center + Offset(0f, -400f)) }
        rule.runOnIdle { assertEquals(MicLook.OPEN, mic.look) }
        button.performTouchInput { up() }
        rule.runOnIdle { assertEquals(MicLook.HOLD_TO_TALK, mic.look) }
    }

    @Test fun `push to talk works for a screen reader, which cannot hold`() {
        show(MicMode.PUSH_TO_TALK)
        button.performSemanticsAction(SemanticsActions.OnClick)
        rule.waitForIdle()
        assertEquals("on", says())
        button.performSemanticsAction(SemanticsActions.OnClick)
        rule.waitForIdle()
        assertEquals("off, hold to talk", says())
    }

    @Test fun `an ended call shows its whole reason, and only Close`() {
        rule.setContent {
            AuraUITheme(false) { CallBar(CallState(CallPhase.ENDED, trouble = LiveProblem.QUOTA.message), { 0f }, { ended++ }, {}, {}, {}, Modifier.width(360.dp)) }
        }
        rule.onNodeWithText(LiveProblem.QUOTA.message!!).assertExists()
        button.assertDoesNotExist()
        rule.onNodeWithContentDescription("Close").performClick()
        rule.runOnIdle { assertEquals(1, ended) }
    }

    @Test fun `pictures of every state, light and dark`() {
        var dark by mutableStateOf(false)
        val states = listOf(
            CallState(), CallState(CallPhase.OPEN), CallState(CallPhase.OPEN, caption = "Actually, make it seven and call it gym", byPerson = true),
            CallState(CallPhase.OPEN, speaking = true, caption = "Your alarm is set for seven tomorrow morning, and I called it gym so you know what it is for."),
            CallState(CallPhase.OPEN, MicLook.MUTED), CallState(CallPhase.OPEN, MicLook.MUTED_FOR_MEDIA), CallState(CallPhase.OPEN, MicLook.MUTED_FOR_WORK),
            CallState(CallPhase.OPEN, MicLook.HOLD_TO_TALK), CallState(CallPhase.ENDED, trouble = LiveProblem.QUOTA.message),
        )
        rule.setContent {
            AuraUITheme(dark) {
                Column(Modifier.testTag("all").width(392.dp).background(LocalAura.current.canvas).padding(16.dp), Arrangement.spacedBy(10.dp)) {
                    states.forEach { CallBar(it, { 0.1f }, {}, {}, {}, {}, Modifier.auraCard(AuraShape.Pill).padding(horizontal = 10.dp, vertical = 8.dp)) }
                }
            }
        }
        listOf(false, true).forEach { theme ->
            dark = theme
            rule.mainClock.autoAdvance = false
            rule.mainClock.advanceTimeBy(600)
            val file = File("build/window/call-bar-${if (theme) "dark" else "light"}.png").apply { parentFile.mkdirs() }
            ImageIO.write(rule.onNodeWithTag("all").captureToImage().toAwtImage(), "png", file)
        }
    }
}
