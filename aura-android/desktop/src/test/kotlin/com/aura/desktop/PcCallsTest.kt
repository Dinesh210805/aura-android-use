package com.aura.desktop

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.aura.aura_ui.agent.llm.LlmEndpointCatalog
import com.aura.aura_ui.agentcore.ItemKind
import com.aura.aura_ui.presentation.navigation.AuraRoutes
import com.aura.aura_ui.voice.live.FakeCallAudio
import com.aura.aura_ui.voice.live.FakeLive
import com.aura.aura_ui.voice.live.LiveModel
import com.aura.aura_ui.voice.live.MicMode
import com.aura.desktop.ui.Desk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A call in the window: the real chat, agent and call; Google, the provider and the sound are fakes. */
@OptIn(ExperimentalTestApi::class)
class PcCallsTest : DeskTest() {
    private val google = FakeLive()
    private val audio = FakeCallAudio()
    private val talkButton = SemanticsMatcher("talk button") { it.config.getOrNull(SemanticsActions.OnClick)?.label == "Talk with AURA" }

    override fun makeDesk(scope: CoroutineScope) = Desk(core, scope) { PcCalls(core, it, scope, { audio }, google.url) }

    @After fun hangUp() = google.close()

    private fun talk(): FakeLive.Line {
        core.keys.setKey(LlmEndpointCatalog.GEMINI_ID, "AIza-test-key-for-the-fake-server")
        val line = google.line()
        rule.onNode(talkButton).performClick()
        line.waitFor("just started")
        line.says("Good evening.")
        waitFor("Good evening.")
        return line
    }

    @Test fun `a request made aloud runs in the chat, and its reply is told to the call`() {
        val line = talk()
        provider.says("The top story is about bees.")
        line.heard("What is the top story today?")
        line.calls("start_task", "request" to "What is the top story today?")
        assertTrue("Started" in line.waitFor("toolResponse"))
        val news = line.waitFor("clientContent")
        assertTrue(news, "[AURA]" in news && "The top story is about bees." in news)
        waitFor("The top story is about bees.")
        assertEquals("What is the top story today?", items(ItemKind.USER).single().text)
        picture("call")
        rule.onNodeWithContentDescription("End call").performClick()
        rule.waitUntil(20_000) { audio.closed && desk.calls.current.value == null }
        rule.onNode(talkButton).assertExists()
    }

    @Test fun `an approval is told aloud but only a click answers it`() {
        val line = talk()
        provider.calls("schedule_task", """{"prompt":"Tell me the top story","daily_at":"08:00"}""").says("Okay, I won't.")
        line.heard("Every day at 8 tell me the top story")
        line.calls("start_task", "request" to "Every day at 8 tell me the top story")
        assertTrue("needs a tap" in line.waitFor("clientContent"))
        line.heard("Yes, allow it")
        line.calls("answer_question", "answer" to "Allow")
        assertTrue("needs a tap" in line.waitFor("needs a tap"))
        assertTrue(runBlocking { core.jobs.list() }.isEmpty())
        rule.onNodeWithText("Cancel").performClick()
        assertTrue("Okay, I won't." in line.waitFor("clientContent"))
        assertTrue(runBlocking { core.jobs.list() }.isEmpty())
    }

    @Test fun `cancel stops the task, and pause is refused`() {
        val line = talk()
        provider.hangs()
        line.heard("Write me a long poem")
        line.calls("start_task", "request" to "Write me a long poem")
        line.waitFor("toolResponse")
        line.calls("control_task", "action" to "pause")
        assertTrue("not possible here" in line.waitFor("toolResponse"))
        line.calls("control_task", "action" to "cancel")
        assertTrue("Done: cancel" in line.waitFor("toolResponse"))
        rule.waitUntil(20_000) { !desk.chat.running.value }
    }

    @Test fun `a lone stop ends the task even when the model does nothing`() {
        val line = talk()
        provider.hangs()
        line.heard("Write me a long poem")
        line.calls("start_task", "request" to "Write me a long poem")
        line.waitFor("toolResponse")
        line.says("On it.")
        line.heard("Stop.")
        rule.waitUntil(20_000) { !desk.chat.running.value }
    }

    @Test fun `without a Gemini key the talk button opens the page to add one`() {
        rule.onNode(talkButton).performClick()
        rule.waitUntil(20_000) { desk.route == AuraRoutes.apiKeys(LlmEndpointCatalog.GEMINI_ID) }
    }

    @Test fun `the choices are saved, and a new mic mode reaches the open call`() {
        talk()
        rule.runOnIdle { desk.goTo(AuraRoutes.AGENT_VOICE) }
        waitFor("Microphone in a call")
        picture("voice-calls")
        rule.onNodeWithText("Push to talk").performClick()
        rule.waitUntil(20_000) { audio.mic == null }
        rule.onNodeWithText("Gemini Live 1").performClick()
        rule.runOnIdle { desk.back() }
        waitFor("Hold to talk")
        assertEquals(MicMode.PUSH_TO_TALK to LiveModel.GEMINI_LIVE_1, core.calls.micMode to core.calls.model)
    }
}
