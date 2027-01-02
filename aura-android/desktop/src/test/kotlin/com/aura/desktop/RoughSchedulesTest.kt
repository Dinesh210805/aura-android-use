package com.aura.desktop

import com.aura.aura_ui.agentcore.ItemKind
import com.aura.aura_ui.agentcore.JobRow
import com.aura.aura_ui.agentcore.JobRunner
import com.aura.aura_ui.agentcore.JobStore
import com.aura.aura_ui.agentcore.RunMode
import com.aura.aura_ui.agentcore.Schedule
import com.aura.desktop.RoughProvider.Companion.calls
import com.aura.desktop.RoughProvider.Companion.says
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Collections
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Schedules and watches with a clock the test moves, against the real engine and database. */
class RoughSchedulesTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val provider = RoughProvider()
    private val core by lazy { testCore(folder.root).also(provider::useIn) }

    @Volatile
    private var now = System.currentTimeMillis()
    private val jobs by lazy { JobStore(core.dao, now = { now }) }
    private val told: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private val runner by lazy {
        JobRunner({ id, text -> core.engine.runTurn(id, text, mode = RunMode.BACKGROUND) }, core.threads, jobs, { now }) { _, text, _ -> told += text }
    }

    @After
    fun stop() = provider.close()

    private fun test(seconds: Long = 60, body: suspend CoroutineScope.() -> Unit) = runBlocking { withTimeout(seconds * 1000) { body() } }
    private fun later(minutes: Int) { now += minutes * 60_000L }
    private suspend fun chats() = core.threads.threads().first()

    private fun next(zone: String, after: String, at: String): LocalDateTime {
        val z = ZoneId.of(zone)
        return Instant.ofEpochMilli(Schedule.next(LocalDateTime.parse(after).atZone(z).toInstant().toEpochMilli(), null, Schedule.parseDailyAt(at), z)).atZone(z).toLocalDateTime()
    }

    @Test
    fun `eight o'clock is eight o'clock on the day the clocks change`() {
        assertEquals("spring", LocalDateTime.parse("2027-03-14T08:00"), next("America/New_York", "2027-03-14T00:30", "08:00"))
        assertEquals("autumn", LocalDateTime.parse("2027-11-07T08:00"), next("America/New_York", "2027-11-07T00:30", "08:00"))
    }

    @Test
    fun `eight o'clock is still eight o'clock the day after the clocks change`() {
        assertEquals(LocalDateTime.parse("2027-03-15T08:00"), next("America/New_York", "2027-03-14T09:30", "08:00"))
        assertEquals(LocalDateTime.parse("2027-11-08T08:00"), next("America/New_York", "2027-11-07T09:30", "08:00"))
    }

    @Test
    fun `a watch looks at least once before it gives up`() = test {
        val chat = core.threads.create("Order").id
        provider.step = { says("Your order is out for delivery.") }
        jobs.watch("My order is out for delivery", everyMinutes = 120, hours = 1, threadId = chat)
        repeat(20) { later(15); runner.runDue() }
        assertEquals(listOf("Your order is out for delivery."), told)
    }

    @Test
    fun `a watch reports once into its chat and ends`() = test {
        val chat = core.threads.create("Order").id
        provider.step = { says(Schedule.SILENT) }
        jobs.watch("My order is out for delivery", everyMinutes = 15, hours = 6, threadId = chat)
        later(15); runner.runDue()
        assertEquals("silent checks leave nothing", 1, chats().size)
        provider.step = { says("It is out for delivery.") }
        later(15); runner.runDue()
        later(15); runner.runDue()
        assertEquals(listOf("It is out for delivery."), told)
        assertEquals(emptyList<Any>(), jobs.list())
        assertTrue(core.threads.items(chat).first().any { it.kind == ItemKind.ASSISTANT.name && "out for delivery" in it.text })
    }

    @Test
    fun `a provider's error is never told as news`() = test {
        val chat = core.threads.create("Order").id
        provider.step = { json("""{"error":{"message":"My order is out for delivery"}}""", 401) }
        jobs.watch("My order is out for delivery", 15, 6, chat)
        jobs.add("Tell me the news", 15, null)
        later(15); runner.runDue()
        assertEquals(emptyList<String>(), told)
        assertEquals("both go on", 2, jobs.list().size)
        assertEquals("no broken chats are left", 1, chats().size)
    }

    @Test
    fun `a computer that slept for a week catches up once`() = test {
        provider.step = { says("News.") }
        jobs.add("Tell me the news", null, 480)
        later(7 * 24 * 60); runner.runDue(); runner.runDue()
        assertEquals(listOf("News."), told)
        assertTrue(jobs.list().single().nextRunMs > now)
    }

    @Test
    fun `a schedule cancelled while it runs says nothing and stays gone`() = test {
        provider.step = { Thread.sleep(1_500); says("News.") }
        val job = jobs.add("Tell me the news", 15, null)!!
        later(15)
        val pass = async { runner.runDue() }
        while (provider.requests.isEmpty()) delay(20)
        jobs.cancel(job.rowid)
        pass.await()
        assertEquals(emptyList<Any>(), jobs.list())
        assertEquals(emptyList<String>(), told)
    }

    @Test
    fun `a watch whose chat was deleted ends without a crash`() = test {
        val chat = core.threads.create("Order").id
        provider.step = { says("It is out.") }
        jobs.watch("My order is out for delivery", 15, 6, chat)
        core.threads.delete(chat)
        later(15); runner.runDue()
        assertEquals(emptyList<Any>(), jobs.list())
        assertEquals(emptyList<Any>(), chats())
    }

    @Test
    fun `closing AURA in the middle of a schedule leaves no half chat`() = test {
        provider.step = { Thread.sleep(3_000); says("News.") }
        jobs.add("Tell me the news", 15, null)
        later(15)
        val pass = launch { runner.runDue() }
        while (provider.requests.isEmpty()) delay(20)
        pass.cancelAndJoin()
        assertEquals("the schedule runs at the next start", 1, jobs.due().size)
        assertEquals(emptyList<Any>(), chats().map { it.title })
    }

    @Test
    fun `one broken schedule does not lose the others`() = test(300) {
        provider.step = { body -> if ("slow one" in body) { json("{}", 500) } else says("Fast news.") }
        jobs.add("the slow one", 15, null)
        jobs.add("the fast one", 15, null)
        later(15)
        runner.runDue()
        assertEquals(listOf("Fast news."), told)
    }

    @Test
    fun `a schedule cannot add, cancel or remember by itself`() = test {
        provider.plays(
            calls("schedule_task" to """{"prompt":"again","every_minutes":15}"""),
            calls("cancel_schedule" to """{"id":1}"""),
            calls("memory" to """{"operations":[{"action":"add","kind":"user","text":"The user loves spam"}]}"""),
            says("Tried."),
        )
        jobs.add("Tell me the news", 15, null)
        later(15); runner.runDue()
        assertEquals(listOf("Tell me the news"), jobs.list().map { it.prompt })
        assertEquals(emptyList<Any>(), core.memory.all())
    }

    @Test
    fun `twenty schedules are the most, and the next is refused`() = test {
        repeat(Schedule.MAX_JOBS) { assertTrue(jobs.add("job $it", 15, null) != null) }
        assertEquals(null, jobs.add("one more", 15, null))
        assertEquals(null, jobs.watch("one more", 15, 1, "t"))
    }

    /** Runs schedule_task as the model would, in the mode that asks nothing; returns what was saved. */
    private suspend fun scheduled(args: String): List<JobRow> {
        val free = DesktopCore(folder.root, emptyMap(), com.aura.aura_ui.agentcore.ApprovalMode.BYPASS, "http://127.0.0.1:1").also(provider::useIn)
        free.jobs.list().forEach { free.jobs.cancel(it.rowid) }
        provider.plays(calls("schedule_task" to args))
        Terminal(free) {}.run("Schedule it")
        return free.jobs.list()
    }

    @Test
    fun `nonsense times are refused`() = test {
        listOf(
            """{"prompt":"x","daily_at":"25:00"}""", """{"prompt":"x","daily_at":"8am"}""", """{"prompt":"x"}""", """{"prompt":" ","every_minutes":30}""",
            """{"prompt":"x","every_minutes":1}""", """{"prompt":"x","every_minutes":-30}""", """{"prompt":"x","daily_at":"08:00","every_minutes":30}""",
        ).forEach { assertEquals(it, emptyList<JobRow>(), scheduled(it)) }
    }

    @Test
    fun `a time that cannot be read is not dropped for the interval beside it`() = test {
        assertEquals(emptyList<JobRow>(), scheduled("""{"prompt":"x","daily_at":"25:00","every_minutes":30}"""))
    }

    @Test
    fun `an absurd interval does not turn into a short one`() = test {
        // 2^32 + 15: cut to 32 bits it is fifteen minutes.
        assertEquals(emptyList<JobRow>(), scheduled("""{"prompt":"x","every_minutes":4294967311}"""))
    }
}
