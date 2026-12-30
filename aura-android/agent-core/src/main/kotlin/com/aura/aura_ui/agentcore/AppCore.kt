package com.aura.aura_ui.agentcore

import com.aura.aura_ui.KeyValueStore
import com.aura.aura_ui.mcp.bridge.CustomEndpointStore
import com.aura.aura_ui.mcp.bridge.ProviderKeyStore
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.toList

/**
 * What a shared screen may ask of the app it runs in: `AgentCore` on the phone, `DesktopCore` on the PC.
 *
 * - Contract: only what the screens in `shared-ui/` use. What one app alone has (the overlay, app maps,
 *   notifications, the bridge) stays on that app's own class. A choice set here holds from the next step
 *   the agent takes, and after a restart.
 */
interface AppCore {
    val threads: ThreadStore
    val engine: AgentEngine
    val broker: UserBroker
    val memory: MemoryStore
    val skills: SkillStore
    val learning: Learning
    val jobs: JobStore
    val telemetry: AgentTelemetry
    val connectors: ConnectorStore
    val oauth: McpOAuth

    /** Provider keys, the chosen provider and its model. */
    val keys: ProviderKeyStore
    val endpoints: CustomEndpointStore
    val models: ModelProvider
    val choices: AgentChoices

    /** Why a key cannot be stored safely here, for the user to read, or null when it can. */
    val keyStoreProblem: String?

    /** Days to keep run logs, 0 for never delete; see [LogKeep]. */
    var keepLogDays: Long

    /** The Tavily web-search key, or null when none is saved. */
    fun webSearchKey(): String?

    /** Saves the web-search key; null removes it. False, and nothing written, where it cannot be stored safely. */
    fun setWebSearchKey(value: String?): Boolean

    /**
     * The chat and request of a run the app died in the middle of, or null. With more than one, the
     * others are offered at the next launches.
     * - Contract: only meaningful at launch, before any turn starts; a running turn also holds the mark.
     */
    fun interrupted(): Pair<String, String>?

    fun forgetInterrupted(threadId: String)

    var approvalMode: ApprovalMode
        get() = choices.approvalMode
        set(value) { choices.approvalMode = value }

    /**
     * Start [text] as a new turn in [threadId], or as a goal when it begins with `/goal`.
     * - Contract: a goal stays in the chat for all its turns, so its loop keeps control: [handOffScreen] does not apply to it.
     */
    fun send(threadId: String, text: String, files: List<Attachment> = emptyList(), handOffScreen: Boolean = false, stream: Boolean = false): Flow<AgentEvent> {
        val goal = Goals.goalIn(text) ?: return engine.runTurn(threadId, text, files, handOffScreen = handOffScreen, stream = stream)
        return Goals.goalLoop(
            goal,
            turn = { said, quiet -> engine.runTurn(threadId, said, files.takeIf { !quiet }.orEmpty(), quiet = quiet, stream = stream) },
            judge = { evidence -> askFast(Goals.JUDGE_SYSTEM, evidence) },
            notice = { threads.append(threadId, ItemKind.NOTICE, it) },
        )
    }

    /**
     * A read-only question for the agent, answered in a temporary chat that is deleted afterwards; null when
     * no answer came in time. Works beside a running task and never takes the screen; see [AgentQuestion].
     */
    suspend fun ask(question: String): String? = AgentQuestion.ask(
        question,
        create = { threads.create(question.take(QUESTION_TITLE)).id },
        delete = { threads.delete(it) },
        turn = { id, text -> engine.runTurn(id, text, mode = RunMode.BACKGROUND) },
    )

    /** One question to the FAST model, or null when it gave no answer. */
    suspend fun askFast(system: String, input: String): String? = models.resolve(ModelRole.FAST)?.ask(system, input)

    /** Answer a `/btw` side question in [threadId]; see [Btw.answer]. */
    suspend fun btw(threadId: String, question: String): String = Btw.answer(threads, models.resolve(ModelRole.FAST), threadId, question)

    suspend fun briefingOn(): Boolean = Briefing.isOn(jobs.list())

