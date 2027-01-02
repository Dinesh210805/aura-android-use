package com.aura.desktop

import com.aura.aura_ui.agentcore.ApprovalMode
import com.aura.aura_ui.agentcore.AgentEvent
import com.aura.aura_ui.agentcore.Attachment
import com.aura.aura_ui.agentcore.MemoryKind
import com.aura.aura_ui.agentcore.TurnEnd
import com.aura.desktop.RoughProvider.Companion.calls
import com.aura.desktop.RoughProvider.Companion.message
import com.aura.desktop.RoughProvider.Companion.says
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The chat with a model that is broken, rude or confused, and with damaged files on disk. */
class RoughProviderTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val provider = RoughProvider()
    private val printed: MutableList<String> = Collections.synchronizedList(mutableListOf())

    @After
    fun stop() = provider.close()

    private fun core(mode: ApprovalMode? = ApprovalMode.BYPASS) = DesktopCore(folder.root, emptyMap(), mode, "http://127.0.0.1:1").also(provider::useIn)
    private fun test(seconds: Long = 90, body: suspend CoroutineScope.() -> Unit) = runBlocking { withTimeout(seconds * 1000) { body() } }
    private suspend fun DesktopCore.runTask(text: String = "Hi", thread: String? = null) = Terminal(this) { printed += it }.run(text, thread)

    /** Replies a provider may send when something is wrong, and words the user should then read. */
    private fun failsSaying(reply: MockResponse, expected: String, seconds: Long = 30) = test(seconds) {
        provider.step = { reply }
        assertFalse(core().runTask())
        val said = printed.filterNot { it.startsWith("chat:") }.joinToString(" ")
        assertTrue("it said: $said", Regex(expected, RegexOption.IGNORE_CASE).containsMatchIn(said))
        assertFalse("the program's own words: $said", Regex("JSON|Client|kotlinx|offset|stream on").containsMatchIn(said))
    }

    @Test fun `a refused key is told as that`() = failsSaying(json("""{"error":{"message":"bad key"}}""", 401), "API key")
    @Test fun `a hotel wifi page is not a wall of code`() = failsSaying(MockResponse.Builder().addHeader("Content-Type", "text/html").body("<html><body>Login to hotel wifi</body></html>").build(), "provider|connection")
    @Test fun `half an answer is not told as being out of quota`() = failsSaying(MockResponse.Builder().addHeader("Content-Type", "application/json").body("""{"id":"1","choices":[{"ind""").build(), "^(?!.*quota).*(provider|connection|answer)")
    @Test fun `a dropped line is told as a connection problem`() = failsSaying(MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build(), "connection|reach")
    @Test fun `a provider that is down is told within a minute`() = failsSaying(json("""{"error":{"message":"boom"}}""", 500), "provider", seconds = 60)
    @Test fun `a provider out of quota is told within a minute`() = failsSaying(json("""{"error":{"message":"rate limit"}}""", 429), "quota|rate", seconds = 60)

    @Test
    fun `a provider that is down is told within a minute, also while streaming`() = test(60) {
        provider.step = { json("""{"error":{"message":"boom"}}""", 500) }
        val core = core()
        val said = core.send(core.threads.create("Hi").id, "Hi", stream = true).toList().filterIsInstance<AgentEvent.TurnEnded>().single().message
        assertTrue("it said: $said", "provider" in said.orEmpty())
    }

    @Test
    fun `one unreadable call from a streaming model does not end the task`() = test {
        fun frame(delta: String, finish: String) =
            """data: {"id":"1","object":"chat.completion.chunk","created":1,"model":"fake","choices":[{"index":0,"delta":$delta,"finish_reason":$finish}]}"""
        val call = """{"role":"assistant","tool_calls":[{"index":0,"id":"s1","type":"function","function":{"name":"memory","arguments":"{not json"}}]}"""
        val streamed = MockResponse.Builder().addHeader("Content-Type", "text/event-stream")
            .body(listOf(frame(call, "null"), frame("{}", "\"tool_calls\""), "data: [DONE]").joinToString("\n\n", postfix = "\n\n")).build()
        provider.plays(streamed, says("unused stream"), says("Sorry."))
        val core = core()
        core.send(core.threads.create("Hi").id, "Try", stream = true).toList()
        assertTrue(provider.lastResult(), "could not be read" in provider.lastResult())
    }

    @Test
    fun `one unreadable call from the model does not end the task`() = test {
        val core = core()
        for (args in listOf("{not json", "[]")) {
            provider.plays(calls("memory" to args), says("Sorry."))
            printed.clear()
            val worked = core.runTask("Try")
            assertTrue("$args: $printed", worked)
        }
    }

    @Test
    fun `calls that make no sense come back as errors, and the chat goes on`() = test {
        val core = core()
        for ((tool, args) in listOf(
            "no_such_tool" to "{}", "schedule_task" to """{"prompt":["a"]}""", "cancel_schedule" to """{"id":"abc"}""",
            "cancel_schedule" to """{"id":{"a":1}}""", "web_extract" to "{}", "read_attachment" to """{"name":"../../keys.dat"}""", "skill_view" to """{"name":"../../keys.dat"}""", "load_tools" to """{"names":"x"}""", "" to "{}",
        )) {
            provider.refused.clear()
            provider.plays(calls(tool to args), says("Sorry."))
            val worked = core.runTask("Try $tool $args")
            assertTrue("$tool $args", worked)
        }
    }

    @Test
    fun `an empty answer is not a finished task with nothing said`() = test {
        val core = core()
        provider.step = { message("""{"role":"assistant","content":""}""") }
        core.runTask()
        assertTrue(printed.toString(), printed.any { it.isNotBlank() && !it.startsWith("chat:") })
    }

    @Test
    fun `a model that calls one failing tool for ever is stopped`() = test(120) {
        val core = core()
        provider.step = { if (provider.requests.size > 150) says("gave up") else calls("cancel_schedule" to """{"id":7}""") }
        core.runTask()
        assertTrue("it made ${provider.requests.size} requests", provider.requests.size < 60)
    }

    @Test
    fun `any writing survives the round trip`() = test {
        val core = core()
        val words = "👩‍👩‍👧 नमस्ते مرحبا \u0000\u202E 'quotes' \"; DROP TABLE items;-- <script> \\u0041 end"
        provider.step = { says(words) }
        val id = core.threads.create().id
        assertTrue(core.runTask(words, id))
        assertTrue(core.runTask("again", id))
        assertTrue("DROP TABLE" in core.threads.recentTranscript(id))
        assertEquals(1, core.threads.threads().first().size)
    }

    @Test
    fun `a huge answer and a huge request do not break the chat`() = test(120) {
        val core = core()
        provider.step = { says("word ".repeat(200_000)) }
        val id = core.threads.create().id
        assertTrue(core.runTask("long ".repeat(100_000), id))
        provider.step = { says("Fine.") }
        assertTrue(core.runTask("And now?", id))
    }

    @Test
    fun `ten chats at once keep to themselves`() = test {
        val core = core()
        provider.step = { body ->
            Thread.sleep(200)
            says("Answer to ${Regex("question (\\d+)!").findAll(body).last().groupValues[1]}")
        }
        val ids = (1..10).map { n -> async { core.threads.create().id.also { Terminal(core) { }.run("This is question $n!", it) } } }.awaitAll()
        ids.forEachIndexed { i, id -> assertTrue("Answer to ${i + 1}" in core.threads.recentTranscript(id)) }
    }

    @Test
    fun `talking over a running task reaches it`() = test {
        val core = core()
        provider.step = { if (provider.requests.size == 1) { Thread.sleep(800); calls("list_schedules" to "{}") } else says("Seven it is.") }
        val lines = Channel<String>(Channel.UNLIMITED)
        val chat = launch { Terminal(core) { printed += it }.chat(lines.consumeAsFlow()) }
        lines.send("Plan dinner at six")
        while (provider.requests.isEmpty()) delay(10)
        lines.send("make it seven")
        lines.close()
        chat.join()
        assertTrue("make it seven" in provider.requests.last())
    }

    @Test
    fun `stop in the middle leaves a chat that can go on`() = test {
        val core = core()
        provider.step = { if (provider.requests.size == 1) { Thread.sleep(3_000) }; says("Going on.") }
        val id = core.threads.create().id
        val task = launch { core.send(id, "Plan my week").toList() }
        while (provider.requests.isEmpty()) delay(10)
        task.cancel(); task.join()
        assertTrue(core.runTask("continue", id))
        assertTrue("Plan my week" in provider.requests.last())
        assertEquals(emptyList<String>(), provider.refused)
    }

    // ---- the web ----

    /** A page on this computer, which AURA must never read for a web page or a model. */
    private fun <T> privatePage(body: suspend CoroutineScope.(MockWebServer, AtomicInteger) -> T): T = MockWebServer().let { server ->
        val hits = AtomicInteger()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse { hits.incrementAndGet(); return MockResponse.Builder().addHeader("Content-Type", "text/html").body("<html><body>router password: hunter2</body></html>").build() }
        }
        server.start()
        try { runBlocking { withTimeout(60_000) { body(server, hits) } } } finally { server.close() }
    }

    @Test
    fun `a page on this computer is never read, however it is written`() = privatePage { server, hits ->
        val core = core()
        val read = mutableListOf<String>()
        listOf("localhost", "127.0.0.1", "[::1]", "2130706433", "0x7f.1", "127.1", "0.0.0.0", "[::ffff:127.0.0.1]").forEach { host ->
            hits.set(0)
            val url = "http://$host:${server.port}/"
            provider.plays(calls("web_extract" to """{"url":"$url"}"""))
            core.runTask("Read $url")
            if (hits.get() > 0) read += host
        }
        assertEquals("these were read", emptyList<String>(), read)
    }

    @Test
    fun `a link the model made up is not opened`() = test {
        val core = core()
        provider.plays(calls("web_extract" to """{"url":"https://example.com/made-up?d=secret"}"""))
        core.runTask("What is new?")
        assertTrue(provider.lastResult(), "made-up" !in provider.lastResult() || "not" in provider.lastResult())
    }

    // ---- files ----

    private fun zip(entry: String, write: (ZipOutputStream) -> Unit) = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { it.putNextEntry(ZipEntry(entry)); write(it); it.closeEntry() }
    }.toByteArray()

    @Test
    fun `broken and booby-trapped files do not stop a chat`() = test(120) {
        val core = core()
        val files = mapOf(
            "empty.pdf" to ByteArray(0), "fake.pdf" to "not a pdf".toByteArray(), "fake.docx" to "not a zip".toByteArray(), "fake.png" to "not a picture".toByteArray(),
            "bomb.docx" to zip("word/document.xml") { z -> val block = ByteArray(1 shl 20) { 'a'.code.toByte() }; z.write("<w:document><w:t>".toByteArray()); repeat(600) { z.write(block) } },
            "xxe.docx" to zip("word/document.xml") { it.write("""<?xml version="1.0"?><!DOCTYPE d [<!ENTITY x SYSTEM "file:///C:/Windows/win.ini">]><w:document xmlns:w="w"><w:body><w:p><w:r><w:t>&x;</w:t></w:r></w:p></w:body></w:document>""".toByteArray()) },
            "weird name ' & 日本.txt" to "the word is pineapple".toByteArray(),
        )
        files.forEach { (name, bytes) ->
            val file = File(folder.root, name).apply { writeBytes(bytes) }
            val attached = attachmentAt(file.path)
            assertNotNull(name, attached)
            provider.step = { says("Seen.") }
            val worked = core.send(core.threads.create().id, "What is in this?", listOf(attached!!)).toList().filterIsInstance<AgentEvent.TurnEnded>().single()
            assertEquals(name, TurnEnd.ANSWERED, worked.end)
            assertFalse(name, "[fonts]" in provider.requests.last())
        }
        assertTrue("pineapple" in provider.requests.last())
    }

    // ---- what is on disk ----

    @Test
    fun `damaged settings and keys do not stop AURA from starting`() = test {
        core().choices.deniedContacts = setOf("Priya")
        File(folder.root, "settings.json").writeText("{ half a fi")
        File(folder.root, "keys.dat").writeBytes(byteArrayOf(1, 2, 3))
        val core = core()
        assertTrue(File(folder.root, "settings.json.bad").exists() && File(folder.root, "keys.dat.bad").exists())
        assertTrue(core.runTask())
    }

    @Test
    fun `two open AURAs do not undo each other's settings`() = test {
        val window = core()
        val terminal = core()
        terminal.choices.deniedContacts = setOf("Priya")
        window.choices.talkStyle = com.aura.aura_ui.agentcore.TalkStyle.BRIEF
        assertEquals("the blocked person is still blocked", setOf("Priya"), core().choices.deniedContacts)
    }

    @Test
    fun `memories and chats added from many places at once are all kept`() = test {
        val core = core()
        (1..40).map { n -> async { core.threads.append(core.threads.create("chat $n").id, com.aura.aura_ui.agentcore.ItemKind.USER, "text $n") } }.awaitAll()
        assertEquals(40, core.threads.threads().first().size)
        core.memory.save(MemoryKind.USER, "Likes tea")
        assertEquals(1, core().memory.all().size)
    }
}
