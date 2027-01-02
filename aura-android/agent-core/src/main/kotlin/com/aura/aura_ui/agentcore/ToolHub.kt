package com.aura.aura_ui.agentcore

import ai.koog.agents.core.annotation.InternalAgentsApi
import ai.koog.agents.core.tools.Tool
import ai.koog.agents.core.tools.ToolDescriptor
import ai.koog.agents.core.tools.ToolParameterDescriptor
import ai.koog.agents.core.tools.ToolParameterType
import ai.koog.agents.core.tools.ToolRegistry
import ai.koog.serialization.JSONElement
import ai.koog.serialization.JSONObject
import ai.koog.serialization.JSONSerializer
import ai.koog.serialization.kotlinx.toKoogJSONElement
import ai.koog.serialization.kotlinx.toKotlinxJsonElement
import ai.koog.serialization.kotlinx.toKotlinxJsonObject
import ai.koog.serialization.typeToken
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import com.aura.aura_ui.agent.llm.ToolArguments
import com.aura.mcp.bridge.BrowserAction
import com.aura.mcp.bridge.BrowserSessionMode
import com.aura.mcp.cache.ScreenControl
import com.aura.mcp.tools.ScreenRead
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * The tool layer: every tool the model can call, from every source, behind one gate.
 *
 * - Contract: [HubTool.execute] is the only path from the model to a tool. It runs
 *   [Approvals], asks the user when told to, dispatches, then fences, clamps and taints the
 *   result. A refused or failed call returns an error result the model can re-plan from; only
 *   cancellation is thrown.
 * - Why the gate lives inside the tool: Koog's tool pipeline can observe a call but cannot veto
 *   one, so a check placed anywhere else is advisory.
 * - Change together: `ToolSources.kt` (where specs come from), `Approvals.kt`, `README.md`.
 */

/**
 * Call first when catching everything: throws when this coroutine was cancelled, and returns when
 * [e] is a failure like any other.
 * - Why not "is it a CancellationException": a library's own timeout is one too, and rethrowing it
 *   would end the whole turn in silence.
 */
internal suspend fun rethrowIfCancelled(e: Throwable) {
    currentCoroutineContext().ensureActive()
    if (e is Error) throw e
}

/** What a tool returned, as the model reads it. */
@Serializable
data class ToolOutcome(val text: String, val isError: Boolean = false)

/** What a [ToolSource] returned, before the hub fences and clamps it. */
class SourceResult(
    val text: String,
    val isError: Boolean = false,
    /** A screenshot to show the model on the next request, or null. */
    val imagePng: ByteArray? = null,
    /** For the run log: what a gesture pressed. Never shown to the model. */
    val shot: StepShot? = null,
)

/** Everything the hub knows about one tool. */
data class ToolSpec(
    val descriptor: ToolDescriptor,
    val risk: ToolRisk,
    val origin: ToolOrigin,
    /** The group this tool loads with. [ToolHub.CORE] is always loaded. */
    val toolset: String,
    /** What kind of untrusted text the result carries, or null when the harness wrote it. */
    val resultOrigin: Origin?,
    /** True when a connector's server says this tool changes something; it then counts as [Effect.CHANGE] at least. */
    val declaresWrite: Boolean = false,
    /** What a connector's server calls it. The checker and the card read this one: [name] may be cut or changed ([ToolNames]). */
    val serverName: String = descriptor.name.substringAfter("__"),
) {
    val name: String get() = descriptor.name
}

/** A place tools come from: the phone, a connector, or Kotlin code in this package. */
interface ToolSource {
    val id: String

    /** Fails: an unreachable source returns an empty list, so one dead connector never blocks a turn. */
    suspend fun list(): List<ToolSpec>

    suspend fun call(name: String, args: JsonObject, turn: TurnState): SourceResult

    suspend fun close() {}

    /** The name a person knows it by. */
    val label: String get() = id

    /** What keeps some or all of it from being used now, for the agent and the user, or null. As of the last [list]. */
    val trouble: String? get() = null
}

/** A tool implemented in Kotlin inside the app. */
class NativeTool(val spec: ToolSpec, val run: suspend (JsonObject, TurnState) -> SourceResult)

class NativeToolSource(override val id: String, private val tools: List<NativeTool>) : ToolSource {
    override suspend fun list(): List<ToolSpec> = tools.map { it.spec }

    fun tools(): List<String> = tools.map { it.spec.name }

    override suspend fun call(name: String, args: JsonObject, turn: TurnState): SourceResult =
        tools.firstOrNull { it.spec.name == name }?.run?.invoke(args, turn)
            ?: SourceResult("Unknown tool: $name", isError = true)
}

/**
 * The mutable state of one turn, shared by the engine and the tools it runs.
 *
 * - Contract: one instance per turn, never reused. Thread-safe.
 */
