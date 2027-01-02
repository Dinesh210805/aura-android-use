package com.aura.aura_ui.voice

import android.app.Application
import android.os.Looper
import com.aura.aura_ui.FakeKeystore
import com.aura.aura_ui.agent.conversation.CompanionConfig
import com.aura.aura_ui.agent.hitl.AskUserBroker
import com.aura.aura_ui.agent.llm.LlmEndpointCatalog
import com.aura.aura_ui.mcp.bridge.ProviderKeyStore
import com.aura.aura_ui.services.ControlLockStore
import com.aura.aura_ui.voice.live.AnswerResult
import com.aura.aura_ui.voice.live.CallHost
import com.aura.aura_ui.voice.live.CallTask
import com.aura.aura_ui.voice.live.FakeCallAudio
import com.aura.aura_ui.voice.live.FakeLive
import com.aura.aura_ui.voice.live.MicLook
import com.aura.aura_ui.voice.live.MicMode
import com.aura.aura_ui.voice.live.TaskAction
import com.aura.aura_ui.voice.live.taskEnded
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** A Gemini Live call as the phone holds it; Google and the sound are fakes. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VoiceLoopCallTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val google = FakeLive()
    private val audio = FakeCallAudio()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val loop by lazy { VoiceLoop(app, scope, Nobody, { audio }, google.url) { throw AssertionError("a call routes nothing: $it") } }

    private object Nobody : CallHost {
        override fun task(): CallTask? = null
        override suspend fun start(request: String) = true
        override suspend fun change(change: String) = false
        override suspend fun control(action: TaskAction) = true
        override suspend fun answer(answer: String) = AnswerResult.NO_QUESTION
        override suspend fun abilities() = ""
        override suspend fun ask(question: String): String? = null
    }

    @Before fun setUp() {
        FakeKeystore.install()
        ProviderKeyStore(app).setKey(LlmEndpointCatalog.GEMINI_ID, "AIza-test-key-for-the-fake-server")
        CompanionConfig(app).useGeminiLive = true
    }

    @After fun close() {
        loop.end()
        scope.cancel()
        google.close()
    }

    private fun until(what: String, check: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (!check()) {
            if (System.nanoTime() > end) throw AssertionError("never: $what")
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
    }

    private val mic get() = loop.call.value!!.state.value.mic

    private fun open(mode: MicMode = MicMode.ALWAYS_OPEN): FakeLive.Line {
        CompanionConfig(app).calls.micMode = mode
        val line = google.line()
        loop.start(greet = false)
        until("listening") { loop.inCall && loop.phase.value == if (mode == MicMode.PUSH_TO_TALK) VoiceLoop.Phase.IDLE else VoiceLoop.Phase.LISTENING }
        return line
    }

    @Test fun `a pause leaves the call open, and a finished task is told to it`() {
        val line = open()
        assertFalse("an open call must not switch touch-to-pause off", ControlLockStore.shared.userWithAura)
        loop.quiet()
        loop.tell("result", taskEnded("Set an alarm", "Done, 7:00."))
        assertTrue("The task \\\"Set an alarm\\\" ended" in line.waitFor("clientContent"))
        assertEquals(MicLook.OPEN, mic)
        loop.end()
        until("the sound is given back") { audio.closed }
        assertNull(loop.call.value)
        assertEquals(VoiceLoop.Phase.OFF, loop.phase.value)
    }

    @Test fun `a card reaches the call with its buttons, and a purchase needs a tap`() {
        val line = open()
        val asking = scope.async { AskUserBroker.shared.ask("Buy in Shop?", listOf("Buy", "Cancel"), timeoutMs = 60_000, needsTap = true) }
        until("asked") { AskUserBroker.shared.pending.value != null }
        until("told") { line.sent.any { "clientContent" in it } }
        val told = line.waitFor("clientContent")
        assertTrue(told, "Buttons: Buy; Cancel." in told && "needs a tap" in told)
        AskUserBroker.shared.answer(AskUserBroker.shared.pending.value!!.id, "Cancel")
        until("over") { asking.isCompleted }
    }

    @Test fun `typing closes the mic and gives it back`() {
        open()
        loop.typing(true)
        until("closed") { mic == MicLook.MUTED && audio.mic == null }
        loop.typing(false)
        until("open again") { mic == MicLook.OPEN && audio.mic != null }
    }

    @Test fun `holding to talk survives AURA's own tap, which takes the finger away`() {
        open(MicMode.PUSH_TO_TALK)
        loop.call.value!!.press()
        until("held") { mic == MicLook.OPEN }
        loop.releaseMic(cancelled = true)
        Thread.sleep(200)
        assertEquals(MicLook.OPEN, mic)
        loop.call.value!!.press()
        loop.releaseMic(cancelled = false)
        until("closed by the next tap") { mic == MicLook.HOLD_TO_TALK }
    }

    @Test fun `a call that a problem ended stays for the bar to say why`() {
        val line = open()
        line.socket.close(1011, "You exceeded your current quota")
        until("ended") { !loop.inCall }
        shadowOf(Looper.getMainLooper()).idle()
        assertNotNull(loop.call.value!!.state.value.trouble)
        until("off") { loop.phase.value == VoiceLoop.Phase.OFF && !loop.active }
    }
}
