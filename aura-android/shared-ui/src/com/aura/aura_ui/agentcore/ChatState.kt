package com.aura.aura_ui.agentcore

import com.aura.aura_ui.agent.llm.ModelCatalog
import com.aura.aura_ui.agent.llm.ModelInfo
import com.aura.aura_ui.agent.llm.ReasoningLevel
import com.aura.aura_ui.agent.llm.ThinkingSupport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.aura.aura_ui.presentation.components.ToolBubble
import com.aura.aura_ui.presentation.components.BubbleState
import com.aura.aura_ui.presentation.components.ToolBubbles

/** A provider the user has set up, with the model saved for it. */
data class ModelChoice(val endpointId: String, val provider: String, val model: String, val selected: Boolean)

/** The thinking menu for the selected model: the levels it accepts, in order, and the saved one. */
data class Thinking(val levels: List<ReasoningLevel>, val current: ReasoningLevel)

/** The selected provider's models, as its `/models` listing returned them. */
data class Catalog(val endpointId: String, val models: List<ModelInfo>, val loading: Boolean, val error: String? = null)

/** The signed-in Google account, as far as the chat shows it. All null when signed out. */
data class Profile(val name: String? = null, val email: String? = null, val photoUrl: String? = null) {
    val firstName: String? get() = name?.trim()?.substringBefore(' ')?.takeIf { it.isNotBlank() }
}

/** One chat's run as the screen shows it. [outOfTime] and [plan] stay after it ends, until the next one. */
private data class ChatRun(
    val running: Boolean = false,
    /** Goal mode: several turns with a check between them. */
    val goal: Boolean = false,
    /** The tool calls of this turn, as the bubbles show them. */
    val bubbles: List<ToolBubble> = emptyList(),
    val live: String? = null,
    val plan: AgentEvent.PlanUpdated? = null,
    val outOfTime: Boolean = false,
)

