package com.aura.aura_ui.agentcore

import ai.koog.agents.core.tools.ToolDescriptor
import ai.koog.prompt.Prompt
import ai.koog.prompt.executor.clients.LLMClient
import ai.koog.prompt.llm.LLMCapability
import ai.koog.prompt.llm.LLMProvider
import ai.koog.prompt.llm.LLModel
import ai.koog.prompt.message.Message
import ai.koog.prompt.message.MessagePart
import ai.koog.prompt.message.ResponseMetaInfo
import ai.koog.prompt.params.LLMParams
import ai.koog.prompt.streaming.StreamFrame
import androidx.room.Room
import java.io.IOException
import java.util.Collections
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The loop end to end with a scripted model and a fake phone: what survives when something goes wrong. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AgentEngineTest {
    private val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AgentCoreDatabase::class.java)
        .allowMainThreadQueries().build()
    private val threads = ThreadStore(db.dao(), kotlin.io.path.createTempDirectory().toFile())

    @After fun close() = db.close()

    /** Every prompt the main model was sent, as text, oldest first. */
    private val prompts = Collections.synchronizedList(mutableListOf<String>())
    private var stream: () -> Flow<StreamFrame> = { flow { throw IllegalStateException("no stream") } }
    private var streamed = 0

    private fun model(label: String, brain: suspend (String) -> Message.Assistant): ResolvedModel {
        val client = object : LLMClient() {
            override fun llmProvider(): LLMProvider = LLMProvider.OpenAI
            override suspend fun execute(prompt: Prompt, model: LLModel, tools: List<ToolDescriptor>) = brain(textOf(prompt.messages))
            override fun executeStreaming(prompt: Prompt, model: LLModel, tools: List<ToolDescriptor>) = stream().also { streamed++ }
            override suspend fun moderate(prompt: Prompt, model: LLModel) = error("unused")
            override fun close() = Unit
        }
        val capabilities = listOf(LLMCapability.Tools, LLMCapability.ToolChoice, LLMCapability.Completion)
        return ResolvedModel(LLModel(LLMProvider.OpenAI, label, capabilities, 100_000), client, label, 100_000, vision = false, params = LLMParams())
    }

    private fun textOf(messages: List<Message>) = messages.joinToString("\n") { m ->
        m.parts.joinToString("\n") { part ->
            when (part) {
                is MessagePart.Text -> part.text
                is MessagePart.Tool.Call -> "CALL ${part.tool} ${part.args}"
                is MessagePart.Tool.Result -> "RESULT ${part.tool}: ${part.output}"
                else -> ""
            }
        }
    }

    private fun say(text: String) = Message.Assistant(text, ResponseMetaInfo.Empty)
    private var ids = 0
    private fun call(tool: String, args: String = "{}") = Message.Assistant(MessagePart.Tool.Call("c${ids++}", tool, args), ResponseMetaInfo.Empty)

    private var phone = FakeTools("phone", listOf(toolSpec("tap"), toolSpec("web_search", ToolRisk.READ)))

    private fun engine(source: ToolSource = phone, fast: ResolvedModel? = null, telemetry: AgentTelemetry? = null, isPaused: () -> Boolean = { false }, brain: suspend (String) -> Message.Assistant): AgentEngine {
        val main = model("main") { prompt -> prompts += prompt; brain(prompt) }
        return AgentEngine(
            models = object : ModelProvider {
                override fun resolve(role: ModelRole) = when (role) {
                    ModelRole.MAIN -> main
                    ModelRole.FAST -> fast
                    else -> null
                }
            },
            hub = ToolHub(sources = { listOf(source) }, broker = UserBroker(), settings = { SafetySettings(ApprovalMode.BYPASS) }),
            threads = threads,
            memory = MemoryStore(db.dao()),
            device = { DeviceSnapshot(0, "UTC") },
            telemetry = telemetry,
            isPaused = isPaused,
        )
    }

    private suspend fun saved(threadId: String) = textOf(threads.loadContext(threadId).messages)

    @Test
    fun `a request whose first model call failed is still known to the next turn`() = runBlocking {
        val chat = threads.create("chat").id
        var down = true
        val engine = engine { if (down) throw IOException("unable to resolve host") else say("Booked.") }
        val failed = engine.runTurn(chat, "Book a cab to the airport").toList().last() as AgentEvent.TurnEnded
        assertEquals(TurnEnd.FAILED, failed.end)
        down = false
        engine.runTurn(chat, "try again").toList()
        assertTrue(prompts.last(), "Book a cab to the airport" in prompts.last())
        assertTrue(prompts.last(), "stopped before it was finished" in prompts.last().substringBefore("try again"))
    }

    @Test
    fun `a provider's error page is told as a sentence, not as its JSON`() = runBlocking {
        val chat = threads.create("chat").id
        val engine = engine { throw IllegalStateException("Error from client: X\nStatus code: 400\nError body:\n[{\"error\":{\"code\":400}}]") }
        val said = (engine.runTurn(chat, "Open Maps").toList().last() as AgentEvent.TurnEnded).message.orEmpty()
        assertTrue(said, "error 400" in said && "{" !in said)
    }

    @Test
    fun `an action cut off by Stop is saved as one that may have happened`() = runBlocking {
        val chat = threads.create("chat").id
        val tapping = CompletableDeferred<Unit>()
        val slow = object : ToolSource {
            override val id = "phone"
            override suspend fun list() = listOf(toolSpec("tap"))
            override suspend fun call(name: String, args: kotlinx.serialization.json.JsonObject, turn: TurnState): SourceResult {
                tapping.complete(Unit)
                awaitCancellation()
            }
        }
        val run = async(Dispatchers.Default) { engine(slow) { call("tap", """{"som_id":7}""") }.runTurn(chat, "Send it to Ravi").toList() }
        withTimeout(20_000) { tapping.await() }
        // Already on disk while the tap runs, so a killed app knows it too.
        assertTrue(saved(chat), "RESULT tap: ${ContextAssembler.INTERRUPTED}" in saved(chat))
        run.cancelAndJoin()
        val left = saved(chat)
        assertTrue(left, "Send it to Ravi" in left && "\"som_id\":7" in left && ContextAssembler.INTERRUPTED in left)
    }

    @Test
    fun `the real result replaces the interrupted note`() = runBlocking {
        val chat = threads.create("chat").id
        var asked = 0
        engine { if (asked++ == 0) call("tap", """{"som_id":7}""") else say("Done.") }.runTurn(chat, "Press it").toList()
        val left = saved(chat)
        assertTrue(left, "RESULT tap: done" in left && ContextAssembler.INTERRUPTED !in left && left.endsWith("Done."))
    }

    @Test
    fun `what the user adds while the last reply is written reaches the model, and later it is refused`() = runBlocking {
        val chat = threads.create("chat").id
        lateinit var engine: AgentEngine
        var asked = 0
        engine = engine {
            if (asked++ == 0) {
                assertTrue(engine.steer(chat, "Not him, Ravi"))
                say("I messaged Rahul.")
            } else {
                say("I messaged Ravi.")
            }
        }
        val events = engine.runTurn(chat, "Message Rahul").toList()
        assertEquals(2, prompts.size)
        assertTrue(prompts.last(), "Not him, Ravi" in prompts.last())
        assertEquals("I messaged Ravi.", (events.last() as AgentEvent.TurnEnded).message)
        assertFalse(engine.steer(chat, "too late"))
        val shown = db.dao().items(chat).first().map { it.text }
        assertEquals(listOf("Message Rahul", "Not him, Ravi", "I messaged Rahul.", "I messaged Ravi."), shown.filter { it.contains(' ') })
    }

    private suspend fun runs(chat: String) = db.dao().items(chat).first().filter { it.kind == ItemKind.RUN.name }

    @Test
    fun `an answered, a failed and a stopped task each leave their mark in the chat`() = runBlocking {
        val chat = threads.create("chat").id
        var next: suspend () -> Message.Assistant = { say("Done.") }
        val engine = engine { next() }
        engine.runTurn(chat, "one").toList()
        next = { throw IOException("503") }
        engine.runTurn(chat, "two").toList()
        val asked = CompletableDeferred<Unit>()
        next = { asked.complete(Unit); awaitCancellation() }
        val stopped = async(Dispatchers.Default) { engine.runTurn(chat, "three").toList() }
        withTimeout(20_000) { asked.await() }
        assertEquals(null, runs(chat).last().tool)
        assertEquals(setOf(chat), engine.runningThreads.value)
        stopped.cancelAndJoin()
        assertEquals(emptySet<String>(), engine.runningThreads.value)
        assertEquals(listOf("ANSWERED", "FAILED", "CANCELLED"), runs(chat).map { it.tool })
        assertEquals(3, runs(chat).map { it.text }.distinct().size)
    }

    @Test
    fun `a stopped chat is named from its request, and the next turn improves the name`() = runBlocking {
        val chat = threads.create().id
        var fastUp = false
        val named = Collections.synchronizedList(mutableListOf<String>())
        val fast = model("fast") { prompt -> named += prompt; if (fastUp) say("Pizza order") else throw IOException("503") }
        val asked = CompletableDeferred<Unit>()
        var next: suspend () -> Message.Assistant = { asked.complete(Unit); awaitCancellation() }
        val engine = engine(fast = fast) { next() }
        val stopped = async(Dispatchers.Default) { engine.runTurn(chat, "order a pizza for me").toList() }
        withTimeout(20_000) { asked.await() }
        stopped.cancelAndJoin()
        withTimeout(20_000) { while (named.isEmpty()) delay(20) }
        assertEquals("order a pizza for me", threads.thread(chat)?.title)
        fastUp = true
        next = { say("Ordered.") }
        engine.runTurn(chat, "continue").toList()
        // The model knows what was asked, and that it is no longer to be done unasked.
        assertTrue(prompts.last(), Regex("order a pizza for me.*stopped before it was finished.*continue", RegexOption.DOT_MATCHES_ALL).containsMatchIn(prompts.last()))
        withTimeout(20_000) { while (threads.thread(chat)?.title != "Pizza order") delay(20) }
        assertTrue(named.last(), "order a pizza for me" in named.last())
    }

    @Test
    fun `a task handed to the overlay is one task`() = runBlocking {
        val chat = threads.create("chat").id
        var asked = 0
        val screen = FakeTools("phone", listOf(toolSpec("tap", toolset = ToolHub.SCREEN)))
        val engine = engine(screen) { if (asked++ == 0) call("load_toolset", """{"name":"screen"}""") else say("Done.") }
        val first = engine.runTurn(chat, "tap it", handOffScreen = true).toList().last()
        assertEquals(TurnEnd.HANDED_OFF, (first as AgentEvent.TurnEnded).end)
        assertEquals(listOf("HANDED_OFF"), runs(chat).map { it.tool })
        engine.runTurn(chat, "tap it", continuesHandOff = true).toList()
        assertEquals(listOf("ANSWERED"), runs(chat).map { it.tool })
        // And one the overlay would not take ends as failed.
        asked = 0
        engine.runTurn(chat, "tap again", handOffScreen = true).toList()
        engine.handOffEnded(chat, TurnEnd.FAILED)
        assertEquals(listOf("ANSWERED", "FAILED"), runs(chat).map { it.tool })
        engine.runTurn(chat, "something else").toList()
        assertTrue(prompts.last(), "stopped before it was finished" in prompts.last().substringAfter("tap again").substringBefore("something else"))
        // The overlay's turn has begun and ended: there is nothing left to end.
        engine.handOffEnded(chat, TurnEnd.CANCELLED)
        assertEquals("ANSWERED", runs(chat).last().tool)
    }

    @Test
    fun `a touch in the middle of a step holds the task, and letting go carries it on`() = runBlocking {
        val held = java.util.concurrent.atomic.AtomicBoolean()
        val refused = CompletableDeferred<Unit>()
        var taps = 0
        val screen = FakeTools("phone", listOf(toolSpec("tap", toolset = ToolHub.SCREEN))) { _, _ ->
            if (taps++ == 0) SourceResult("tapped") else { held.set(true); refused.complete(Unit); SourceResult("Stop here", isError = true) }
        }
        var asked = 0
        val engine = engine(screen, isPaused = held::get) {
            when (asked++) {
                0 -> call("load_toolset", """{"name":"screen"}""")
                1, 2 -> call("tap")
                else -> say("Done.")
            }
        }
        val run = async(Dispatchers.Default) { engine.runTurn(threads.create("chat").id, "tap it").toList() }
        withTimeout(20_000) { refused.await() }
        delay(600)
        assertEquals("the model was asked while the user held the phone", 3, prompts.size)
        assertTrue(run.isActive)
        held.set(false)
        assertEquals(AgentEvent.TurnEnded(TurnEnd.ANSWERED, "Done."), withTimeout(20_000) { run.await() }.last())
        assertTrue(prompts.last(), "handed it back" in prompts.last())
    }

    @Test
    fun `tasks running side by side are logged with their own model calls`() = runBlocking {
        val telemetry = AgentTelemetry(kotlin.io.path.createTempDirectory().toFile(), "test")
        val both = CompletableDeferred<Unit>()
        val waiting = java.util.concurrent.atomic.AtomicInteger()
        val engine = engine(telemetry = telemetry) { if (waiting.incrementAndGet() == 2) both.complete(Unit); both.await(); say("Done.") }
        listOf("order pizza", "find a cab").map { ask -> async(Dispatchers.Default) { engine.runTurn(threads.create(ask).id, ask).toList() } }
            .forEach { withTimeout(20_000) { it.await() } }
        // Koog hands the spans over a moment after a turn ended.
        withTimeout(20_000) { while (telemetry.recent().sumOf { it.modelCalls } < 2) delay(50) }
        telemetry.recent().forEach { run ->
            val inputs = run.steps.filter { it.kind == LogKind.MODEL }.map { step -> step.details.first { it.first == "model input" }.second }
            assertEquals(1, inputs.size)
            assertTrue(run.request, run.request in inputs.single())
        }
        assertEquals(2, telemetry.recent().size)
    }

    @Test
    fun `a message stopped while it waits for its turn is still in the chat`() = runBlocking {
        val chat = threads.create("chat").id
        val hold = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        val engine = engine { started.complete(Unit); hold.await(); say("Done.") }
        val first = async(Dispatchers.Default) { engine.runTurn(chat, "order pizza").toList() }
        withTimeout(20_000) { started.await() }
        val waiting = launch(start = CoroutineStart.UNDISPATCHED) { engine.runTurn(chat, "and garlic bread").toList() }
        yield()
        waiting.cancelAndJoin()
        hold.complete(Unit)
        withTimeout(20_000) { first.await() }
        assertTrue("and garlic bread" in db.dao().items(chat).first().map { it.text })
        assertEquals(1, runs(chat).size)
    }

    @Test
    fun `a message added to a turn that then fails is kept for the next one`() = runBlocking {
        val chat = threads.create("chat").id
        lateinit var engine: AgentEngine
        engine = engine { engine.steer(chat, "use the blue one"); throw IOException("503") }
        engine.runTurn(chat, "Pick a shirt").toList()
        assertTrue(saved(chat), "use the blue one" in saved(chat))
    }

    @Test
    fun `two turns in one chat run one after the other, two chats run side by side`() = runBlocking {
        val chat = threads.create("a").id
        val other = threads.create("b").id
        val hold = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        val engine = engine { prompt ->
            if ("order pizza" in prompt && "add garlic bread" !in prompt) { started.complete(Unit); hold.await(); say("Pizza ordered.") } else say("two")
        }
        val first = async(Dispatchers.Default) { engine.runTurn(chat, "order pizza").toList() }
        withTimeout(20_000) { started.await() }
        val second = async(Dispatchers.Default) { engine.runTurn(chat, "add garlic bread").toList() }
        withTimeout(20_000) { engine.runTurn(other, "elsewhere").toList() }
        assertFalse(second.isCompleted)
        hold.complete(Unit)
        withTimeout(20_000) { first.await(); second.await() }
        assertTrue(prompts.last(), listOf("order pizza", "Pizza ordered.", "add garlic bread").all { it in prompts.last() })
    }

    @Test
    fun `a tool's own timeout fails the call and not the turn`() = runBlocking {
        val chat = threads.create("chat").id
        val slow = FakeTools("phone", listOf(toolSpec("web_search", ToolRisk.READ))) { _, _ -> runBlocking { withTimeout(1) { awaitCancellation() } } }
        var asked = 0
        val end = engine(slow) { if (asked++ == 0) call("web_search") else say("It did not answer.") }.runTurn(chat, "Look it up").toList().last()
        assertEquals(AgentEvent.TurnEnded(TurnEnd.ANSWERED, "It did not answer."), end)
        assertTrue(prompts.last(), "web_search failed" in prompts.last())
    }

    @Test
    fun `streaming goes off only for a model whose stream is broken, not after an outage`() = runBlocking {
        val engine = engine { say("Hi.") }
        suspend fun turn() = engine.runTurn(threads.create("chat").id, "hello", stream = true).toList()
        stream = { flow { throw IOException("503 Service Unavailable") } }
        turn(); turn()
        assertEquals(2, streamed)
        stream = { flow { throw IllegalStateException("Field 'index' is required") } }
        turn(); turn()
        assertEquals(3, streamed)
    }

    @Test
    fun `fifteen web lookups with new answers are not going in circles`() = runBlocking {
        var n = 0
        val web = FakeTools("web", listOf(toolSpec("web_search", ToolRisk.READ).copy(resultOrigin = Origin.WEB))) { _, _ -> SourceResult("page ${n++}") }
        var asked = 0
        engine(web) { if (asked++ < 20) call("web_search", """{"q":"$asked"}""") else say("Found.") }.runTurn(threads.create("chat").id, "Research").toList()
        assertFalse(ContextAssembler.STUCK in prompts.last())
        asked = 0
        prompts.clear()
        val same = FakeTools("web", listOf(toolSpec("web_search", ToolRisk.READ).copy(resultOrigin = Origin.WEB))) { _, _ -> SourceResult("nothing") }
        engine(same) { if (asked++ < 20) call("web_search", """{"q":"$asked"}""") else say("Nothing.") }.runTurn(threads.create("chat").id, "Research").toList()
        assertTrue(ContextAssembler.STUCK in prompts.last())
    }
}