class TurnState(
    val threadId: String,
    val mode: RunMode,
    /** Untrusted origins already in the thread's stored context. */
    inheritedTaint: Set<Origin> = emptySet(),
    /** True when this turn must not drive the screen itself: asking for the `screen` toolset ends it. */
    val handsOffScreen: Boolean = false,
    /** The chat's screens from earlier turns ([ScreenHistory.decode]); this turn's ids continue after them. */
    earlierScreens: List<ScreenHistory.Entry> = emptyList(),
    /** Names this task in the run log ([RunJournal]) and in its chat ([ItemKind.RUN]). A turn that continues a hand-off keeps it. */
    val runId: String = UUID.randomUUID().toString(),
    private val sink: suspend (AgentEvent) -> Unit,
) {
    /** The user's own words for this turn. A link may carry only these off to an app; see `ToolHub`. */
    @Volatile
    var request: String = ""

    /** Set when the turn asked for the screen and [handsOffScreen] is true. */
    @Volatile
    var handedOff: Boolean = false

    val taint = TurnTaint(inheritedTaint)

    /** The web links this chat was given; `ToolHub.linksOf` hands the chat's own set to each turn. */
    @Volatile
    var seenLinks: SeenLinks = SeenLinks()

    /** Every screen this chat went through; read by the `screens`, `screen` and `screen_diff` tools. */
    val screens = ScreenHistory(runId, earlierScreens)

    /** Records the screens nobody read ([ScreenWatcher]); started by the turn's first phone call. */
    private var watcher: kotlinx.coroutines.Job? = null

    /** Starts [launch] once per turn; later calls do nothing. */
    @Synchronized
    fun watchScreens(launch: () -> kotlinx.coroutines.Job) {
        if (watcher == null) watcher = launch()
    }

    /** Ends the watcher; called when the turn ends, however it ends. */
    fun stopWatching() {
        watcher?.cancel()
    }

    /** What the run has done, for the ledger the engine shows the model on long tasks. */
    val ledger = RunLedger()

    /** Every successful phone action this turn, anchored on labels; kept in the run digest. */
    val trace: MutableList<Step> = java.util.Collections.synchronizedList(mutableListOf())

    /** Pages this turn read with `web_extract`, url to title, in order: the source chips under its answer. */
    val sources: MutableMap<String, String> = java.util.Collections.synchronizedMap(LinkedHashMap())

    fun cite(url: String, title: String) {
        sources.putIfAbsent(url, title)
    }

    /** The last page of each browser session (`scratch`, `mine`), which `browser_act` numbers refer to. */
    val pages: MutableMap<String, JsonObject> = ConcurrentHashMap()

    /** The skill this turn read with `skill_view`, if any; kept in the run digest. */
    @Volatile
    var skillUsed: String? = null

    /**
     * The text AURA last put somewhere it can be sent from: a field it typed into, or an app it
     * opened with the text filled in. Shown on the next card, and cleared once a press sent it.
     */
    @Volatile
    var lastTyped: String? = null

    /** True once the user pressed "Send all in this task". Purchases, deletes and unchecked presses still ask. */
    @Volatile
    var sendAll: Boolean = false

    /** Something the user added while the turn was running. */
    class Added(val text: String, val files: List<Attachment>)

    /** One thing the user said; [question] is AURA's own text, kept apart so it never counts as theirs. */
    private data class Said(val text: String, val question: String?)

    private val said = mutableListOf<Said>()

    /**
     * What the user themselves said in this chat, oldest first: messages, answers, changes typed on a
     * card. AURA's question follows an answer in square brackets, which it cannot close itself.
     */
    val userMessages: List<String>
        @Synchronized get() = said.map { (text, question) ->
            if (question == null) text else "$text [answer to the assistant's question: ${question.replace(Regex("[\\[\\]\\s]+"), " ").take(ToolHub.MAX_QUESTION)}]"
        }

    /**
     * True when the user's own words hold [text] as whole words, in any case and spacing.
     * AURA's questions do not count, and neither does a piece of a word or number ("4" in "14").
     */
    @Synchronized
    fun userSaid(text: String): Boolean {
        val whole = Regex("(?<![\\p{L}\\p{M}\\p{N}])" + Regex.escape(plain(text)) + "(?![\\p{L}\\p{M}\\p{N}])")
        return said.any { whole.containsMatchIn(plain(it.text)) }
    }

    private fun plain(text: String) = text.trim().lowercase().replace(Regex("\\s+"), " ")

    /** Sites the user let AURA type anything into until this task ends. */
    val typingAllowed: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** The last `read_notifications`: what each one says, by its key. */
    @Volatile
    var notifications: Map<String, String> = emptyMap()

    /** Takes over what the user said and allowed in [chatTurn], which handed its task to this turn. */
    @Synchronized
    fun continueFrom(chatTurn: TurnState) {
        said += synchronized(chatTurn) { chatTurn.said.toList() }
        steering += chatTurn.endSteering()
        sendAll = chatTurn.sendAll
        typingAllowed += chatTurn.typingAllowed
    }

    /**
     * Records the user's own words. [question] is what AURA asked to get them: it gives a short
     * answer its meaning, but it is AURA's text, so a link in it is not one the user gave.
     */
    @Synchronized
    fun heard(text: String, question: String? = null) {
        seenLinks.user(text)
        said += Said(text, question)
        // The user may have just fixed what made a call fail, such as a permission.
        failures.clear()
    }

    /**
     * True while the model was shown the phone server's latest look and still has it in its context,
     * so a changes-only read says something it can use.
     * - Why: the server compares with its own last look, and not every look reaches the model whole
     *   (another turn's, a `query`, one inside `do_steps`), and compaction removes old ones.
     */
    @Volatile
    var canDiff: Boolean = false

    /** Estimated prompt size right after the last compaction; see `AgentEngine.compactIfOver`. */
    @Volatile
    var compactedAt: Int = 0
    private val toolsets = mutableSetOf(ToolHub.CORE)
    private val images = ArrayDeque<ByteArray>()
    private val steering = ArrayDeque<Added>()
    private var steeringClosed = false
    private val notes = ArrayDeque<String>()
    private val failures = mutableMapOf<String, Int>()

    /** True once a call that is not a read got past the gate: such a turn is never run again by "regenerate". */
    @Volatile
    var changed: Boolean = false

    /** Phone calls this turn that changed something (not reads) and succeeded. */
    @Volatile
    var actions: Int = 0
        private set

    @Synchronized
    fun noteAction() {
        actions++
    }

    /** Queue reference text found in the background; it is shown after the next tool result. */
    @Synchronized
    fun note(text: String) {
        seenLinks.result("web_search", "", text)
        notes.addLast(text)
    }

    @Synchronized
    fun drainNotes(): List<String> = notes.toList().also { notes.clear() }

    suspend fun emit(event: AgentEvent) = sink(event)

    /** Toolsets and single tools in the order they were loaded, as `set:<name>` / `tool:<name>`. */
    private val loadOrder = mutableListOf("set:" + ToolHub.CORE)

    @Synchronized
    fun load(toolset: String): Boolean = toolsets.add(toolset).also { if (it) loadOrder += "set:$toolset" }

    @Synchronized
    fun loaded(): Set<String> = toolsets.toSet()

    /** Make one tool callable without its whole toolset (`load_tools`). */
    @Synchronized
    fun loadTool(name: String): Boolean = ("tool:$name" !in loadOrder).also { if (it) loadOrder += "tool:$name" }

    @Synchronized
    fun loadOrder(): List<String> = loadOrder.toList()

    @Synchronized
    fun stashImage(png: ByteArray) {
        images.addLast(png)
    }

    /**
     * Queue something the user said while the turn was running; the model gets it with its next request.
     * Returns false once the turn is past its last request: the caller sends it as a new turn.
     */
    @Synchronized
    fun steer(text: String, files: List<Attachment> = emptyList()): Boolean {
        if (steeringClosed) return false
        heard(text)
        steering.addLast(Added(text, files))
        return true
    }

    @Synchronized
    fun drainSteering(): List<Added> = steering.toList().also { steering.clear() }

    /**
     * What is waiting, for a loop about to end. With nothing waiting the turn is closed to [steer] in
     * the same locked step, so a message is either returned here or refused there, never lost between.
     */
    @Synchronized
    fun drainSteeringOrClose(): List<Added> = drainSteering().also { if (it.isEmpty()) steeringClosed = true }

    /** Closes the turn to [steer] and returns what the model never got to see. */
    @Synchronized
    fun endSteering(): List<Added> = drainSteering().also { steeringClosed = true }

    /** Count a failed call and return how many times this exact call has failed this turn. */
    @Synchronized
    fun noteFailure(callKey: String): Int = ((failures[callKey] ?: 0) + 1).also { failures[callKey] = it }

    @Synchronized
    fun failuresOf(callKey: String): Int = failures[callKey] ?: 0

    /** Calls this turn that were refused unrun: repeated after failing, or unreadable. `AgentEngine` ends a turn with too many. */
    val blockedCalls = AtomicInteger()

    /**
     * Start counting again: something changed, so the same call may work now. "som_id 5" on the next
     * screen is another button.
     */
    @Synchronized
    fun forgetFailures() = failures.clear()

    /** The screenshots produced since the last call, oldest first. */
    @Synchronized
    fun drainImages(): List<ByteArray> = images.toList().also { images.clear() }
}

/**
 * Puts a question in front of the user and waits for the answer.
 *
 * - Contract: [ask] returns the chosen option or typed text, or null when the user did not answer
 *   within [timeoutMs], the turn was cancelled, or nobody is watching ([RunMode.BACKGROUND]).
 *   Callers must treat null as "no".
 */
class UserBroker(
    private val timeoutMs: Long = 120_000L,
    /**
     * Another surface that asks the user (the overlay, the voice companion). Returns null when it
     * does not handle this turn, else the answer wrapped in a `Result` (a null answer is "no reply").
     */
    private val elsewhere: suspend (TurnState, Pending) -> Result<String?>? = { _, _ -> null },
) {

    /**
     * - [threadId]: the chat that asks. Chats run side by side, so an answer given in another one is not for it.
     * - [isConfirm]: the question stands in front of a step, so its first option is the yes and its last the no.
     * - [needsTap]: a spoken yes in a call does not count, see [ApprovalCard.needsTap].
     * - [canChange]: a typed answer is a change to that step, so the surface offers a text field too.
     */
    data class Pending(
        val id: String,
        val threadId: String,
        val question: String,
        val options: List<String>,
        val isConfirm: Boolean = false,
        val canChange: Boolean = false,
        val needsTap: Boolean = false,
    )

    private val waiting = ConcurrentHashMap<String, CompletableDeferred<String?>>()
    private val _pending = MutableStateFlow<List<Pending>>(emptyList())

    /** What the UI should be showing right now. */
    val pending: StateFlow<List<Pending>> = _pending.asStateFlow()

    suspend fun ask(turn: TurnState, question: String, options: List<String>, confirm: Boolean = false, canChange: Boolean = false, needsTap: Boolean = false): String? {
        if (turn.mode == RunMode.BACKGROUND) return null
        val prompt = Pending(UUID.randomUUID().toString(), turn.threadId, question, options, confirm, canChange, needsTap)
        elsewhere(turn, prompt)?.let { routed ->
            turn.emit(AgentEvent.UserPromptRequested(prompt.id, question, options))
            return routed.getOrNull()
        }
        val answer = CompletableDeferred<String?>()
        waiting[prompt.id] = answer
        _pending.update { it + prompt }
        return try {
            turn.emit(AgentEvent.UserPromptRequested(prompt.id, question, options))
            withTimeoutOrNull(timeoutMs) { answer.await() }
        } finally {
            waiting.remove(prompt.id)
            _pending.update { it - prompt }
        }
    }

    fun answer(promptId: String, answer: String?) {
        waiting[promptId]?.complete(answer)
    }

    /**
     * - Contract: true only for a clear yes. A spoken or typed answer counts ("yes", "go ahead");
     *   silence, a timeout or anything unclear is a no.
     */
    suspend fun confirm(turn: TurnState, question: String, needsTap: Boolean = false): Boolean =
        ask(turn, question, listOf(ALLOW, DENY), confirm = true, needsTap = needsTap)?.trim()?.let(YES::matches) == true

    companion object {
        const val ALLOW = "Allow"
        const val DENY = "Deny"
        internal val YES = Regex("(?i)(allow|yes|yeah|yep|ok|okay|sure|confirm|go ahead|do it|send it|looks good)[.! ]*")
    }
}