    /** Add or remove the daily [Briefing] job. Fails: with [Schedule.MAX_JOBS] jobs already, it stays off. */
    suspend fun setBriefing(on: Boolean) {
        val existing = jobs.list().filter { it.prompt == Briefing.PROMPT }
        if (on && existing.isEmpty()) jobs.add(Briefing.PROMPT, null, Briefing.AT_MINUTE)
        if (!on) existing.forEach { jobs.cancel(it.rowid) }
    }
}

/**
 * The user's choices about how AURA behaves, on either app.
 * - Reads/Writes: `approval_mode`, `talk_style`, `denied_apps`, `denied_contacts` in [store].
 * - Fails: a value that cannot be read counts as not set.
 */
class AgentChoices(private val store: KeyValueStore) {
    /** How often AURA stops to check with the user; see [ApprovalMode]. */
    var approvalMode: ApprovalMode
        get() = read(KEY_APPROVAL_MODE, ApprovalMode.ASK, ApprovalMode::valueOf)
        set(value) = store.edit().putString(KEY_APPROVAL_MODE, value.name).apply()

    /** How AURA talks; see [TalkStyle]. */
    var talkStyle: TalkStyle
        get() = read(KEY_TALK_STYLE, TalkStyle.BALANCED, TalkStyle::valueOf)
        set(value) = store.edit().putString(KEY_TALK_STYLE, value.name).apply()

    /** Apps AURA must never open or act in, as the user typed them. Enforced by [Approvals.blocked]. */
    var deniedApps: Set<String>
        get() = store.getStringSet(KEY_DENIED_APPS, null).orEmpty()
        set(value) = saveNames(KEY_DENIED_APPS, value)

    /** People AURA must never message, by name or number. Enforced by [Approvals]. */
    var deniedContacts: Set<String>
        get() = store.getStringSet(KEY_DENIED_CONTACTS, null).orEmpty()
        set(value) = saveNames(KEY_DENIED_CONTACTS, value)

    private fun <T> read(key: String, default: T, parse: (String) -> T): T =
        store.getString(key, null)?.let { runCatching { parse(it) }.getOrNull() } ?: default

    private fun saveNames(key: String, names: Set<String>) =
        store.edit().putStringSet(key, names.map(String::trim).filter(String::isNotEmpty).toSet()).apply()

    private companion object {
        const val KEY_APPROVAL_MODE = "approval_mode"
        const val KEY_TALK_STYLE = "talk_style"
        const val KEY_DENIED_APPS = "denied_apps"
        const val KEY_DENIED_CONTACTS = "denied_contacts"
    }
}

/**
 * One read-only question to the agent in a temporary chat: the chat is deleted however the question ends.
 * - Contract: [turn] runs a [RunMode.BACKGROUND] turn. Stopping the caller cancels the turn; [delete] still runs.
 * - Fails: no answer in [timeMs], or a turn that did not finish with an answer, gives null.
 * - Why the parts are lambdas: the chat store is a database, and the cleanup is what the tests check.
 */
internal object AgentQuestion {
    /** The longest wait for an answer: a connector may take its time, and a call cannot wait longer than this. */
    const val TIME_MS = 90_000L

    /** Answers in one or two spoken sentences, facts only, and says what could not be found out. */
    const val PREAMBLE = "This is a question from the person on a voice call. It was asked aloud, and nobody is watching. " +
        "You can read (connected services, the web, memory, notifications, the calendar) but you cannot change anything or use the screen. " +
        "Answer in one or two short sentences, plain text, no markdown, in the language of the question. Give facts only. " +
        "Do not put a phone number in the answer unless the question asks for the number itself. " +
        "If you cannot find it out, say what you could not find out. If answering needs the screen or a change, say that it has to be started as a task.\n\nQuestion: "

    suspend fun ask(
        question: String,
        create: suspend () -> String,
        delete: suspend (String) -> Unit,
        turn: (threadId: String, text: String) -> Flow<AgentEvent>,
        timeMs: Long = TIME_MS,
    ): String? {
        val threadId = create()
        try {
            val ended = withTimeoutOrNull(timeMs) {
                turn(threadId, PREAMBLE + question).toList().filterIsInstance<AgentEvent.TurnEnded>().lastOrNull()
            }
            return ended?.takeIf { it.end == TurnEnd.ANSWERED }?.message?.takeIf { it.isNotBlank() }
        } finally {
            withContext(NonCancellable) { delete(threadId) }
        }
    }
}

private const val QUESTION_TITLE = 40
