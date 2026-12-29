package com.aura.desktop

import com.aura.aura_ui.agentcore.ChatCard
import com.aura.aura_ui.agentcore.ItemKind
import com.aura.aura_ui.agentcore.JobRunner
import com.aura.aura_ui.agentcore.JobStore
import com.aura.aura_ui.agentcore.RunMode
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DesktopSchedulesTest {
    @get:Rule
    val folder = TemporaryFolder()
    private val provider = FakeProvider()

    @After
    fun stop() = provider.close()

    @Test
    fun `a due job runs and leaves a chat`() = runBlocking {
        provider.says("The top story is about bees.")
        DesktopCore(folder.root, emptyMap()).use { core ->
            provider.useIn(core)
            core.jobs.add("Tell me the top story", everyMinutes = 60, dailyAtMinute = null)
            val told = mutableListOf<String>()
            // Two hours later: the job is due.
            val later = { System.currentTimeMillis() + 2 * 60 * 60_000L }
            val runner = JobRunner({ id, text -> core.engine.runTurn(id, text, mode = RunMode.BACKGROUND) }, core.threads, JobStore(core.dao, now = later), later) { _, text, _ -> told += text }
            val loop = launch { runSchedules(folder.root, runner) }
            val chat = core.threads.threads().first { it.isNotEmpty() }.single()
            val card = core.threads.items(chat.id).first { rows -> rows.any { it.kind == ItemKind.CARD.name } }.first { it.kind == ItemKind.CARD.name }
            assertTrue("bees" in (ChatCard.decode(card.text) as ChatCard.Result).lines.joinToString())
            loop.cancel()
            assertEquals(listOf("The top story is about bees."), told)
            assertTrue("it is not due again", JobStore(core.dao, now = later).due().isEmpty())
        }
    }

    @Test
    fun `a job survives a restart`() = runBlocking {
        DesktopCore(folder.root, emptyMap()).use { it.jobs.add("Water the plants", everyMinutes = null, dailyAtMinute = 480) }
        DesktopCore(folder.root, emptyMap()).use { assertEquals("Water the plants", it.jobs.list().single().prompt) }
    }
}