class ToolHub(
    /** Read at every [refresh], so a connector added mid-session shows up on the next turn. */
    private val sources: () -> List<ToolSource>,
    private val broker: UserBroker,
    /** Says what a press does. Null in tests that press nothing. */
    private val effects: EffectCheck? = null,
    /**
     * Everything on the phone's latest look, for [effects]. Null when the phone cannot tell (an older
     * app behind the bridge): a press is then never confirmed, so it asks in the Ask and Auto modes.
     */
    private val controls: () -> List<ScreenControl>? = { emptyList() },
    /**
     * What the checker's answers about the app in front are remembered under: its package, or null
     * for a browser (one app that holds every site) and when the app is unknown.
     */
    private val screenPlace: suspend () -> String? = { null },
    /** True when the app in front is a browser, so what is typed there goes to a website. True when unsure. */
    private val browserInFront: suspend () -> Boolean = { false },
    private val settings: () -> SafetySettings = { SafetySettings() },
    /** The readable run log. Null in tests. */
    private val journal: RunJournal? = null,
    /** The app in front, by its label, for the verification card's title. Null when unknown. */
    private val appLabel: suspend () -> String? = { null },
    /**
     * True when a link lands in a browser, or may: such a link must be one somebody gave AURA.
     * Fails closed: true when unsure.
     */
    private val opensWeb: (url: String, pkg: String?) -> Boolean = { _, _ -> true },
    /** The package `open_deeplink` would pin for an `app_name`, or null when no app matches. */
    private val packageFor: (name: String) -> String? = { null },
    /** The som_ids carrying a label on the latest screen read, for `do_steps`. */
    private val findTarget: (label: String) -> List<Int> = { emptyList() },
    /** Any element's label on the latest screen read, for the run's trace. */
    private val elementLabel: (somId: Int) -> String? = { null },
    /** Hears each `do_steps` chain: the skill it came from and whether every step ran. */
    private val onChain: suspend (skill: String?, ok: Boolean) -> Unit = { _, _ -> },
    /** The apps a toolset reaches because the user signed in to them there, by name. */
    private val toolsetApps: (toolset: String) -> List<String> = { emptyList() },
    /** True when the app in front is kept out of logs; its screens are journalled without text. */
    private val hiddenApp: suspend () -> Boolean = { false },
    /**
     * Runs before a phone action that changes the screen, outside the browser: shrinks a
     * full-size browser window so it does not cover the action's target.
     */
    private val beforeScreenAction: suspend () -> Unit = {},
    /**
     * Runs before each call that works the screen ([PhoneTools.drivesScreen]), whichever run makes it:
     * from here on the cursor shows and a touch pauses AURA. Must not throw or block.
     */
    private val onScreenDriven: () -> Unit = {},
    /**
     * A silent full read of the phone's screen (`ScreenSnapshot`) for the screen history, or null
     * when there is no phone. Never moves the som_ids `tap` resolves against.
     */
    private val snapshot: suspend () -> ScreenRead? = { null },
    /** The rendered map ([AppMaps.render]) of the app a name or package names, or null when it has none. */
    private val appMap: suspend (app: String) -> String? = { null },
    /** Milliseconds spent so far moving the on-screen arrow to its targets, for the run log's time table. */
    private val glideTotalMs: () -> Long = { 0 },
    /** Runs when a turn becomes the one that has the phone ([claimPhone]): `PhoneToolSource.startTask`. */
    private val onPhoneClaimed: suspend () -> Unit = {},
) {
    /** The foreground turn that has the phone's screen and AURA's browser, from its first use to its end. */
    private val phoneOwner = AtomicReference<TurnState?>(null)

    /** True while [turn] has the phone. */
    fun hasPhone(turn: TurnState): Boolean = phoneOwner.get() === turn

    private fun phoneFreeFor(turn: TurnState): Boolean = phoneOwner.get().let { it == null || it === turn }

    /** Lets the next turn have the phone. Returns whether [turn] had it. */
    fun releasePhone(turn: TurnState): Boolean = phoneOwner.compareAndSet(turn, null)

    /**
     * True when [turn] may use the screen now.
     * - Contract: one foreground turn at a time. A background turn may look while nobody has the phone,
     *   and never holds it, so it cannot keep the user's own task waiting.
     */
    private suspend fun claimPhone(turn: TurnState): Boolean {
        if (hasPhone(turn)) return true
        if (turn.mode == RunMode.BACKGROUND) return phoneFreeFor(turn)
        if (!phoneOwner.compareAndSet(null, turn)) return false
        onPhoneClaimed()
        return true
    }

    /** Where screen watchers run: apart from any tool call, so a call never waits on one. */
    private val watchScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Starts this turn's [ScreenWatcher]; each new screen goes into its history and the run log. */
    private fun startWatching(turn: TurnState) = turn.watchScreens {
        watchScope.launch {
            ScreenWatcher(
                read = snapshot,
                onScreen = { snap ->
                    val hide = hidden()
                    val entry = turn.screens.passed(snap, hide)
                    entry?.let { journal?.seen(turn.runId, it.id, it.caption, snap.text.takeUnless { hide }, RunJournal.BY_AURA, it.sameAs, snap.frame, snap.layoutKey) }
                    entry != null
                },
                onLimit = { journal?.note(turn.runId, "Stopped recording passed screens at ${ScreenWatcher.MAX_PASSED}") },
            ).run()
        }
    }

    /** Fails closed: unsure means hidden. */
    private suspend fun hidden() = runCatching { hiddenApp() }.getOrDefault(true)

    private val control = NativeToolSource(
        "control",
        listOf(loadToolsetTool(), findToolsTool(), loadToolsTool(), askUserTool(), updatePlanTool()) + screenHistoryTools() +
            doStepsTool(StepRunner({ turn, name, args -> runStep(turn, name, args) }, { findTarget(it) }), { skill, ok -> onChain(skill, ok) }),
    )

    /** Runs [name] as if the model had called it: gate, run log and chat events included. Null when there is no such tool. */
    private suspend fun runStep(turn: TurnState, name: String, args: JsonObject): ToolOutcome? =
        catalog[name]?.let { (spec, source) -> HubTool(spec, source, turn).run(args) }
            // The chain looked, not the model: it is shown the screen once, whole, when the chain ends.
            .also { turn.canDiff = false }

    private val links = ConcurrentHashMap<String, SeenLinks>()

    /** The links chat [threadId] was given so far; outlives a turn and a hand-off to the overlay. */
    fun linksOf(threadId: String): SeenLinks = links.getOrPut(threadId) { SeenLinks() }

    @Volatile
    private var catalog: Map<String, Pair<ToolSpec, ToolSource>> = emptyMap()

    /** Every source of the last [refresh], also one that listed nothing. */
    @Volatile
    private var asked: List<ToolSource> = emptyList()

    /**
     * Re-read every source's tool list.
     * - Contract: call once before a turn. The first source to claim a name keeps it, so a
     *   connector can never shadow a phone or native tool. Sources are asked side by side, so the
     *   turn waits for the slowest one and not for their sum. With no phone tool, the hub's own
     *   screen tools are left out too: there is no screen to go back to.
     */
    suspend fun refresh() {
        val merged = LinkedHashMap<String, Pair<ToolSpec, ToolSource>>()
        val all = listOf(control) + sources()
        coroutineScope {
            all.map { source -> async { source to specsOf(source) } }.awaitAll()
        }.forEach { (source, specs) -> specs.forEach { spec -> merged.putIfAbsent(spec.name, spec to source) } }
        val phone = merged.values.any { (spec) -> spec.origin == ToolOrigin.PHONE }
        asked = all
        catalog = if (phone) merged else merged.filterValues { (spec, source) -> source !== control || spec.toolset != SCREEN }
    }

    private suspend fun specsOf(source: ToolSource): List<ToolSpec> = try {
        source.list()
    } catch (e: Exception) {
        rethrowIfCancelled(e)
        emptyList()
    }

    /**
     * Read the screen on the model's behalf, through the same gate and source as its own call.
     * - Contract: null when the phone has no `read_screen` or the read failed; the model then
     *   looks for itself.
     */
    suspend fun observeScreen(turn: TurnState): String? {
        val (spec, source) = catalog[READ_SCREEN] ?: return null
        // Only what changed when the screen is the same one; the server sends the whole screen
        // when the app changed or most of it did. `ContextAssembler.evictStaleScreens` keeps the
        // full screen a diff is relative to.
        val args = JsonObject(mapOf(CHANGES_ONLY to JsonPrimitive(true)))
        return HubTool(spec, source, turn).gated(args).takeIf { !it.isError }?.text
    }

    /** Every tool, registered so Koog can run any call the model makes. */
    fun registry(turn: TurnState): ToolRegistry = ToolRegistry {
        catalog.values.forEach { (spec, source) -> tool(HubTool(spec, source, turn)) }
    }

    /** Every tool name the model could call. */
    fun names(): Set<String> = catalog.keys

    /**
     * The schemas to send with the next request: only the toolsets this turn has loaded.
     * - Why in load order: loading a toolset then appends to the tools field, so the provider's
     *   cached prefix (system prompt plus the tools already sent) still matches.
     */
    fun visible(turn: TurnState): List<ToolDescriptor> {
        val specs = catalog.values.map { it.first }
        return turn.loadOrder().flatMap { entry ->
            val name = entry.substringAfter(':')
            if (entry.startsWith("set:")) specs.filter { it.toolset == name } else listOfNotNull(catalog[name]?.first)
        }.distinctBy { it.name }.map { it.descriptor }
    }

    /** True when none of these calls can change anything, so running one twice does no harm. */
    fun onlyReads(names: List<String>): Boolean = names.all { catalog[it]?.first?.risk == ToolRisk.READ && it != StepRunner.NAME }

    /** True for a tool that brings information from off the screen: the web, a connector, files. */
    fun bringsNews(name: String): Boolean =
        catalog[name]?.first?.let { it.resultOrigin != null && it.toolset != SCREEN } == true && name !in ContextAssembler.SCREEN_CHANGING

    /**
     * True when every call in a reply may run at once: reads that do not touch the screen and
     * neither ask the user nor change what the turn has loaded. Screen work stays in order.
     */
    fun parallelSafe(names: List<String>): Boolean = names.size > 1 && names.all { name ->
        val spec = catalog[name]?.first ?: return@all false
        spec.risk == ToolRisk.READ && spec.toolset != SCREEN && name !in SEQUENTIAL
    }

    /** One line per unloaded toolset, for the system prompt. Stable while the tool set is. */
    fun toolsetMenu(): String = Abilities.menu(groups().filter { it.id != CORE })

    /** What the agent can do, for the voice in a call: the same tools and services in everyday order. */
    fun abilities(): String = Abilities.forVoice(groups())

    /** The catalog by toolset, with what is known about each; a connector that listed nothing is kept. */
    private fun groups(): List<Abilities.Group> {
        val own = control.tools().toSet()
        val listed = catalog.values.map { it.first }.groupBy { it.toolset }
        val silent = asked.filter { it.trouble != null && it.id !in listed }.associate { it.id to emptyList<ToolSpec>() }
        return (listed + silent).map { (id, specs) ->
            val source = asked.firstOrNull { it.id == id }
            Abilities.Group(id, source?.label ?: id, specs, toolsetApps(id), source?.trouble, internal = own)
        }
    }

    private fun toolsetNames(): List<String> = catalog.values.map { it.first.toolset }.distinct().filter { it != CORE }

    private fun loadToolsetTool() = NativeTool(
        ToolSpec(
            descriptor = ToolDescriptor(
                name = "load_toolset",
                description = "Load a group of tools listed under <toolsets> so you can call them.",
                requiredParameters = listOf(
                    ToolParameterDescriptor("name", "The toolset's name, exactly as listed.", ToolParameterType.String),
                ),
                optionalParameters = emptyList(),
            ),
            risk = ToolRisk.READ,
            origin = ToolOrigin.NATIVE,
            toolset = CORE,
            resultOrigin = null,
        ),
    ) { args, turn ->
        val name = args["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
        if (name !in toolsetNames()) {
            return@NativeTool SourceResult("No toolset named '$name'. Available: ${toolsetNames().joinToString()}", isError = true)
        }
        val members = catalog.values.map { it.first }.filter { it.toolset == name }
        if (members.size > BIG_TOOLSET) {
            return@NativeTool SourceResult("$name has ${members.size} tools, too many to load at once. Use find_tools, then load_tools with the ones you need.", isError = true)
        }
        turn.load(name)
        val tools = members.joinToString(", ") { it.name }
        val guide = if (name == SCREEN) "\n\n" + SystemPrompt.SCREEN_GUIDE else ""
        SourceResult("Loaded $name: $tools.$guide")
    }

    private fun findToolsTool() = NativeTool(
        ToolSpec(
            descriptor = ToolDescriptor(
                name = FIND_TOOLS,
                description = FIND_TOOLS_DESCRIPTION,
                requiredParameters = listOf(ToolParameterDescriptor("query", "What the tool should do, in a few words.", ToolParameterType.String)),
                optionalParameters = emptyList(),
            ),
            risk = ToolRisk.READ,
            origin = ToolOrigin.NATIVE,
            toolset = CORE,
            resultOrigin = null,
        ),
    ) { args, turn ->
        val query = args["query"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val specs = catalog.values.map { it.first }
        val hits = ToolSearch.rank(query, specs.filterNot { it.name in FINDERS }).map { it.spec }
        // Named an app the user signed in to: that service's own search and run tools are the way in.
        val gateways = specs.filter { it.origin == ToolOrigin.CONNECTOR }.groupBy { it.toolset }
            .filterKeys { ToolSearch.names(query, toolsetApps(it)) }.values.flatMap(::gatewayOf)
        val ready = hits.filter { isLoaded(turn, it) }
        val load = (gateways + hits.filter { it.toolset != SCREEN && it !in ready }).distinct().take(maxOf(MAX_FOUND, gateways.size))
        load.forEach { turn.loadTool(it.name) }
        SourceResult(
            listOfNotNull(
                section("Already callable:", ready),
                section("Loaded, callable now:", load),
                section("For working an app's screen, load_toolset(\"$SCREEN\"):", hits.filter { it.toolset == SCREEN && it !in ready }),
                "No tool matches these words.".takeIf { ready.isEmpty() && load.isEmpty() && hits.isEmpty() },
                "All groups:\n${toolsetMenu()}".takeIf { load.isEmpty() },
            ).joinToString("\n"),
        )
    }

    private fun isLoaded(turn: TurnState, spec: ToolSpec) = spec.toolset in turn.loaded() || "tool:${spec.name}" in turn.loadOrder()

    private fun section(title: String, specs: List<ToolSpec>): String? = specs.takeIf { it.isNotEmpty() }
        ?.joinToString("\n", prefix = "$title\n") { "${it.name}: ${ToolSearch.hint(it.descriptor.description)}" }

    /** The tools a service's other actions are found and run with, or all of a small service that has none. */
    private fun gatewayOf(specs: List<ToolSpec>): List<ToolSpec> = specs
        .filter { ConnectorRisk.isCatalog(it.serverName) || ConnectorRisk.isMeta(it.serverName) }
        .ifEmpty { specs.takeIf { it.size <= MAX_FOUND }.orEmpty() }

    private fun loadToolsTool() = NativeTool(
        ToolSpec(
            descriptor = ToolDescriptor(
                name = "load_tools",
                description = LOAD_TOOLS_DESCRIPTION,
                requiredParameters = listOf(
                    ToolParameterDescriptor("names", "Tool names exactly as find_tools listed them.", ToolParameterType.List(itemsType = ToolParameterType.String)),
                ),
                optionalParameters = emptyList(),
            ),
            risk = ToolRisk.READ,
            origin = ToolOrigin.NATIVE,
            toolset = CORE,
            resultOrigin = null,
        ),
    ) { args, turn ->
        val names = runCatching { args["names"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull } }.getOrNull().orEmpty()
        val (known, unknown) = names.distinct().partition { it in catalog }
        if (known.size > MAX_LOAD_TOOLS) return@NativeTool SourceResult("Load at most $MAX_LOAD_TOOLS tools at a time.", isError = true)
        // Screen tools only work together, with the guide and the read after each action.
        val (screen, single) = known.partition { catalog[it]?.first?.toolset == SCREEN }
        val guide = if (screen.isNotEmpty() && turn.load(SCREEN)) "\n\n" + SystemPrompt.SCREEN_GUIDE else ""
        single.forEach(turn::loadTool)
        val note = if (unknown.isEmpty()) "" else " Not found: ${unknown.joinToString()}."
        SourceResult(if (known.isEmpty()) "Nothing loaded.$note" else "Loaded: ${known.joinToString()}.$note$guide", isError = known.isEmpty())
    }

    private fun askUserTool() = NativeTool(
        ToolSpec(
            descriptor = ToolDescriptor(
                name = "ask_user",
                description = "Ask the user one question and wait. Use it for a missing detail you cannot " +
                    "safely infer, or to confirm a step that commits them. Never ask what you can read yourself.",
                requiredParameters = listOf(
                    ToolParameterDescriptor("question", "The question, in the user's language.", ToolParameterType.String),
                ),
                optionalParameters = listOf(
                    ToolParameterDescriptor(
                        "options",
                        "Two to four short answers to offer.",
                        ToolParameterType.List(itemsType = ToolParameterType.String),
                    ),
                ),
            ),
            risk = ToolRisk.READ,
            origin = ToolOrigin.NATIVE,
            toolset = CORE,
            resultOrigin = null,
        ),
    ) { args, turn ->
        val question = args["question"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val options = runCatching { args["options"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull } }
            .getOrNull().orEmpty().take(MAX_OPTIONS)
        journal?.ask(turn.runId, question)
        when (val answer = broker.ask(turn, question, options)) {
            null -> SourceResult("The user did not answer. Do not take the step you asked about.", isError = true)
            else -> {
                turn.heard(answer, question)
                SourceResult("The user answered: $answer")
            }
        }
    }

    /** `screens`, `screen`, `screen_diff`: the task's screen history, see [ScreenHistory]. */
    private fun screenHistoryTools(): List<NativeTool> {
        fun spec(name: String, description: String, params: List<ToolParameterDescriptor>, optional: List<ToolParameterDescriptor> = emptyList()) = ToolSpec(
            descriptor = ToolDescriptor(name, description, requiredParameters = params, optionalParameters = optional),
            risk = ToolRisk.READ,
            origin = ToolOrigin.NATIVE,
            toolset = SCREEN,
            resultOrigin = Origin.SCREEN,
        )
        fun arg(args: JsonObject, name: String) = args[name]?.jsonPrimitive?.contentOrNull.orEmpty()
        return listOf(
            NativeTool(
                spec(
                    "screens",
                    "Search the screens of this chat before going back to a screen to read it again. With no query: this task's screens, oldest first, one line each with your note on it. \"S5 = S2\" means S5 looked exactly like S2 (you came back to it); \"passed, not read\" marks one AURA recorded that you were not shown. With a query: the matching lines of every screen in this chat, words or your notes, as \"S9: <line>\"; \"(earlier task)\" marks a screen from before this request.",
                    emptyList(),
                    listOf(ToolParameterDescriptor("query", "A word or phrase to find in screen text, captions and notes, any case.", ToolParameterType.String)),
                ),
            ) { args, turn -> SourceResult(turn.screens.log(arg(args, "query"))) },
            NativeTool(
                spec("screen", "Show an earlier screen in full, as it was. A record only: its som_ids are not tappable; to act, read the screen.", listOf(ToolParameterDescriptor("id", "Its id from screens, e.g. S3.", ToolParameterType.String))),
            ) { args, turn ->
                turn.screens.show(arg(args, "id"))?.let { SourceResult(it) } ?: SourceResult("No screen ${arg(args, "id")}. Call screens to list them.", isError = true)
            },
            NativeTool(
                spec(
                    "screen_diff",
                    "What changed between two earlier screens: lines only in the first as -, only in the second as +.",
                    listOf(
                        ToolParameterDescriptor("from", "The earlier screen's id.", ToolParameterType.String),
                        ToolParameterDescriptor("to", "The later screen's id.", ToolParameterType.String),
                    ),
                ),
            ) { args, turn ->
                turn.screens.diff(arg(args, "from"), arg(args, "to"))?.let { SourceResult(it) }
                    ?: SourceResult("Unknown screen id. Call screens to list them.", isError = true)
            },
            // Made from screens, so its result is fenced and taints the turn like a screen read.
            NativeTool(
                spec(
                    APP_MAP,
                    "The map of an app from earlier runs: its screens, their controls and where a tap leads. A hint to plan the path, not the live screen: every tap still targets a label found in a fresh read.",
                    listOf(ToolParameterDescriptor("app", "The app's name or package, e.g. Instagram.", ToolParameterType.String)),
                ),
            ) { args, _ ->
                val app = arg(args, "app").trim()
                SourceResult(runCatching { appMap(app) }.getOrNull() ?: "No map for $app yet.")
            },
        )
    }

    private fun updatePlanTool() = NativeTool(
        ToolSpec(
            descriptor = ToolDescriptor(
                name = "update_plan",
                description = "Show the user your plan for a task with several steps, and update it as steps finish.",
                requiredParameters = listOf(
                    ToolParameterDescriptor(
                        "steps",
                        "Every step in order, each a short action.",
                        ToolParameterType.List(itemsType = ToolParameterType.String),
                    ),
                    ToolParameterDescriptor("done", "How many steps, from the first, really happened the way they are written.", ToolParameterType.Integer),
                ),
                optionalParameters = emptyList(),
            ),
            risk = ToolRisk.READ,
            origin = ToolOrigin.NATIVE,
            toolset = CORE,
            resultOrigin = null,
        ),
    ) { args, turn ->
        val steps = runCatching { args["steps"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull } }.getOrNull().orEmpty()
        val done = (args["done"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0).coerceIn(0, steps.size)
        turn.emit(AgentEvent.PlanUpdated(steps, done))
        val failed = turn.ledger.plan(steps, done)
        val state = if (done >= steps.size) "Plan complete." else "Plan saved. Next: ${steps[done]}"
        SourceResult(if (failed == 0) state else "$state\n${unproven(failed)}")
    }

    /** The Koog tool that wraps one [ToolSpec]. See the file header for its contract. */
    @OptIn(InternalAgentsApi::class)
    private inner class HubTool(
        private val spec: ToolSpec,
        private val source: ToolSource,
        private val turn: TurnState,
    ) : Tool<JSONObject, ToolOutcome>(
        argsType = typeToken<JSONObject>(),
        resultType = typeToken<ToolOutcome>(),
        descriptor = spec.descriptor,
        metadata = emptyMap(),
    ) {
        /** What this call pressed. One [HubTool] runs one call: reads may run side by side ([parallelSafe]). */
        private var shot: StepShot? = null

        /** Where this call spent its time, in ms by part (see `StepRecord.timing`). */
        private val timing = HashMap<String, Long>()

        override suspend fun execute(args: JSONObject): ToolOutcome = HubTool(spec, source, turn).run(args.toKotlinxJsonObject())

        suspend fun run(json: JsonObject): ToolOutcome {
            val callId = UUID.randomUUID().toString()
            val started = System.nanoTime()
            turn.emit(AgentEvent.ToolStarted(callId, spec.name, SecretPatterns.redact(json.toString()).take(PREVIEW_CHARS), ToolFace.of(spec.name, json)))
            val outcome = gated(json)
            if (outcome.isError) turn.ledger.failure()
            val tookMs = (System.nanoTime() - started) / 1_000_000
            journal?.tool(turn.runId, spec.name, json.toString(), outcome.text, !outcome.isError, tookMs, shot, timing.toMap())
            turn.emit(
                AgentEvent.ToolFinished(
                    callId = callId,
                    tool = spec.name,
                    ok = !outcome.isError,
                    resultPreview = SecretPatterns.redact(outcome.text).take(PREVIEW_CHARS),
                    durationMs = (System.nanoTime() - started) / 1_000_000,
                ),
            )
            return outcome
        }

        /**
         * The gate, then the source. The agent's notes on a phone call ([NOTE_PARAMS]) are taken off
         * first, so they never reach the phone server or make a repeated failing call look new.
         * `seen` goes on the newest screen; `effect` is one of the two readers in [effectOf]. `run`
         * still journals [raw], notes included.
         */
        suspend fun gated(raw: JsonObject): ToolOutcome {
            (raw[ToolArguments.UNREADABLE] as? JsonPrimitive)?.let {
                turn.blockedCalls.incrementAndGet()
                return ToolOutcome("The arguments of this call could not be read as a JSON object, so nothing ran. Make the call again with valid JSON. They began: ${it.content}", isError = true)
            }
            val args = argsFor(raw)
            if (spec.origin == ToolOrigin.PHONE) {
                (raw[PhoneTools.SEEN_PARAM] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty)
                    ?.let { turn.screens.annotate(it.take(MAX_NOTE_CHARS)) }
            }
            val wantsScreen = wantsScreen(args)
            val handOff = turn.handsOffScreen && wantsScreen
            val needsPhone = wantsScreen || spec.name in ContextAssembler.SCREEN_CHANGING || spec.name.startsWith(BROWSER_PREFIX)
            // A hand-off only checks: the overlay's turn is the one that takes the phone.
            if (needsPhone && !(if (handOff) phoneFreeFor(turn) else claimPhone(turn))) {
                journal?.note(turn.runId, "Another task has the phone; refused ${spec.name}", ok = false)
                return ToolOutcome(PHONE_BUSY, isError = true)
            }
            if (handOff) {
                turn.handedOff = true
                return ToolOutcome("Handing this task to the overlay.")
            }
            val traceLabel = (args["som_id"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull()?.let(elementLabel)
            val argsText = args.toString()
            if (turn.failuresOf(callKey(args)) >= BLOCK_AFTER_FAILURES) {
                turn.blockedCalls.incrementAndGet()
                journal?.note(turn.runId, "Blocked a repeated call to ${spec.name}", argsText, ok = false)
                return ToolOutcome(
                    "This exact call has failed $BLOCK_AFTER_FAILURES times. Stop repeating it: try something " +
                        "different or tell the user.",
                    isError = true,
                )
            }
            val gateStarted = System.nanoTime()
            val limits = settings()
            val request = requestFor(args, argsText, limits)
            Approvals.refusal(request, turn.mode, limits)?.let { return refused(request, it) }
            if (!linkAllowed(args)) return refused(request, madeUpLink(spec.name == OPEN_DEEPLINK && pinnedPackage(args, packageFor) == null, canSearch = WEB_SEARCH in catalog, canLaunch = LAUNCH_APP in catalog && turn.mode != RunMode.BACKGROUND)).also { turn.noteFailure(callKey(args)) }
            turn.seenLinks.call(argsText)
            // Bypass needs no answer, except to keep a send away from a blocked person, and to hold a
            // background run to reading.
            val needsAnswer = limits.mode != ApprovalMode.BYPASS || limits.deniedContacts.isNotEmpty() || turn.mode == RunMode.BACKGROUND
            val judged = if (needsAnswer) effectOf(raw, args) else null
            if (judged?.missing == true) return refused(request, NOT_ON_SCREEN).also { turn.noteFailure(callKey(args)) }
            val verdict = Approvals.decide(judged, request, turn.mode, limits, turn.sendAll)
            timing[TIME_GATE] = msSince(gateStarted) - (timing[TIME_CHECK] ?: 0)
            if (verdict is Verdict.Deny) return refused(request, verdict.modelMessage)
            // A connector declares its reads or the checker recognises them; both leave everything as it was.
            val onlyRead = request.risk == ToolRisk.READ ||
                (spec.origin == ToolOrigin.CONNECTOR && judged?.confirmed == true && judged.effect == Effect.NONE)
            if (!onlyRead) turn.changed = true
            if (verdict is Verdict.Ask && judged != null) {
                askFirst(judged, verdict, raw, argsText)?.let { return it }
            }
            if (limits.mode != ApprovalMode.BYPASS) askToType(args)?.let { return it }
            val outcome = dispatch(args)
            // What was typed has gone out; the next card must not show it again.
            if (!outcome.isError && judged != null && judged.effect != Effect.NONE) turn.lastTyped = null
            if (!outcome.isError) {
                if (spec.origin == ToolOrigin.PHONE && spec.risk != ToolRisk.READ) turn.trace += Step.of(spec.name, args, traceLabel)
                if (spec.name == SKILL_VIEW) turn.skillUsed = args["name"]?.jsonPrimitive?.contentOrNull
                // The call only, never its result: a result can carry screen text, and the ledger
                // reaches the model in an app-voiced message.
                if (!onlyRead) {
                    turn.ledger.action("${spec.name} ${argsText.take(MAX_LEDGER_ARGS)} -> ok")
                    turn.forgetFailures()
                }
                // A background turn does not hold the phone, so another turn's look can come between its own.
                if (spec.name == READ_SCREEN) turn.canDiff = "query" !in args && hasPhone(turn)
            }
            return outcome
        }

        /**
         * What the source is sent: the agent's notes taken off a phone call, and `changes_only` taken
         * off a look the model could not read as changes ([TurnState.canDiff]).
         */
        private fun argsFor(raw: JsonObject): JsonObject = when {
            spec.origin != ToolOrigin.PHONE -> raw
            spec.name == READ_SCREEN && !turn.canDiff -> JsonObject(raw - NOTE_PARAMS - CHANGES_ONLY)
            else -> JsonObject(raw - NOTE_PARAMS)
        }

        private fun wantsScreen(args: JsonObject): Boolean = when (spec.name) {
            LOAD_TOOLSET -> (args["name"] as? JsonPrimitive)?.contentOrNull == SCREEN
            LOAD_TOOLS -> (args["names"] as? JsonArray).orEmpty().any { catalog[(it as? JsonPrimitive)?.contentOrNull]?.first?.toolset == SCREEN }
            else -> spec.toolset == SCREEN
        }

        private suspend fun requestFor(args: JsonObject, argsText: String, limits: SafetySettings): ToolCallRequest {
            val risk = spec.risk
            val press = spec.origin == ToolOrigin.PHONE && pressesOf(args) is Presses.Built.Check
            return ToolCallRequest(
                spec.name, risk, spec.origin, argsText,
                web = spec.resultOrigin == Origin.WEB,
                appLabel = if (risk != ToolRisk.READ && limits.deniedApps.isNotEmpty()) runCatching { appLabel() }.getOrNull() else null,
                screenTitle = if (press) turn.screens.latestCaption() else null,
                typed = turn.lastTyped.takeIf { press },
            )
        }

        private fun refused(request: ToolCallRequest, why: String): ToolOutcome {
            journal?.note(turn.runId, "Refused ${spec.name}", "told the model: $why\narguments: ${request.argsText}", ok = false)
            return ToolOutcome(why, isError = true)
        }

        /**
         * Puts the card in front of the user. Null when the step may run; otherwise what the model is
         * told instead.
         * - In AUTO, a step the user's own messages asked for runs with no card. A press is held
         *   against what the phone shows ([shownFor]), because `about` is only the agent's claim.
         * - A typed answer that is neither yes nor no goes back to the model as a change. It is an
         *   error result, so a `do_steps` chain stops there.
         */
        private suspend fun askFirst(judged: Judged, verdict: Verdict.Ask, raw: JsonObject, argsText: String): ToolOutcome? {
            val about = (raw[PhoneTools.ABOUT_PARAM] as? JsonPrimitive)?.contentOrNull
            val card = when (spec.origin) {
                ToolOrigin.CONNECTOR -> ApprovalCard.forConnector(judged, spec.toolset, connectorActions(raw), argsText)
                ToolOrigin.NATIVE -> ApprovalCard.forOwnTool(judged, spec.name, argsText)
                ToolOrigin.PHONE -> ApprovalCard.forPress(judged, judged.app, about, (raw["reply_text"] as? JsonPrimitive)?.contentOrNull ?: turn.lastTyped)
            }
            if (verdict.unlessAsked) {
                val started = System.nanoTime()
                val shown = if (spec.origin == ToolOrigin.PHONE) shownFor(raw) else null
                val blind = spec.origin == ToolOrigin.PHONE && shown == null
                val asked = !blind && effects?.wasAsked(turn.userMessages, card.facts, shown) == true
                timing[TIME_CHECK] = (timing[TIME_CHECK] ?: 0) + msSince(started)
                journal?.note(turn.runId, if (asked) "You asked for this step, so no card" else "Not clearly something you asked for", card.text)
                if (asked) return null
            }
            return put(card) { turn.sendAll = true }
        }

        /** What the phone shows where this press lands, top first, or null when nothing is known about it. */
        private fun shownFor(args: JsonObject): String? = when {
            spec.name == NOTIFICATION_ACTION -> turn.notifications[(args["key"] as? JsonPrimitive)?.contentOrNull]
            spec.name.startsWith(BROWSER_PREFIX) -> turn.pages[sessionOf(args)]?.let { page ->
                listOf("url", "title", "text").mapNotNull { (page[it] as? JsonPrimitive)?.contentOrNull }.joinToString("\n")
            }
            else -> controls().orEmpty().sortedWith(compareBy({ it.bounds.y1 }, { it.bounds.x1 })).joinToString("\n") { it.line }
        }?.takeIf(String::isNotBlank)

        /**
         * Asks before private text goes into a website, which can read it before anything is submitted.
         * Null when the call may run.
         * - Every browser action with a value counts, `select` too: the value is handed to the page.
         * - Contract: no card for words the user gave, for a site they allowed, or when
         *   [EffectCheck.mayBePrivate] clearly says no.
         */
        private suspend fun askToType(args: JsonObject): ToolOutcome? {
            fun arg(name: String) = (args[name] as? JsonPrimitive)?.contentOrNull
            val page = turn.pages[sessionOf(args)]
            val host = (page?.get("url") as? JsonPrimitive)?.contentOrNull?.substringAfter("://")?.substringBefore('/')?.takeIf(String::isNotBlank)
            // What a paste puts in is known only on the phone, so it cannot be judged here.
            if (spec.name == EDIT_TEXT && arg("action")?.trim()?.lowercase() == "paste" && runCatching { browserInFront() }.getOrDefault(true)) {
                return ToolOutcome(NO_PASTE_IN_BROWSER, isError = true)
            }
            val (site, text) = when {
                spec.name == BROWSER_ACT && BrowserAction.parse(arg("action"))?.needsValue == true ->
                    (host ?: UNKNOWN_SITE) to arg("value")
                spec.name in TYPING && runCatching { browserInFront() }.getOrDefault(true) ->
                    (runCatching { appLabel() }.getOrNull() ?: UNKNOWN_SITE) to (arg("text") ?: arg("value"))
                else -> return null
            }
            if (text.isNullOrBlank() || site in turn.typingAllowed || turn.userSaid(text)) return null
            val started = System.nanoTime()
            val private = effects?.mayBePrivate(turn.userMessages, site, text) != false
            timing[TIME_CHECK] = (timing[TIME_CHECK] ?: 0) + msSince(started)
            if (!private) return null
            val siteKnown = spec.name == BROWSER_ACT && host != null
            return put(ApprovalCard.forTyping(site, text, siteKnown)) { turn.typingAllowed += site }
        }

        /** Shows [card] and waits. Null when the user said yes; [onAll] runs when they said yes to all. */
        private suspend fun put(card: ApprovalCard, onAll: () -> Unit): ToolOutcome? {
            journal?.ask(turn.runId, card.text)
            val asked = System.nanoTime()
            val answer = broker.ask(turn, card.text, card.options, confirm = true, canChange = true, needsTap = card.needsTap)
            timing[TIME_WAIT_USER] = msSince(asked)
            // Null is silence (timeout, cancel), not a no: the model must not take it as a decline.
            val read = answer?.let(card::read)
            val yes = read == ApprovalCard.Answer.Yes || read == ApprovalCard.Answer.YesToAll
            journal?.note(turn.runId, if (answer == null) "You did not answer within 2 minutes" else "You answered: $answer", ok = yes)
            return when (read) {
                ApprovalCard.Answer.Yes -> null
                ApprovalCard.Answer.YesToAll -> null.also { onAll() }
                ApprovalCard.Answer.No -> ToolOutcome(Approvals.DECLINED, isError = true)
                is ApprovalCard.Answer.Change -> {
                    turn.heard(read.text)
                    ToolOutcome(CHANGE_REQUESTED.replace("{text}", read.text), isError = true)
                }
                null -> ToolOutcome(Approvals.NO_ANSWER, isError = true)
            }
        }

        /** The actions a connector call runs: the tool itself, or the slugs inside a call that runs others. */
        private fun connectorActions(args: JsonObject): List<String> =
            if (ConnectorRisk.isMeta(spec.serverName)) ConnectorRisk.slugs(args) else listOf(spec.serverName)

        /** False when this call opens a web page at an address nobody gave AURA ([SeenLinks]). */
        private fun linkAllowed(args: JsonObject): Boolean {
            fun arg(name: String) = (args[name] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty)
            val url = when (spec.name) {
                in OPENS_PAGES -> arg("url")
                OPEN_DEEPLINK -> arg("uri")?.takeIf { uri -> runCatching { opensWeb(uri, pinnedPackage(args, packageFor)) }.getOrDefault(true) }
                else -> null
            }
            return url == null || turn.seenLinks.allows(url)
        }

        /**
         * What this call does to the outside world: the stricter of what the agent says (`effect` in
         * [raw]) and what [effects] says. Null when it cannot commit anything.
         * - Contract: writes what both said, and how long the check took, to the run log.
         */
        private suspend fun effectOf(raw: JsonObject, args: JsonObject): Judged? {
            if (spec.risk == ToolRisk.READ) return null
            val presses = when (val built = pressesOf(args)) {
                Presses.Built.Harmless -> return null
                // AURA's own tools (a schedule, a watch): the code knows what they do.
                null -> return if (spec.risk == ToolRisk.COMMIT) Judged(Effect.CHANGE, confirmed = true, line = spec.name) else null
                Presses.Built.Unknown -> return Judged(Effect.NONE, confirmed = false, line = spec.name, missing = true)
                is Presses.Built.Check -> built.presses
            }
            // A connector has no agent's word; its server's own word takes that place.
            val said = if (spec.declaresWrite) Effect.CHANGE else Effect.of((raw[PhoneTools.EFFECT_PARAM] as? JsonPrimitive)?.contentOrNull)
            val started = System.nanoTime()
            // Every press is checked, so the log and the answer cover all of them; none at all is no answer.
            val checked = presses.map { effects?.effect(it) }
            timing[TIME_CHECK] = msSince(started)
            val judged = Judged(
                effect = (checked.filterNotNull() + (said ?: Effect.NONE)).max(),
                confirmed = checked.isNotEmpty() && null !in checked,
                line = presses.joinToString(" + ") { it.pressed }.ifEmpty { spec.name },
                app = presses.firstOrNull()?.app?.takeIf { it != UNKNOWN_APP }
                    ?.let { if ("://" in it) it.substringAfter("://").substringBefore('/') else it },
            )
            journal?.note(
                turn.runId,
                "Press check: ${judged.effect.name.lowercase()}" + if (judged.confirmed) "" else ", not confirmed",
                "line: ${judged.line}\n${if (spec.origin == ToolOrigin.CONNECTOR) "server" else "agent"}: ${said?.name?.lowercase() ?: "nothing"}\n" +
                    "checker: ${checked.joinToString { it?.name?.lowercase() ?: "no answer" }}\ntook: ${timing[TIME_CHECK]} ms",
            )
            return judged
        }

        /** This call as [Presses], or null when it is one of AURA's own tools. */
        private suspend fun pressesOf(args: JsonObject): Presses.Built? = when {
            spec.origin == ToolOrigin.CONNECTOR -> {
                Presses.onConnector(spec.toolset, connectorActions(args), args)
            }
            spec.origin == ToolOrigin.NATIVE -> null
            spec.name !in Presses.CHECKED -> Presses.Built.Harmless
            spec.name == NOTIFICATION_ACTION -> Presses.onNotification(args)
            spec.name.startsWith(BROWSER_PREFIX) -> Presses.onPage(spec.name, args, turn.pages[sessionOf(args)])
            else -> controls()?.let { seen ->
                Presses.onScreen(
                    spec.name, args, seen,
                    app = runCatching { appLabel() }.getOrNull() ?: UNKNOWN_APP,
                    place = runCatching { screenPlace() }.getOrNull(),
                )
            } ?: Presses.Built.Check(emptyList())
        }

        /**
         * Keeps the page a browser call returned, on its own or under `page` (a tab switch), as the
         * one the next press is judged on. A call that may have changed the page without showing it
         * (a closed tab, a failed click) leaves none, so the agent has to read it again first.
         */
        private fun keepPage(args: JsonObject, result: SourceResult) {
            val body = runCatching { json.parseToJsonElement(result.text) as JsonObject }.getOrNull()
            val page = listOf(body, body?.get("page") as? JsonObject).firstOrNull { it != null && "elements" in it && "generation" in it }
            if (page != null) turn.pages[sessionOf(args)] = page else if (spec.risk != ToolRisk.READ) turn.pages.remove(sessionOf(args))
        }

        /**
         * [args] naming the page they were judged on, for the server to refuse them when the browser
         * has moved on since.
         */
        private fun onKnownPage(args: JsonObject): JsonObject {
            if (spec.name !in Presses.TOOLS || !spec.name.startsWith(BROWSER_PREFIX) || "generation" in args) return args
            val generation = turn.pages[sessionOf(args)]?.get("generation") ?: return args
            return JsonObject(args + ("generation" to generation))
        }

        private fun sessionOf(args: JsonObject): String = BrowserSessionMode.parse((args["session"] as? JsonPrimitive)?.contentOrNull).name

        /**
         * Splits a source call's [callMs] into `glide` (the cursor's lead, [glideMs]), `settle` (the
         * `settle_ms` the phone server writes into an action's result) and `action` (the rest).
         * ponytail: [glideTotalMs] is process-wide, so a background turn
         * acting at the same moment would mix in; pass the glide back per call if that shows up.
         */
        private fun noteCallTime(callMs: Long, glideMs: Long, resultText: String) {
            val settleMs = SETTLE_MS.find(resultText)?.groupValues?.get(1)?.toLongOrNull() ?: 0
            if (glideMs > 0) timing[TIME_GLIDE] = glideMs
            if (settleMs > 0) timing[TIME_SETTLE] = settleMs
            timing[TIME_ACTION] = (callMs - glideMs - settleMs).coerceAtLeast(0)
        }

        private suspend fun dispatch(args: JsonObject): ToolOutcome {
            if (spec.origin == ToolOrigin.PHONE) startWatching(turn)
            if (PhoneTools.drivesScreen(spec.name)) onScreenDriven()
            if (spec.origin == ToolOrigin.PHONE && spec.risk != ToolRisk.READ && !spec.name.startsWith(BROWSER_PREFIX)) {
                beforeScreenAction()
            }
            val glideBefore = glideTotalMs()
            val called = System.nanoTime()
            val result = try {
                source.call(spec.name, onKnownPage(args), turn)
            } catch (e: Exception) {
                rethrowIfCancelled(e)
                SourceResult("${spec.name} failed: ${e.message ?: e::class.simpleName}", isError = true)
            }.let { if (it.isError && PhoneTools.ACCESS_OFF_ERROR in it.text) SourceResult(PhoneTools.ACCESS_OFF_MESSAGE, isError = true) else it }
            noteCallTime(msSince(called), glideTotalMs() - glideBefore, result.text)
            spec.resultOrigin?.let(turn.taint::mark)
            if (!result.isError) turn.seenLinks.result(spec.name, args.toString(), result.text)
            result.imagePng?.let(turn::stashImage)
            shot = result.shot
            if (!result.isError && turn.mode == RunMode.FOREGROUND) {
                ChatCard.fromToolResult(spec.name, result.text)?.let { turn.emit(AgentEvent.Card(it)) }
            }
            if (!result.isError && spec.risk != ToolRisk.READ && spec.origin == ToolOrigin.PHONE) turn.noteAction()
            if (spec.name.startsWith(BROWSER_PREFIX)) keepPage(args, result)
            if (spec.name == READ_NOTIFICATIONS && !result.isError) turn.notifications = notificationsIn(result.text)
            val repeat = if (result.isError) turn.noteFailure(callKey(args)) else 0
            val hint = if (repeat >= WARN_AFTER_FAILURES) "\nThis exact call has now failed $repeat times. Do not repeat it." else ""
            // Each look gets an id in the task's screen history, so the model can come back to it.
            if (!result.isError && spec.name == EDIT_TEXT) {
                // The whole field, not the piece put in: the card of the next press shows what will be sent.
                runCatching { Json.parseToJsonElement(result.text.lineSequence().first()).jsonObject["field_text"]?.jsonPrimitive?.contentOrNull }
                    .getOrNull()?.let { turn.lastTyped = it }
            } else if (!result.isError && spec.name in TYPING) {
                (args["text"] ?: args["value"])?.jsonPrimitive?.contentOrNull?.let { turn.lastTyped = it }
            }
            // These open an app with the text already filled in, so its Send is the next press.
            if (!result.isError && spec.name == SYSTEM_INTENT) turn.lastTyped = ApprovalCard.values(JsonObject(args - "action").toString()).joinToString(" · ")
            if (!result.isError && spec.name == OPEN_DEEPLINK) turn.lastTyped = (args["uri"] as? JsonPrimitive)?.contentOrNull?.takeIf { '?' in it }?.let(::decode)
            val recorded = if (!result.isError && spec.name in ContextAssembler.SCREEN_TOOLS) {
                // A browser tool's result is a web page, not the phone's screen: no snapshot with it.
                val snap = if (spec.name in PHONE_LOOKS) runCatching { snapshot() }.getOrNull() else null
                val hide = hidden()
                turn.screens.record(result.text, snap, hide)?.also { r ->
                    journal?.seen(turn.runId, r.id, r.entry.caption, (snap?.text ?: result.text).takeUnless { hide }, sameAs = r.entry.sameAs, frame = snap?.frame, layoutKey = snap?.layoutKey)
                }
            } else {
                null
            }
            val screenId = recorded?.id
            val text = (screenId?.let { "[$it] " }.orEmpty()) + ContextAssembler.wholeText(ContextAssembler.clamp(result.text, MAX_RESULT_CHARS)) + hint
            val body = spec.resultOrigin?.takeIf { !result.isError }?.let { Fence.wrap(it, text) } ?: text
            return ToolOutcome(body, result.isError)
        }

        private fun callKey(args: JsonObject): String = spec.name + args.toString()

        override fun decodeResult(rawResult: JSONElement, serializer: JSONSerializer): ToolOutcome =
            json.decodeFromJsonElement(ToolOutcome.serializer(), rawResult.toKotlinxJsonElement())

        override fun encodeResult(result: ToolOutcome, serializer: JSONSerializer): JSONElement =
            json.encodeToJsonElement(ToolOutcome.serializer(), result).toKoogJSONElement()

        override fun encodeResultToString(result: ToolOutcome, serializer: JSONSerializer): String =
            if (result.isError) "Error: ${result.text}" else result.text
    }

    companion object {
        /** AURA's question is context for a short answer, so its start is enough. */
        internal const val MAX_QUESTION = 300

        /** Always loaded. */
        const val CORE = "core"

        /** `StepRecord.timing` keys. Change together: `benchmark/agenttest/agenttest.py`. */
        private const val BROWSER_PREFIX = "browser_"

        const val TIME_GATE = "gate"
        const val TIME_CHECK = "check"
        const val TIME_WAIT_USER = "wait_user"
        const val TIME_GLIDE = "glide"
        const val TIME_SETTLE = "settle"
        const val TIME_ACTION = "action"
        private val SETTLE_MS = Regex(""""settle_ms":(\d+)""")

        private fun msSince(startNanos: Long): Long = (System.nanoTime() - startNanos) / 1_000_000

        /** Reading and driving the screen. Loading it returns [SystemPrompt.SCREEN_GUIDE]. */
        const val SCREEN = "screen"

        private const val READ_SCREEN = "read_screen"
        private const val LOAD_TOOLSET = "load_toolset"
        private const val LOAD_TOOLS = "load_tools"
        private const val FIND_TOOLS = "find_tools"

        /** Never an answer to a search for a tool. */
        private val FINDERS = setOf(LOAD_TOOLSET, LOAD_TOOLS, FIND_TOOLS)

        /** How many tools one search loads: enough for a pair that works together, cheap when wrong. */
        private const val MAX_FOUND = 5
        private const val CHANGES_ONLY = "changes_only"
        private const val MAX_LEDGER_ARGS = 80
        internal const val PHONE_BUSY = "Another AURA task is using the phone's screen right now. Do any part that needs no screen, " +
            "then tell the user this waits until the other task is done."
        const val APP_MAP = "app_map"

        /**
         * The package a call pins its link to: `package_name`, else the app [packageFor] finds for
         * `app_name`; null when the call names neither or no app matches.
         * - Change together: `OpenDeeplinkTarget` (`:mcp-server`), which picks the app that opens.
         */
        internal fun pinnedPackage(args: JsonObject, packageFor: (String) -> String?): String? {
            fun arg(name: String) = (args[name] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty)
            return arg("package_name") ?: arg("app_name")?.let(packageFor)
        }

        private fun decode(text: String): String = runCatching { java.net.URLDecoder.decode(text, "UTF-8") }.getOrDefault(text)

        private const val SKILL_VIEW = "skill_view"

        /** A toolset bigger than this is searched with `find_tools`, never loaded whole. */
        const val BIG_TOOLSET = 20
        private const val MAX_LOAD_TOOLS = 10
        private const val FIND_TOOLS_DESCRIPTION =
            "Find a tool by what it does, on the phone and in connected services, and load the best matches so you can call " +
                "them at once. query: the job in a few words, with the app or service if there is one, e.g. \"send an email gmail\". " +
                "Use it before you decide that something cannot be done."
        private const val LOAD_TOOLS_DESCRIPTION =
            "Make specific tools callable. names: exact tool names, prefix included, " +
                "e.g. \"composio__COMPOSIO_MULTI_EXECUTE_TOOL\". Load only what the task needs."
        private const val EDIT_TEXT = "edit_text"
        private const val NO_PASTE_IN_BROWSER =
            "Nothing was pasted: a website reads a paste at once. Read it with clipboard, then put it in with edit_text insert."
        private val TYPING = setOf("type_text", "edit_text", "set_value")

        /** Reads that still run one at a time: they wait on the user or change the turn's tools. */
        private val SEQUENTIAL = setOf("ask_user", LOAD_TOOLSET, LOAD_TOOLS, FIND_TOOLS, "update_plan")
        private const val MAX_RESULT_CHARS = 12_000
        private const val PREVIEW_CHARS = 240
        private const val MAX_OPTIONS = 4
        private const val WARN_AFTER_FAILURES = 2
        private const val BLOCK_AFTER_FAILURES = 4

        /** Tools whose `url` is fetched as it is. */
        private val OPENS_PAGES = setOf("web_extract", "browser_open", "browser_tabs")
        private const val SYSTEM_INTENT = "system_intent"
        private const val OPEN_DEEPLINK = "open_deeplink"
        private const val UNKNOWN_APP = "an app"
        internal const val NOT_ON_SCREEN = "That element is not on the latest screen or page you were shown. Read it again and pick from what it shows now."
        private const val CHANGE_REQUESTED =
            "The user typed this instead of approving: \u201C{text}\u201D. Nothing was sent. If it changes the step, make the change " +
                "and press again. If it is a question or a different request, answer it first."
        /** Said when steps are ticked off after calls that failed: the moment a skipped step gets reported as done. */
        internal fun unproven(failed: Int): String =
            "$failed call${if (failed == 1) "" else "s"} failed since you last ticked off a step. If a retry or another route then got the real result, " +
                "the step is done; do not repeat it. If you made up what an app or a person was to give you, it is not done: get it from there, or tell the user plainly."

        private const val LAUNCH_APP = "launch_app"
        private const val WEB_SEARCH = "web_search"

        /** Why a link nobody gave was not opened, and the ways on that exist in this turn. */
        internal fun madeUpLink(canNameApp: Boolean, canSearch: Boolean, canLaunch: Boolean): String = listOfNotNull(
            "Nobody gave you this link, so it was not opened.",
            "If it is an app's own link, such as a chat, call this again with that app as package_name.".takeIf { canNameApp },
            "If the user named an app for this, open that app with launch_app.".takeIf { canLaunch },
            if (canSearch) {
                "Find the page with web_search."
            } else {
                "There is no web search here, so another address you write yourself is refused too. If no other route is left, tell the user."
            },
        ).joinToString(" ")
        private const val NOTIFICATION_ACTION = "notification_action"
        private const val READ_NOTIFICATIONS = "read_notifications"
        private const val BROWSER_ACT = "browser_act"
        private const val UNKNOWN_SITE = "this website"

        /** App, title and text of each notification in a `read_notifications` result, by its key. */
        private fun notificationsIn(text: String): Map<String, String> = runCatching {
            ((json.parseToJsonElement(text) as JsonObject)["notifications"] as JsonArray).filterIsInstance<JsonObject>().associate { n ->
                fun field(name: String) = (n[name] as? JsonPrimitive)?.contentOrNull
                field("key").orEmpty() to listOfNotNull(field("app_name"), field("title"), field("text")).joinToString("\n")
            }
        }.getOrDefault(emptyMap())

        /** What the agent adds to a phone call for AURA, not for the phone. */
        private val NOTE_PARAMS = setOf(PhoneTools.SEEN_PARAM, PhoneTools.EFFECT_PARAM, PhoneTools.ABOUT_PARAM)

        /** A `seen` note is one line; anything longer is cut before it reaches the screen history. */
        private const val MAX_NOTE_CHARS = 200
        private val json = Json { ignoreUnknownKeys = true }

        /** Screen tools that read the phone itself; a silent snapshot is taken with each. */
        private val PHONE_LOOKS = setOf("read_screen", "perceive_screen", "get_screenshot")
    }
}
