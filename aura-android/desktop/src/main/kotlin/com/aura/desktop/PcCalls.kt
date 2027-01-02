package com.aura.desktop

import com.aura.aura_ui.agent.llm.LlmEndpointCatalog
import com.aura.aura_ui.agentcore.AppCore
import com.aura.aura_ui.agentcore.ApprovalCard
import com.aura.aura_ui.agentcore.ChatState
import com.aura.aura_ui.agentcore.UserBroker
import com.aura.aura_ui.voice.live.AnswerResult
import com.aura.aura_ui.voice.live.CallAudio
import com.aura.aura_ui.voice.live.CallHost
import com.aura.aura_ui.voice.live.CallPhase
import com.aura.aura_ui.voice.live.CallTask
import com.aura.aura_ui.voice.live.CallWire
import com.aura.aura_ui.voice.live.LiveCall
import com.aura.aura_ui.voice.live.MicMode
import com.aura.aura_ui.voice.live.TaskAction
import com.aura.aura_ui.voice.live.taskEnded
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Voice calls in the window: one at a time, with the open chat doing the work.
 *
 * - Contract: call it from the UI thread, which [scope] runs on. [current] is the call on screen; a call
 *   that ended by a problem stays there until [dismiss] or the next one, so its reason can be read.
 */
class PcCalls(
    private val core: DesktopCore,
    private val chat: ChatState,
    private val scope: CoroutineScope,
    private val audio: () -> CallAudio = ::PcCallAudio,
    private val endpoint: String = CallWire.ENDPOINT,
) {
    private val _current = MutableStateFlow<LiveCall?>(null)
    val current: StateFlow<LiveCall?> get() = _current
    private var following: Job? = null

    /** A call needs the user's Gemini key, whichever provider the agent itself uses. */
    val hasKey: Boolean get() = core.keys.isConfigured(LlmEndpointCatalog.GEMINI_ID)

    /** False when there is no key to call with. */
    fun start(): Boolean {
        if (_current.value?.state?.value?.phase.let { it == CallPhase.OPEN || it == CallPhase.CONNECTING }) return true
        val key = core.keys.getKey(LlmEndpointCatalog.GEMINI_ID) ?: return false
        dismiss()
        val settings = core.calls
        val config = LiveCall.Config(key, settings.model, settings.voice, settings.micMode, device = "computer", vocabulary = listOf("AURA"))
        val host = ChatCallHost(core, chat, scope)
        val call = LiveCall(config, audio(), host, scope, endpoint)
        _current.value = call
        following = scope.launch {
            launch { chat.finished.collect { call.tell("result", host.news(it)) } }
            launch { chat.running.collect(call::working) }
            launch { chat.prompts.collect { ask(call, it.firstOrNull()) } }
            val end = call.state.first { it.phase == CallPhase.ENDED }
            if (end.trouble == null) dismiss()
        }
        call.start(greet = !chat.running.value)
        return true
    }

    private fun ask(call: LiveCall, card: UserBroker.Pending?) = call.question(card?.question, card?.options.orEmpty(), needsTap = card?.needsTap == true)

    fun micMode(mode: MicMode) = _current.value?.micMode(mode)

    fun dismiss() {
        _current.value?.hangUp()
        _current.value = null
        following?.cancel()
    }
}

/**
 * The open chat as the one that does a call's work, so what was asked aloud is in the chat like what was typed.
 * - Why nothing can be paused: the agent on the PC has no pause; a task is changed or cancelled.
 */
class ChatCallHost(private val core: AppCore, private val chat: ChatState, scope: CoroutineScope) : CallHost {
    private val ui = scope.coroutineContext.minusKey(Job)
    @Volatile private var request = ""

    override fun task(): CallTask? = if (chat.running.value) CallTask(request.ifEmpty { "typed in the chat" }, doing = chat.status.value) else null

    override suspend fun abilities(): String = withContext(Dispatchers.IO) { core.engine.abilities() }

    override suspend fun start(request: String): Boolean = withContext(ui) {
        if (chat.running.value) return@withContext false
        this@ChatCallHost.request = request
        // A half-made edit of an old message is not what the person is talking about.
        chat.editing.value = false
        chat.send(request, emptyList())
        withTimeoutOrNull(START_MS) { chat.running.first { it } }
        true
    }

    override suspend fun change(change: String): Boolean = withContext(ui) {
        if (!chat.running.value) return@withContext false
        chat.send(change, emptyList())
        true
    }

    override suspend fun control(action: TaskAction): Boolean = withContext(ui) {
        if (action == TaskAction.CANCEL) chat.stop()
        action == TaskAction.CANCEL
    }

    override suspend fun answer(answer: String): AnswerResult = withContext(ui) {
        val card = chat.prompts.value.firstOrNull() ?: return@withContext AnswerResult.NO_QUESTION
        if (card.needsTap && !ApprovalCard.isNo(answer)) return@withContext AnswerResult.NEEDS_TAP
        chat.answer(card.id, answer)
        AnswerResult.TAKEN
    }

    override suspend fun ask(question: String): String? = withContext(Dispatchers.IO) { core.ask(question) }

    fun news(end: ChatState.Finished): String {
        request = ""
        return taskEnded(end.request, end.reply)
    }

    private companion object {
        const val START_MS = 2_000L
    }
}
