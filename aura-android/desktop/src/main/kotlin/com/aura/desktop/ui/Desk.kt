package com.aura.desktop.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.aura.aura_ui.agentcore.AgentEvent
import com.aura.aura_ui.agentcore.Attachment
import com.aura.aura_ui.agentcore.Btw
import com.aura.aura_ui.agentcore.Goals
import com.aura.aura_ui.agentcore.StepPhrase
import com.aura.desktop.DesktopCore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch

/** What the middle of the window shows. */
sealed interface Page {
    data object Chat : Page
    data object Settings : Page

    /** The log of one task. */
    data class Log(val runId: String) : Page
}

/** A task this window started, while it runs: what it is doing now, and the reply so far. */
data class Working(val status: String = "Thinking", val reply: String? = null, val plan: AgentEvent.PlanUpdated? = null, val isGoal: Boolean = false)

/**
 * What the window has open and the tasks it started.
 * - Contract: holds no agent logic; it passes requests to [DesktopCore] and shows what comes back.
 *   Call it from the UI thread, which [scope] must run on.
 */
class Desk(val core: DesktopCore, private val scope: CoroutineScope) {
    var page: Page by mutableStateOf(if (core.isReady) Page.Chat else Page.Settings)

    /** The open chat; null is a new one that has no message yet. */
    var chat: String? by mutableStateOf(null)
        private set

    /** Files that go with the next request. */
    val files = mutableStateListOf<Attachment>()

    /** Tasks this window started, by chat. */
    val working = mutableStateMapOf<String, Working>()
    private val turns = mutableMapOf<String, List<Job>>()

    fun open(id: String?) {
        chat = id
        page = Page.Chat
    }

    /** Sends [text] and the attached files, to the running task when it can still take them. */
    fun send(text: String) {
        val sent = files.toList()
        if (text.isBlank() && sent.isEmpty()) return
        files.clear()
        scope.launch {
            // The open chat may have been deleted from the list.
            val id = chat?.takeIf { core.threads.thread(it) != null } ?: core.threads.create().id.also { chat = it }
            val question = Btw.questionIn(text)
            when {
                question != null -> core.btw(id, question)
                core.engine.steer(id, text, sent) -> Unit
                else -> start(id, text, sent)
            }
        }
    }

    private fun start(id: String, text: String, sent: List<Attachment>) {
        val before = turns[id].orEmpty().filter { it.isActive }
        // A goal between two turns would go on for good, so a new request replaces it. Any other task is only finishing.
        if (working[id]?.isGoal == true) before.forEach { it.cancel() }
        turns[id] = before + scope.launch {
            val self = coroutineContext.job
            try {
                before.forEach { it.join() }
                working[id] = Working(isGoal = Goals.goalIn(text) != null)
                show(id, core.send(id, text, sent, stream = true))
            } finally {
                if (turns[id].orEmpty().none { it.isActive && it !== self }) working.remove(id)
            }
        }
    }

    /** The transcript itself is read from the store; only what is not in it yet is kept here. */
    private suspend fun show(id: String, events: Flow<AgentEvent>) = events.collect { event ->
        val now = working[id] ?: return@collect
        working[id] = when (event) {
            is AgentEvent.ToolStarted -> now.copy(status = StepPhrase.of(event.tool, event.argsPreview, null), reply = null)
            is AgentEvent.ToolFinished -> now.copy(status = "Thinking")
            is AgentEvent.Streaming -> now.copy(reply = event.text.takeIf(String::isNotBlank))
            is AgentEvent.AssistantText -> now.copy(reply = null)
            is AgentEvent.PlanUpdated -> now.copy(plan = event)
            else -> now
        }
    }

    fun stop(id: String) = turns[id].orEmpty().forEach { it.cancel() }

    fun delete(id: String) = scope.launch {
        turns[id].orEmpty().forEach { it.cancelAndJoin() }
        core.threads.delete(id)
        if (chat == id) chat = null
    }

    fun answer(promptId: String, text: String?) = core.broker.answer(promptId, text)

    /** A pick on a "which one?" card: answers the open question, else is sent as a message. */
    fun pick(name: String) {
        val open = core.broker.pending.value.firstOrNull { it.threadId == chat && !it.isConfirm }
        if (open != null) answer(open.id, name) else send(name)
    }

    /** Stops every task and waits until each has written how it ended. */
    suspend fun close() = turns.values.flatten().forEach { it.cancelAndJoin() }
}
