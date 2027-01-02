package com.aura.desktop

import com.aura.aura_ui.agentcore.ApprovalMode
import com.aura.aura_ui.agentcore.MemoryKind
import com.aura.aura_ui.agentcore.TalkStyle
import java.io.File
import java.time.LocalDate
import java.util.Collections
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The real engine, database and terminal on this PC; only the provider is a local fake. */
class DesktopCoreTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val provider = FakeProvider()
    private val printed: MutableList<String> = Collections.synchronizedList(mutableListOf())

    @After
    fun stop() = provider.close()

    /** One run of the program on the same data folder. */
    private fun <T> session(env: Map<String, String> = emptyMap(), body: suspend CoroutineScope.(DesktopCore, Terminal) -> T): T = runBlocking {
        withTimeout(60_000) {
            testCore(folder.root, env).let { core ->
                provider.useIn(core)
                body(core, Terminal(core) { printed += it })
            }
        }
    }

    @Test
    fun `a request gets its reply`() {
        provider.says("Paris.")
        assertTrue(session { _, terminal -> terminal.run("What is the capital of France?") })
        assertTrue(printed.toString(), "Paris." in printed)
        assertTrue("on the user's computer" in provider.requests.single())
        // With nothing connected there is no group of tools to load, so the prompt lists none.
        assertFalse("\\n\\n<toolsets>\\n" in provider.requests.single())
    }

    @Test
    fun `the model calls of a run are stored before the program can close`() {
        provider.says("Paris.")
        session { core, terminal ->
            terminal.run("What is the capital of France?")
            // Well under the five seconds a batch waits.
            withTimeout(2_000) { while (core.telemetry.recent(1).single().modelCalls != 1) delay(20) }
        }
    }

    @Test
    fun `a saved memory is in the next session's prompt`() {
        session { core, _ -> core.memory.save(MemoryKind.USER, "Prefers tea over coffee") }
        provider.says("Tea.")
        session { _, terminal -> terminal.run("What should I drink?") }
        assertTrue("Prefers tea over coffee" in provider.requests.single())
    }

    @Test
    fun `a chat is still there after a restart`() {
        provider.says("Nice to meet you.").says("You said Sam.")
        val id = session { core, terminal ->
            terminal.run("My name is Sam")
            core.threads.threads().first().single().id
        }
        session { core, terminal ->
            assertTrue("Nice to meet you." in core.threads.recentTranscript(id))
            assertTrue(terminal.run("What is my name?", id))
        }
        assertTrue("My name is Sam" in provider.requests.last())
    }

    @Test
    fun `a card that is refused changes nothing`() {
        provider.calls("schedule_task", """{"prompt":"Tell me the top story","daily_at":"08:00"}""").says("Okay, I won't.")
        session { core, terminal ->
            val lines = Channel<String>(Channel.UNLIMITED)
            val chat = launch { terminal.chat(lines.consumeAsFlow()) }
            lines.send("Every morning at 8 tell me the top story")
            core.broker.pending.first { it.isNotEmpty() }
            lines.send("cancel")
            lines.close()
            chat.join()
            assertEquals(emptyList<Any>(), core.jobs.list())
        }
        assertTrue(printed.toString(), "Okay, I won't." in printed)
    }

    @Test
    fun `a card that is allowed runs the step`() {
        provider.calls("schedule_task", """{"prompt":"Tell me the top story","daily_at":"08:00"}""").says("Done.")
        session { core, terminal ->
            val lines = Channel<String>(Channel.UNLIMITED)
            val chat = launch { terminal.chat(lines.consumeAsFlow()) }
            lines.send("Every morning at 8 tell me the top story")
            core.broker.pending.first { it.isNotEmpty() }
            lines.send("allow")
            lines.close()
            chat.join()
            assertEquals(8 * 60, core.jobs.list().single().dailyAtMinute)
        }
    }

    @Test
    fun `a denied person is never messaged`() = runBlocking {
        FakeBridge(tellsControls = true, tools = listOf("read_screen", "open_deeplink")).use { bridge ->
            val core = DesktopCore(folder.root, emptyMap(), modeForThisRun = ApprovalMode.BYPASS, bridgeUrl = bridge.url)
            provider.useIn(core)
            val link = """{"uri":"whatsapp://send?text=Good morning Priya"}"""
            core.choices.deniedContacts = setOf(" Priya ", "")
            assertEquals(setOf("Priya"), core.choices.deniedContacts)
            provider.calls("open_deeplink", link).says("I can't message Priya.")
            withTimeout(60_000) { Terminal(core) { printed += it }.run("Say good morning to Priya") }
            assertTrue(provider.requests.last(), "does not let AURA message Priya" in provider.requests.last())
            assertFalse(bridge.calls.toString(), "open_deeplink" in bridge.calls)

            // The list is what stopped it: without the name the same link goes out.
            core.choices.deniedContacts = emptySet()
            provider.calls("open_deeplink", link).says("Sent.")
            withTimeout(60_000) { Terminal(core) { printed += it }.run("Say good morning to Priya") }
            assertTrue(provider.requests.last(), "open_deeplink" in bridge.calls)
        }
    }

    @Test
    fun `the talk style reaches the prompt`() {
        session { core, _ -> core.choices.talkStyle = TalkStyle.BRIEF }
        provider.says("Paris.")
        session { _, terminal -> terminal.run("What is the capital of France?") }
        assertTrue("Be terse." in provider.requests.single())
    }

    @Test
    fun `a task the program died in is offered again`() {
        provider.hangs()
        session { core, _ ->
            val id = core.threads.create().id
            assertNull(core.interrupted())
            val task = launch { core.send(id, "Plan my week", stream = true).collect {} }
            withTimeout(10_000) { while (provider.requests.isEmpty()) delay(20) }
            // The next start of the program, on the same folder, with the task never having ended.
            val next = testCore(folder.root)
            assertEquals(id to "Plan my week", next.interrupted())
            next.forgetInterrupted(id)
            assertNull(next.interrupted())
            task.cancel()
        }
    }

    @Test
    fun `a task another open AURA is running is not offered`() {
        val marks = RunningMarks(File(folder.root, "running"))
        marks.mark("chat", "Plan my week")
        val file = File(folder.root, "running/chat")
        file.writeText("${ProcessHandle.current().parent().get().pid()}\nPlan my week")
        assertNull(marks.left())
        file.writeText("${Long.MAX_VALUE}\nPlan my week")
        assertEquals("chat" to "Plan my week", marks.left())
    }

    @Test
    fun `old logs are deleted after the days the user chose`() {
        val traces = File(folder.root, "traces").apply { mkdirs() }
        fun log(daysAgo: Long) = File(traces, "steps-${LocalDate.now().minusDays(daysAgo)}.jsonl").apply { writeText("") }
        val (recent, older) = log(3) to log(20)
        session { core, _ -> core.keepLogDays = 30; core.telemetry.prune() }
        assertTrue(recent.exists() && older.exists())
        // The choice is kept, and a shorter one deletes.
        session { core, _ -> assertEquals(30L, core.keepLogDays); core.keepLogDays = 7; core.telemetry.prune() }
        assertTrue(recent.exists())
        assertFalse(older.exists())
    }

    @Test
    fun `a key is not readable in the file`() {
        assumeTrue("Only Windows stores keys", WindowsCipher.isAvailable)
        session { core, _ -> assertEquals(FakeProvider.KEY, core.keys.getKey(FakeProvider.ID)) }
        testCore(folder.root).let { assertEquals(FakeProvider.KEY, it.keys.getKey(FakeProvider.ID)) }
        folder.root.walk().filter(File::isFile).forEach { file ->
            assertFalse(file.name, FakeProvider.KEY in file.readBytes().toString(Charsets.ISO_8859_1))
        }
    }

    @Test
    fun `a key from the environment works and is never written`() {
        testCore(folder.root, mapOf("AURA_KEY_GEMINI" to "from-env")).let { core ->
            assertEquals("from-env", core.keys.getKey("gemini"))
            assertEquals("gemini", core.keys.getSelectedEndpointId())
        }
        testCore(folder.root).let { assertNull(it.keys.getKey("gemini")) }
    }

    @Test
    fun `without encryption a secret stays in memory only`() {
        val file = File(folder.root, "plain.json")
        val store = FileStore(file, isSecret = { it.startsWith("provider_key_") })
        store.edit().putString("provider_key_x", "secret").putString("model", "m").commit()
        assertEquals("secret", store.getString("provider_key_x", null))
        assertFalse("secret" in file.readText())
        assertEquals("m", FileStore(file).getString("model", null))
    }
}