/**
 * State for the chat screen: the open thread, each chat's running turn, and the model in use.
 *
 * - Contract: holds no agent logic. It forwards the user's actions to [AgentEngine] and
 *   [UserBroker]. Sending while a turn is running steers that turn instead of starting a second
 *   one. Call it from the UI thread, which [scope] must run on.
 * - Reads/Writes: [AppCore.keys] (the selected provider and its model).
 *
 * @param screen hands screen work to another surface; null when the chat's own turn does it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatState(private val core: AppCore, private val scope: CoroutineScope, private val screen: ScreenHandOff? = null) {
    private val keys = core.keys
    private val threadId = MutableStateFlow<String?>(null)

    /** What is running in each chat. Chats work side by side; `ToolHub` lets one at a time use the phone. */
    private val runs = MutableStateFlow<Map<String, ChatRun>>(emptyMap())

    /** Each chat's turns that have not ended: the one running and any waiting for it. Main thread only. */
    private val jobs = mutableMapOf<String, List<Job>>()

    /** [pick] of the open chat's run, for the screen. */
    private fun <T> ofCurrent(initial: T, pick: (ChatRun) -> T): StateFlow<T> =
        kotlinx.coroutines.flow.combine(threadId, runs) { id, all -> pick(all[id] ?: ChatRun()) }
            .stateIn(scope, SharingStarted.Eagerly, initial)

    private fun update(id: String, change: (ChatRun) -> ChatRun) = runs.update { it + (id to change(it[id] ?: ChatRun())) }

    val current: StateFlow<String?> = threadId

    /** A request this screen ran to its end, and what AURA answered. */
    class Finished(val request: String, val reply: String)

    private val _finished = MutableSharedFlow<Finished>(extraBufferCapacity = 8)

    /** Not told for a task the user stopped, or one handed to another surface, which tells it itself. */
    val finished: SharedFlow<Finished> get() = _finished

    val chats = ChatListState(core, scope)

    /** The current chat's last model request, for the context meter; null before one in this session. */
    val usage: StateFlow<Usage?> = kotlinx.coroutines.flow.combine(threadId, core.engine.usage) { id, all -> id?.let { all[it] } }
        .stateIn(scope, SharingStarted.Eagerly, null)
    val items: StateFlow<List<ItemRow>> = threadId
        .flatMapLatest { id -> id?.let(core.threads::items) ?: flowOf(emptyList()) }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    /** The open chat's questions; and, for another chat that is waiting for an answer, its id. */
    val prompts: StateFlow<List<UserBroker.Pending>> =
        kotlinx.coroutines.flow.combine(threadId, core.broker.pending) { id, all -> all.filter { it.threadId == id } }
            .stateIn(scope, SharingStarted.Eagerly, emptyList())
    val askingElsewhere: StateFlow<String?> =
        kotlinx.coroutines.flow.combine(threadId, core.broker.pending) { id, all -> all.firstOrNull { it.threadId != id }?.threadId }
            .stateIn(scope, SharingStarted.Eagerly, null)
    val running = ofCurrent(false) { it.running }
    val bubbles = ofCurrent(emptyList<ToolBubble>()) { it.bubbles }

    /** What the run is doing now, in words, for a caller without bubbles: the running call's title, else "Thinking". */
    val status = ofCurrent<String?>(null) { run ->
        if (!run.running) null else run.bubbles.lastOrNull { it.state == BubbleState.RUNNING }?.face?.title ?: "Thinking"
    }
    val plan = ofCurrent(null) { it.plan }

    /** The reply as the model writes it, or null when nothing is being written. */
    val live = ofCurrent(null) { it.live }

    /** The last turn stopped at its time limit; the chat offers "Keep going". */
    val outOfTime = ofCurrent(false) { it.outOfTime }

    /** A run the app died in the middle of, as (thread, request); the chat offers to continue it. */
    val interrupted = MutableStateFlow(core.interrupted()?.takeIf { core.engine.isIdle() })

    /** What the idle review left for the user: (staged memories, skill drafts). */
    val learned = MutableStateFlow(0 to 0)

    fun refreshLearned() = scope.launch {
        learned.value = withContext(Dispatchers.IO) { core.memory.staged().size to core.learning.drafts.list().size }
    }
    val models = MutableStateFlow(emptyList<ModelChoice>())
    val catalog = MutableStateFlow<Catalog?>(null)

    /** Who is signed in; the app sets it. */
    val profile = MutableStateFlow(Profile())

    /** Null when the selected model has no thinking control, which hides the menu. */
    val thinking = MutableStateFlow<Thinking?>(null)

    /** Re-read what another screen may have changed: the provider and the model. */
    fun refresh() = scope.launch {
        models.value = withContext(Dispatchers.IO) { runCatching { modelChoices() }.getOrDefault(emptyList()) }
        thinking.value = withContext(Dispatchers.IO) { runCatching { thinkingNow() }.getOrNull() }
    }

    private fun modelChoices(): List<ModelChoice> {
        val selected = keys.getSelectedEndpointId()
        return core.endpoints.allEndpoints().mapNotNull { endpoint ->
            if (endpoint.requiresKey && !keys.isConfigured(endpoint.id)) return@mapNotNull null
            val model = keys.getSelectedModel(endpoint.id) ?: endpoint.defaultModelId.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            ModelChoice(endpoint.id, endpoint.displayName, model, endpoint.id == selected)
        }
    }

    /**
     * The selected model's thinking levels ([ThinkingSupport.levelsFor]) and the saved level, clamped
     * to them. Reads the facts its listing gave at selection, so OpenRouter's exact flag wins.
     */
    private fun thinkingNow(): Thinking? {
        val id = keys.getSelectedEndpointId()
        val endpoint = core.endpoints.allEndpoints().firstOrNull { it.id == id } ?: return null
        val model = keys.getSelectedModel(id) ?: endpoint.defaultModelId.ifBlank { return null }
        val levels = ThinkingSupport.levelsFor(endpoint, model, keys.getSelectedModelReasoning(id), keys.getSelectedModelCanDisableThinking(id))
        if (levels.size < 2) return null
        return Thinking(levels, ThinkingSupport.clamp(keys.getGeneration(id).reasoning, levels))
    }

    /**
     * Saves [level] for the selected provider. Settings → Model reads the same value, and the next
     * request uses it: the agent resolves the model at the start of every turn.
     */
    fun setThinking(level: ReasoningLevel) {
        val id = keys.getSelectedEndpointId()
        keys.setGeneration(id, keys.getGeneration(id).copy(reasoning = level))
        thinking.value = thinking.value?.copy(current = level)
    }

    /** Use another provider that is already set up. The model sheet then lists its models. */
    fun pickProvider(choice: ModelChoice) {
        keys.setSelectedEndpointId(choice.endpointId)
        refresh()
    }

    /**
     * Lists [endpointId]'s models from its `/models` endpoint.
     * - Fails: on a network or key error the list holds only the saved model, with the error.
     */
    fun loadCatalog(endpointId: String = keys.getSelectedEndpointId()) = scope.launch {
        val endpoint = withContext(Dispatchers.IO) { core.endpoints.allEndpoints().firstOrNull { it.id == endpointId } } ?: return@launch
        val saved = keys.getSelectedModel(endpointId) ?: endpoint.defaultModelId
        val fallback = listOfNotNull(saved.takeIf { it.isNotBlank() }?.let { ModelInfo(it, keys.getSelectedModelVisionCapable(endpointId) ?: true) })
        if (catalog.value?.endpointId != endpointId || catalog.value?.error != null) catalog.value = Catalog(endpointId, fallback, loading = true)
        val result = ModelCatalog.fetch(endpoint, keys.getKey(endpointId).orEmpty())
        catalog.value = result.fold(
            onSuccess = { list -> Catalog(endpointId, list.sortedWith(compareByDescending<ModelInfo> { it.visionCapable }.thenBy { it.id }), loading = false) },
            onFailure = { error -> Catalog(endpointId, fallback, loading = false, error = (error as? ModelCatalog.ModelFetchError)?.userMessage ?: "Could not list the models.") },
        )
    }

    /** Saves [model] for the selected provider, with its context window and vision flag. */
    fun chooseModel(model: ModelInfo) {
        keys.saveModelChoice(keys.getSelectedEndpointId(), model.id, model)
        refresh()
    }

    fun open(id: String?) {
        threadId.value = id
    }

    /** Continue the run the app died in, from its last saved step; or let it go. */
    fun resume(go: Boolean) {
        val (id, _) = interrupted.value ?: return
        interrupted.value = null
        core.forgetInterrupted(id)
        if (!go) return
        scope.launch {
            // A benchmark task's thread is deleted after its run; nothing to continue then.
            if (core.threads.thread(id) == null) return@launch
            open(id)
            send(CONTINUE, emptyList())
        }
    }

    fun answer(promptId: String, answer: String?) = core.broker.answer(promptId, answer)

    /** A tap on a "which one?" card: answers the open question, or is sent as a message. */
    fun pick(name: String) {
        val waiting = prompts.value.firstOrNull { !it.isConfirm }
        if (waiting != null) answer(waiting.id, name) else send(name, emptyList())
    }

    fun stop() {
        jobs[threadId.value].orEmpty().forEach { it.cancel() }
    }

    /** True while the composer holds an edit of the last message: sending replaces that turn. */
    val editing = MutableStateFlow(false)

    fun startEdit() {
        editing.value = true
    }

    /** Run the last turn again from the same message. Only offered when that turn changed nothing. */
    fun regenerate() = redo(null)

    /** Take back the last turn and send [text] (or the same message again) in its place. */
    private fun redo(text: String?) = scope.launch {
        val id = threadId.value ?: return@launch
        if (running.value) return@launch
        val (asked, files) = core.threads.undo(id) ?: return@launch
        start(text ?: asked, files)
    }

    fun send(text: String, files: List<Attachment>) {
        if (editing.value) {
            editing.value = false
            if (text.isNotBlank()) redo(text)
            return
        }
        if (text.isBlank() && files.isEmpty()) return
        start(text, files)
    }

    private fun start(text: String, files: List<Attachment>) {
        scope.launch {
            // The open chat may have been deleted from the list.
            val id = threadId.value?.takeIf { core.threads.thread(it) != null } ?: core.threads.create().id.also { threadId.value = it }
            // Before steering: a side question must not reach the running task.
            Btw.questionIn(text)?.let { core.btw(id, it); return@launch }
            // Also when the turn is not this screen's own: another surface may be working in this chat.
            if (core.engine.steer(id, text, files)) return@launch
            // Nothing took it. A goal between turns (its judge is thinking) is replaced; a turn that is
            // only finishing is left to finish, and the engine starts this one after it.
            if (runs.value[id]?.goal == true) jobs[id].orEmpty().forEach { it.cancelAndJoin() }
            screen?.releaseIdlePause()
            if (interrupted.value?.first == id) {
                interrupted.value = null
                core.forgetInterrupted(id)
            }
            val goal = Goals.goalIn(text)
            val before = jobs[id].orEmpty().filter { it.isActive }
            if (before.isEmpty()) update(id) { ChatRun(running = true, goal = goal != null) }
            jobs[id] = before + launch {
                var reply: String? = null
                try {
                    core.send(id, text, files, handOffScreen = screen?.isOn() == true, stream = true).collect { event ->
                        when (event) {
                            is AgentEvent.TurnStarted -> update(id) { it.copy(goal = goal != null) }
                            is AgentEvent.ToolStarted -> update(id) {
                                it.copy(live = null, bubbles = ToolBubbles.started(it.bubbles, event.callId, event.tool, event.face))
                            }
                            is AgentEvent.Streaming -> update(id) { it.copy(live = event.text.takeIf(String::isNotBlank)) }
                            is AgentEvent.ToolFinished -> update(id) { it.copy(bubbles = ToolBubbles.finished(it.bubbles, event.callId, event.ok)) }
                            is AgentEvent.PlanUpdated -> update(id) { it.copy(plan = event) }
                            // Work on the screen happens on the other surface, where it can be watched and paused.
                            is AgentEvent.TurnEnded -> when (event.end) {
                                TurnEnd.HANDED_OFF -> screen?.handOff(id, text)
                                TurnEnd.LIMIT -> { reply = event.message; update(id) { it.copy(outOfTime = true) } }
                                TurnEnd.CANCELLED -> Unit
                                else -> reply = event.message ?: "It could not be finished."
                            }
                            // The written reply is in the transcript now; the live copy goes.
                            is AgentEvent.AssistantText -> update(id) { it.copy(live = null) }
                            is AgentEvent.Card, is AgentEvent.UserPromptRequested -> Unit
                        }
                    }
                    reply?.let { _finished.tryEmit(Finished(text, it)) }
                } finally {
                    val self = coroutineContext[Job]
                    val waiting = jobs[id].orEmpty().any { it.isActive && it !== self }
                    update(id) { if (waiting) ChatRun(running = true) else it.copy(running = false, goal = false, bubbles = emptyList(), live = null) }
                }
            }
        }
    }

    /** Stops every task and waits until each has written how it ended. */
    suspend fun close() = jobs.values.flatten().forEach { it.cancelAndJoin() }
}

/** Another surface that does the screen work a chat asks for: the phone's overlay. */
interface ScreenHandOff {
    /** False when it cannot be shown now; the chat's own turn then drives the screen. */
    fun isOn(): Boolean

    /** Runs [text] there as the continuation of the turn in [threadId]. */
    fun handOff(threadId: String, text: String)

    /** A new request is the user handing the phone back: clears a pause that protects no task. */
    fun releaseIdlePause()
}

/** Sent by "Continue" after the app died mid-run; the thread holds the work up to the last step. */
private const val CONTINUE = "Continue the task from where you were stopped. Look at the screen first if you were using it."
