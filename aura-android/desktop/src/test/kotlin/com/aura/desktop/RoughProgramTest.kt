package com.aura.desktop

import com.aura.aura_ui.agentcore.JobRow
import com.aura.desktop.RoughProvider.Companion.says
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The real program in processes of its own, on a throwaway data folder.
 * - Why: what two open AURAs or a killed one do cannot be seen inside one process.
 */
class RoughProgramTest {
    @get:Rule
    val folder = TemporaryFolder()
    private val provider = RoughProvider()
    private val open = mutableListOf<Aura>()
    private lateinit var seeded: DesktopCore

    @Before
    fun seed() { seeded = testCore(folder.root).also(provider::useIn) }

    @After
    fun stop() {
        open.forEach { it.process.destroyForcibly().waitFor() }
        provider.close()
    }

    /** In a file, because Windows takes no command line this long. */
    private val classpath by lazy { folder.newFile("classpath.txt").apply { writeText("-cp \"" + System.getProperty("java.class.path").replace('\\', '/') + "\"") } }

    private inner class Aura(vararg words: String, root: File = folder.root) {
        val said = StringBuffer()
        val process: Process = ProcessBuilder(
            File(System.getProperty("java.home"), "bin/java").path, "@${classpath.path}", "com.aura.desktop.MainKt", "--data", root.path, *words,
        ).redirectErrorStream(true).apply {
            // Never the user's keys, and never the bridge that may have their phone behind it.
            environment().keys.removeAll { it.startsWith("AURA_") }
            environment()["AURA_MCP_PORT"] = "1"
        }.start()
        private val reader = thread(isDaemon = true) { process.inputStream.bufferedReader().forEachLine { said.append(it).append('\n') } }

        init { open += this }

        fun type(line: String) = process.outputStream.run { write((line + "\n").toByteArray()); flush() }
        fun end(seconds: Long = 60): Int {
            assertTrue("still running; it said:\n$said", process.waitFor(seconds, TimeUnit.SECONDS))
            reader.join(5_000)
            return process.exitValue()
        }
        fun waitFor(text: String, seconds: Int = 60) {
            repeat(seconds * 20) { if (text in said) return; Thread.sleep(50) }
            throw AssertionError("never said \"$text\"; it said:\n$said")
        }
    }

    private fun overdue(prompt: String) = runBlocking { seeded.dao.insertJob(JobRow(prompt = prompt, everyMinutes = 60, nextRunMs = System.currentTimeMillis() - 1_000)) }

    @Test
    fun `the command line says what went wrong, and its exit code too`() {
        provider.step = { says("Paris.") }
        Aura("run", "Capital of France?").let { assertEquals(it.said.toString(), 0, it.end()); assertTrue("Paris." in it.said) }
        provider.step = { json("""{"error":{"message":"bad key"}}""", 401) }
        Aura("run", "Capital of France?").let { assertEquals(1, it.end()); assertTrue(it.said.toString(), "rejected the API key" in it.said) }
        Aura("run").let { assertEquals(2, it.end()) }
        Aura("run", "Hi", "--mode", "yolo").let { assertEquals(2, it.end()); assertTrue("ask, auto or bypass" in it.said) }
        Aura("run", "Hi", "--thread", "nope").let { assertEquals(2, it.end()); assertTrue("No chat" in it.said) }
        Aura("dance").let { assertEquals(1, it.end()); assertTrue("aura chat" in it.said) }
        Aura("run", "Hi", root = folder.newFolder("new")).let { assertEquals(2, it.end()); assertTrue(it.said.toString(), "no model yet" in it.said) }
        open.forEach { assertFalse(it.said.toString(), "Exception" in it.said) }
    }

    @Test
    fun `an overdue schedule runs once with two AURAs open, and the second takes over`() {
        overdue("the morning news")
        provider.step = { Thread.sleep(500); says("Bees are back.") }
        val first = Aura("chat")
        val second = Aura("chat")
        repeat(600) { if ("Bees" in first.said || "Bees" in second.said) return@repeat; Thread.sleep(50) }
        Thread.sleep(3_000)
        assertEquals(1, provider.requests.size)
        val (keeper, other) = if ("Bees" in first.said) first to second else second to first
        keeper.process.destroyForcibly().waitFor()
        overdue("the evening news")
        other.waitFor("the evening news", 130)
        assertEquals(2, provider.requests.size)
    }

    @Test
    fun `a task cut off by a power cut is offered again and its chat can go on`() {
        provider.step = { Thread.sleep(4_000); says("late") }
        val cut = Aura("chat")
        cut.waitFor("Type a request")
        cut.type("Plan my whole week")
        repeat(600) { if (provider.requests.isEmpty()) Thread.sleep(50) }
        cut.process.destroyForcibly().waitFor()
        val next = testCore(folder.root)
        val left = next.interrupted()
        assertNotNull(left)
        assertEquals("Plan my whole week", left!!.second)
        provider.step = { says("Monday: rest.") }
        Aura("run", "continue", "--thread", left.first).let { assertEquals(it.said.toString(), 0, it.end()) }
        assertTrue("Plan my whole week" in provider.requests.last())
        assertEquals(emptyList<String>(), provider.refused)
    }

    @Test
    fun `eight programs on one data folder all finish and nothing is lost`() {
        provider.step = { Thread.sleep(300); says("Fine.") }
        val all = (1..8).map { Aura("run", "Question $it") }
        all.forEach { assertEquals(it.said.toString(), 0, it.end(120)) }
        assertEquals(8, runBlocking { testCore(folder.root).threads.threads().first() }.size)
    }

    @Test
    fun `typed and piped words in any script arrive whole`() {
        provider.step = { says("நன்றி 👍") }
        val chat = Aura("chat")
        chat.waitFor("Type a request")
        chat.type("வணக்கம் 👋 café")
        chat.waitFor("நன்றி 👍")
        chat.type("/exit")
        assertEquals(0, chat.end())
        assertTrue("வணக்கம் 👋 café" in provider.requests.first())
    }

    @Test
    fun `a card nobody can answer does not hold the program for ever`() {
        provider.plays(RoughProvider.calls("schedule_task" to """{"prompt":"x","daily_at":"08:00"}"""), says("Okay."))
        val chat = Aura("chat")
        chat.waitFor("Type a request")
        chat.type("every day at 8 do x")
        chat.waitFor("[")
        chat.process.outputStream.close()
        assertEquals(0, chat.end(30))
        assertEquals(emptyList<Any>(), runBlocking { testCore(folder.root).jobs.list() })
    }
}
