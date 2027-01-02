package com.aura.aura_ui.voice

import android.Manifest
import android.app.Application
import android.os.Looper
import android.telecom.TelecomManager
import com.aura.aura_ui.FakeKeystore
import com.aura.aura_ui.agent.conversation.CompanionConfig
import com.aura.aura_ui.agent.llm.LlmEndpointCatalog
import com.aura.aura_ui.agentcore.LockedContact
import com.aura.aura_ui.agentcore.LockedReply
import com.aura.aura_ui.mcp.bridge.ProviderKeyStore
import java.time.Duration
import java.util.Collections
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** A conversation on the locked phone; the ears, the mouth and the model are fakes. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LockedTalkTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val mom = LockedContact("Mom", "+911234567890")

    private val events = Collections.synchronizedList(mutableListOf<String>())
    private val notes = Collections.synchronizedList(mutableListOf<String>())
    private val ends = mutableListOf<String?>()
    private var reply: LockedReply = LockedReply.Say("The torch is on.")
    private lateinit var loop: VoiceLoop
    private lateinit var voice: FakeVoice

    private inner class FakeVoice(val listener: VoiceIo.Listener, val opens: Boolean) : VoiceIo {
        override var listening = false
        override var speaking = false
        override suspend fun open(): Boolean = opens.also { if (!it) listener.onTrouble("No speech model.") }
        override fun listen(on: Boolean) { listening = on }
        override fun say(text: String) { speaking = true; events += "say $text" }
        override fun stopSpeaking() { if (speaking) { speaking = false; listener.onSpoken(false) } }
        override fun close() { events += "closed" }
        fun saidAll() { speaking = false; listener.onSpoken(true) }
    }

    private fun talk(opens: Boolean = true) = LockedTalk(
        scope,
        loop = { brain -> VoiceLoop(app, scope, host = null, voices = { FakeVoice(it, opens).also { v -> voice = v } }, brain = brain).also { loop = it } },
        answer = { reply },
        note = { heard, said -> notes += "$heard > $said" },
        place = { events += "call ${it.name}"; true },
        onEnd = { ends += it },
    )

    @Before fun setUp() {
        // Live is what this user normally talks with; the locked phone must not open it.
        FakeKeystore.install()
        ProviderKeyStore(app).setKey(LlmEndpointCatalog.GEMINI_ID, "AIza-test-key-that-goes-nowhere")
        CompanionConfig(app).useGeminiLive = true
    }

    @After fun close() { if (::loop.isInitialized) loop.end(); scope.cancel() }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun pass(seconds: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(seconds))

    private fun until(what: String, check: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (!check()) {
            if (System.nanoTime() > end) throw AssertionError("never: $what; $events")
            idle()
            Thread.sleep(5)
        }
    }

    private fun hear(words: String) {
        until("listening") { loop.phase.value == VoiceLoop.Phase.LISTENING }
        val before = events.size
        voice.listener.onHeard(words)
        until("answered") { events.size > before }
        idle()
    }

    @Test fun `an answer is spoken, kept for the owner, and silence ends the talk`() {
        val talk = talk().also { it.start() }
        hear("torch on")
        assertNull("no Gemini Live", loop.call.value)
        assertEquals(listOf("say The torch is on."), events.toList())
        assertEquals("The torch is on.", talk.look.value.said)
        voice.saidAll()
        idle()
        assertTrue(voice.listening)
        assertEquals(emptyList<String?>(), ends)
        pass(9)
        assertEquals(listOf<String?>(null), ends)
        assertEquals(listOf("torch on > The torch is on."), notes.toList())
    }

    @Test fun `nobody speaking ends it`() {
        talk().start()
        until("listening") { loop.phase.value == VoiceLoop.Phase.LISTENING }
        pass(11)
        assertEquals(listOf<String?>(null), ends)
    }

    @Test fun `a call is placed once, after the voice is closed`() {
        reply = LockedReply.Call(mom)
        val talk = talk().also { it.start() }
        hear("call Mom")
        assertEquals("Mom", talk.look.value.calling)
        pass(5)
        assertFalse("still speaking", "call Mom" in events)
        voice.saidAll()
        idle()
        assertEquals(listOf("say Calling Mom.", "closed", "call Mom"), events.toList())
        assertEquals(listOf<String?>(null), ends)
    }

    @Test fun `talking over it stops the call`() {
        reply = LockedReply.Call(mom)
        talk().start()
        hear("call Mom")
        voice.stopSpeaking()
        pass(20)
        assertFalse("call Mom" in events)
        assertEquals(listOf<String?>(null), ends)
    }

    @Test fun `closing it stops the call and reports nothing`() {
        reply = LockedReply.Call(mom)
        val talk = talk().also { it.start() }
        hear("call Mom")
        talk.end()
        pass(20)
        assertFalse("call Mom" in events)
        assertEquals(emptyList<String?>(), ends)
    }

    @Test fun `an unlock hands on the words that were heard`() {
        reply = LockedReply.Unlock
        talk().start()
        hear("message Ravi that I'm late")
        voice.saidAll()
        idle()
        assertEquals(listOf<String?>("message Ravi that I'm late"), ends)
    }

    @Test fun `a newer request replaces one that needed the unlock`() {
        reply = LockedReply.Unlock
        talk().start()
        hear("message Ravi")
        voice.stopSpeaking()
        reply = LockedReply.Say("Okay.")
        hear("no, leave it")
        voice.saidAll()
        pass(9)
        assertEquals(listOf<String?>(null), ends)
    }

    @Test fun `a phone that cannot listen says so and ends`() {
        val talk = talk(opens = false).also { it.start() }
        idle()
        assertTrue(talk.deaf)
        assertEquals(listOf<String?>(null), ends)
    }

    @Test fun `a talk does not last for ever`() {
        talk().start()
        repeat(60) {
            if (ends.isEmpty()) {
                hear("la la la")
                voice.saidAll()
                pass(6)
            }
        }
        assertEquals(1, ends.size)
    }

    @Test fun `without the permission nobody is called`() {
        assertFalse(LockedTalk.call(app, mom))
        shadowOf(app).grantPermissions(Manifest.permission.CALL_PHONE)
        assertTrue(LockedTalk.call(app, mom))
        assertEquals(1, shadowOf(app.getSystemService(TelecomManager::class.java)).allOutgoingCalls.size)
    }
}
