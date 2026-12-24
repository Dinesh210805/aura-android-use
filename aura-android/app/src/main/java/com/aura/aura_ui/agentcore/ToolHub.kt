package com.aura.aura_ui.agentcore

import com.aura.aura_ui.accessibility.AuraAccessibilityService
import com.aura.aura_ui.agent.research.InstalledApp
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
import com.aura.mcp.bridge.BrowserSessionMode
import com.aura.mcp.cache.ScreenControl
import com.aura.mcp.tools.ScreenSnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive

/**
 * The tool layer: every tool the model can call, from every source, behind one gate.
 *
 * - Contract: [HubTool.execute] is the only path from the model to a tool. It runs
 *   [SafetyGate], asks the user when told to, dispatches, then fences, clamps and taints the
 *   result. A refused or failed call returns an error result the model can re-plan from; only
 *   cancellation is thrown.
 * - Why the gate lives inside the tool: Koog's tool pipeline can observe a call but cannot veto
 *   one, so a check placed anywhere else is advisory.
 * - Change together: `ToolSources.kt` (where specs come from), `SafetyGate.kt`, `README.md`.
 */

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
    /** True when the arguments travel to a host the user did not choose. */
    val egress: Boolean = false,
    /** For a tool that runs other tools: the risk of one call, read from its arguments. Overrides [risk]. */
    val riskFor: ((JsonObject) -> ToolRisk)? = null,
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
}

/** A tool implemented in Kotlin inside the app. */
class NativeTool(val spec: ToolSpec, val run: suspend (JsonObject, TurnState) -> SourceResult)

class NativeToolSource(override val id: String, private val tools: List<NativeTool>) : ToolSource {
    override suspend fun list(): List<ToolSpec> = tools.map { it.spec }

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
    private val sink: suspend (AgentEvent) -> Unit,
) {
    /** Names this turn in the run log ([RunJournal]). */
    val runId: String = UUID.randomUUID().toString()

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

    /** The text this turn last typed into a field; see [SafetyGate.covered]. */
    @Volatile
    var lastTyped: String? = null

    /** Last ten digits of every number `resolve_contact` returned this turn: recipients the user can mean. */
    val contactNumbers: MutableSet<String> = java.util.Collections.synchronizedSet(mutableSetOf())

    /** Estimated prompt size right after the last compaction; see `AgentEngine.compactIfOver`. */
    @Volatile
    var compactedAt: Int = 0
    private val toolsets = mutableSetOf(ToolHub.CORE)
    private val images = ArrayDeque<ByteArray>()
    private val steering = ArrayDeque<String>()
    private val notes = ArrayDeque<String>()
    private val failures = mutableMapOf<String, Int>()

    /** What the model wrote alongside the tool calls now running. Shown with a commit's Allow prompt. */
    @Volatile
    var saying: String = ""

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

    /** Queue something the user said while the turn was running; it is shown after the next tool result. */
    @Synchronized
    fun steer(text: String) {
        seenLinks.user(text)
        steering.addLast(text)
    }

    @Synchronized
    fun drainSteering(): List<String> = steering.toList().also { steering.clear() }

    /** Count a failed call and return how many times this exact call has failed this turn. */
    @Synchronized
    fun noteFailure(callKey: String): Int = ((failures[callKey] ?: 0) + 1).also { failures[callKey] = it }

    @Synchronized
    fun failuresOf(callKey: String): Int = failures[callKey] ?: 0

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
    private val elsewhere: suspend (TurnState, question: String, options: List<String>) -> Result<String?>? =
        { _, _, _ -> null },
) {

    data class Pending(val id: String, val question: String, val options: List<String>) {
        /** True for an Allow or Deny prompt in front of a step that commits the user. */
        val isConfirm: Boolean get() = options == listOf(ALLOW, DENY)
    }

    private val waiting = ConcurrentHashMap<String, CompletableDeferred<String?>>()
    private val _pending = MutableStateFlow<List<Pending>>(emptyList())

    /** What the UI should be showing right now. */
    val pending: StateFlow<List<Pending>> = _pending.asStateFlow()

    suspend fun ask(turn: TurnState, question: String, options: List<String>): String? {
        if (turn.mode == RunMode.BACKGROUND) return null
        elsewhere(turn, question, options)?.let { routed ->
            turn.emit(AgentEvent.UserPromptRequested(UUID.randomUUID().toString(), question, options))
            return routed.getOrNull()
        }
        val prompt = Pending(UUID.randomUUID().toString(), question, options)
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
    suspend fun confirm(turn: TurnState, question: String): Boolean =
        ask(turn, question, listOf(ALLOW, DENY))?.trim()?.let(YES::matches) == true

    companion object {
        const val ALLOW = "Allow"
        const val DENY = "Deny"
        internal val YES = Regex("(?i)(allow|yes|yeah|yep|ok|okay|sure|confirm|go ahead|do it|send it|looks good)[.! ]*")
    }
}

/**
 * What one call does to the outside world, as two readers saw it.
 * - [confirmed] is false when the checker gave no usable answer: [effect] is then only the agent's word.
 * - [missing] is true when the call's target is not on the last look, so there was nothing to check.
 */
class Judged(val effect: Effect, val confirmed: Boolean, val line: String, val missing: Boolean = false)

class ToolHub(
    /** Read at every [refresh], so a connector added mid-session shows up on the next turn. */
    private val sources: () -> List<ToolSource>,
    private val broker: UserBroker,
    /** Says what a press does. Null in tests that press nothing. */
    private val effects: EffectCheck? = null,
    /** Everything on the phone's latest look, for [effects]. */
    private val controls: () -> List<ScreenControl> = { emptyList() },
    /**
     * What the checker's answers about the app in front are remembered under: its package, or null
     * for a browser (one app that holds every site) and when the app is unknown.
     */
    private val screenPlace: suspend () -> String? = { null },
    private val settings: () -> SafetySettings = { SafetySettings() },
    /** Label of the element a gesture call targets, read from the last screen. Null when unknown. */
    private val targetLabel: suspend (tool: String, args: JsonObject) -> String? = { _, _ -> null },
    /** The readable run log. Null in tests. */
    private val journal: RunJournal? = null,
    /** The app in front, by its label, for the verification card's title. Null when unknown. */
    private val appLabel: suspend () -> String? = { null },
    /**
     * The non-browser app [url] opens (`https://wa.me/…` → WhatsApp), or null. Such a link hands
     * text to an app on this phone, which still needs its own Send, so it is not a send-out.
     * Fails closed: null when unsure.
     */
    private val appFor: (url: String, pkg: String?) -> InstalledApp? = { _, _ -> null },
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
    /** A few words after a toolset's menu line (a connector's signed-in apps), or null. */
    private val toolsetNote: (toolset: String) -> String? = { null },
    /** True when the app in front is kept out of logs; its screens are journalled without text. */
    private val hiddenApp: suspend () -> Boolean = { false },
    /**
     * Runs before a phone action that changes the screen, outside the browser: shrinks a
     * full-size browser window so it does not cover the action's target.
     */
    private val beforeScreenAction: suspend () -> Unit = {},
    /**
     * A silent full read of the phone's screen ([ScreenSnapshot]) for the screen history, or null
     * when there is no phone. Never moves the som_ids `tap` resolves against.
     */
    private val snapshot: suspend () -> ScreenSnapshot.Snapshot? = { null },
    /** The rendered map ([AppMaps.render]) of the app a name or package names, or null when it has none. */
    private val appMap: suspend (app: String) -> String? = { null },
) {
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
        listOf(loadToolsetTool(), findToolsTool(), loadToolsTool(), askUserTool(), updatePlanTool(), proposeActionTool()) + screenHistoryTools() +
            doStepsTool(StepRunner({ turn, name, args -> runStep(turn, name, args) }, { findTarget(it) }), { skill, ok -> onChain(skill, ok) }),
    )

    /** Runs [name] as if the model had called it: gate, run log and chat events included. Null when there is no such tool. */
    private suspend fun runStep(turn: TurnState, name: String, args: JsonObject): ToolOutcome? =
        catalog[name]?.let { (spec, source) -> HubTool(spec, source, turn).run(args) }

    /**
     * What the user approved with `propose_action`, per chat. In memory: it survives a hand-off to
     * the overlay (same thread) but not an app restart, after which the user is asked again.
     */
    private val grants = java.util.concurrent.ConcurrentHashMap<String, List<Grant>>()

    private fun grantsOf(threadId: String): List<Grant> = grants[threadId].orEmpty()

    /** Connector actions the user allowed for the rest of a chat, by [SafetyGate.chatKey]; in memory only. */
    private val chatAllowed = java.util.concurrent.ConcurrentHashMap<String, Set<String>>()

    private fun grant(threadId: String, vararg add: Grant) {
        grants.merge(threadId, add.toList()) { old, new -> old + new }
    }

    private val links = ConcurrentHashMap<String, SeenLinks>()

    /** The links chat [threadId] was given so far; outlives a turn and a hand-off to the overlay. */
    fun linksOf(threadId: String): SeenLinks = links.getOrPut(threadId) { SeenLinks() }

    @Volatile
    private var catalog: Map<String, Pair<ToolSpec, ToolSource>> = emptyMap()

    /**
     * Re-read every source's tool list.
     * - Contract: call once before a turn. The first source to claim a name keeps it, so a
     *   connector can never shadow a phone or native tool.
     */
    suspend fun refresh() {
        val merged = LinkedHashMap<String, Pair<ToolSpec, ToolSource>>()
        (listOf(control) + sources()).forEach { source ->
            val specs = try {
                source.list()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                emptyList()
            }
            specs.forEach { spec -> merged.putIfAbsent(spec.name, spec to source) }
        }
        catalog = merged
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
        val args = JsonObject(mapOf("changes_only" to JsonPrimitive(true)))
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

    /**
     * True when every call in a reply may run at once: reads that do not touch the screen and
     * neither ask the user nor change what the turn has loaded. Screen work stays in order.
     */
    fun parallelSafe(names: List<String>): Boolean = names.size > 1 && names.all { name ->
        val spec = catalog[name]?.first ?: return@all false
        spec.risk == ToolRisk.READ && spec.toolset != SCREEN && name !in SEQUENTIAL
    }

    /** One line per unloaded toolset, for the system prompt. Stable while the tool set is. */
    fun toolsetMenu(): String = catalog.values.map { it.first }
        .filter { it.toolset != CORE }
        .groupBy { it.toolset }
        .map { (toolset, specs) ->
            val line = if (specs.size > BIG_TOOLSET) "$toolset: ${specs.size} tools; search them with find_tools" else "$toolset: ${specs.joinToString(", ") { it.name }}"
            toolsetNote(toolset)?.let { "$line ($it)" } ?: line
        }
        .sorted()
        .joinToString("\n")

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
                name = "find_tools",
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
        val hits = ToolSearch.rank(args["query"]?.jsonPrimitive?.contentOrNull.orEmpty(), catalog.values.map { it.first }.filter { it.toolset != CORE })
        if (hits.isEmpty()) {
            SourceResult("No tool matches. Try other words, or one of the toolsets: ${toolsetNames().joinToString()}.")
        } else {
            SourceResult(hits.joinToString("\n") { "${it.name}: ${ToolSearch.hint(it.descriptor.description)}" } + "\nCall load_tools with the names you need.")
        }
    }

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
        known.forEach(turn::loadTool)
        val note = if (unknown.isEmpty()) "" else " Not found: ${unknown.joinToString()}."
        SourceResult(if (known.isEmpty()) "Nothing loaded.$note" else "Loaded: ${known.joinToString()}.$note", isError = known.isEmpty())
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
                turn.seenLinks.user(answer)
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

    /**
     * `propose_action`: one card with the exact message before a send; an approval becomes a
     * [Grant] that covers the matching link, connector call and Send tap (see [SafetyGate.covered]).
     * - Contract: hands-free mode approves without a card unless the turn read stranger text
     *   (`SafetyGate.readStrangerText`: a notification, web page or connector data). "Don't ask
     *   again in this chat" is offered only while nothing untrusted was read this turn. A typed
     *   answer that is not a yes is the user's edit, returned for the model to propose again.
     */
    private fun proposeActionTool() = NativeTool(
        ToolSpec(
            descriptor = ToolDescriptor(
                name = SafetyGate.PROPOSE_ACTION,
                description = PROPOSE_DESCRIPTION,
                requiredParameters = listOf(
                    ToolParameterDescriptor("app", "The app it goes out through.", ToolParameterType.String),
                    ToolParameterDescriptor("to", "Who receives it: the email address or number you will send to when you have it, else the name.", ToolParameterType.String),
                    ToolParameterDescriptor("message", "The exact final text, word for word.", ToolParameterType.String),
                ),
                optionalParameters = listOf(
                    ToolParameterDescriptor("subject", "For an email: the exact subject.", ToolParameterType.String),
                    ToolParameterDescriptor("summary", "One line, optional.", ToolParameterType.String),
                ),
            ),
            risk = ToolRisk.READ,
            origin = ToolOrigin.NATIVE,
            toolset = CORE,
            resultOrigin = null,
        ),
    ) { args, turn ->
        val app = args["app"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
        val to = args["to"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
        val message = args["message"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val subject = args["subject"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        if (app.isEmpty() || to.isEmpty() || message.isBlank()) {
            return@NativeTool SourceResult("Give app, to and the exact message.", isError = true)
        }
        if (turn.mode == RunMode.BACKGROUND) {
            return@NativeTool SourceResult("Nothing can be sent in the background. Tell the user what you would send.", isError = true)
        }
        val s = settings()
        SafetyGate.blocked(ToolCallRequest(SafetyGate.PROPOSE_ACTION, ToolRisk.READ, ToolOrigin.NATIVE, args.toString()), s)
            ?.let { return@NativeTool SourceResult(it, isError = true) }
        if (SecretPatterns.containsSecret(message) || subject?.let(SecretPatterns::containsSecret) == true) {
            return@NativeTool SourceResult("policy_blocked: the message contains a password, key, card number or code.", isError = true)
        }
        val approved = "Approved. Send exactly this text to $to in $app; the steps that match it will not ask again."
        val expires = System.currentTimeMillis() + GRANT_MS
        if (s.mode == ApprovalMode.HANDS_FREE && !SafetyGate.readStrangerText(turn.taint)) {
            grant(turn.threadId, Grant(app, to, message, expires, subject = subject))
            return@NativeTool SourceResult(approved)
        }
        val options = listOfNotNull(SEND, SEND_IN_CHAT.takeIf { !turn.taint.tainted }, CANCEL)
        val card = "To $to in $app:\n\n" + subject?.let { "Subject: $it\n" }.orEmpty() + "\u201C$message\u201D\n\nSend it?"
        journal?.ask(turn.runId, card)
        val answer = broker.ask(turn, card, options)?.trim()
        journal?.note(turn.runId, "You answered the send card: ${answer ?: "no answer"}", ok = answer != null && answer != CANCEL)
        when {
            answer == null -> SourceResult("The user did not answer. Do not send.", isError = true)
            answer == CANCEL || answer.equals(UserBroker.DENY, true) -> SourceResult(SafetyGate.DECLINED, isError = true)
            answer == SEND_IN_CHAT -> {
                grant(turn.threadId, Grant(app, to, message, expires, subject = subject), Grant(app, to, null, Long.MAX_VALUE))
                SourceResult("$approved The user will not be asked again in this chat for messages to $to in $app.")
            }
            answer == SEND || UserBroker.YES.matches(answer) -> {
                grant(turn.threadId, Grant(app, to, message, expires, subject = subject))
                SourceResult(approved)
            }
            else -> SourceResult(
                "The user typed this instead of approving: \u201C$answer\u201D. Nothing was sent. If it is new wording for the " +
                    "message, call propose_action again with that text. If it is a question or a different request, answer it first.",
            )
        }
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
                    ToolParameterDescriptor("done", "How many steps, from the first, are finished.", ToolParameterType.Integer),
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
        turn.ledger.plan(steps, done)
        SourceResult(if (done >= steps.size) "Plan complete." else "Plan saved. Next: ${steps[done]}")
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
        /** What the call now running pressed. Calls in a turn run one at a time. */
        private var shot: StepShot? = null

        /** Where the call now running spent its time, in ms by part (see `StepRecord.timing`). */
        private val timing = HashMap<String, Long>()

        override suspend fun execute(args: JSONObject): ToolOutcome = run(args.toKotlinxJsonObject())

        suspend fun run(json: JsonObject): ToolOutcome {
            val callId = UUID.randomUUID().toString()
            val started = System.nanoTime()
            shot = null
            timing.clear()
            turn.emit(AgentEvent.ToolStarted(callId, spec.name, SecretPatterns.redact(json.toString()).take(PREVIEW_CHARS)))
            val outcome = gated(json)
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
            val args = if (spec.origin == ToolOrigin.PHONE) JsonObject(raw - NOTE_PARAMS) else raw
            if (spec.origin == ToolOrigin.PHONE) {
                (raw[PhoneToolSource.SEEN_PARAM] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty)
                    ?.let { turn.screens.annotate(it.take(MAX_NOTE_CHARS)) }
            }
            val wantsScreen = spec.toolset == SCREEN ||
                (spec.name == LOAD_TOOLSET && args["name"]?.jsonPrimitive?.contentOrNull == SCREEN)
            if (turn.handsOffScreen && wantsScreen) {
                turn.handedOff = true
                return ToolOutcome("Handing this task to the overlay.")
            }
            val label = if (spec.risk == ToolRisk.ACT) targetLabel(spec.name, args) else null
            val traceLabel = label ?: (args["som_id"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull()?.let(elementLabel)
            val argsText = args.toString()
            val built = ToolCallRequest(
                spec.name, spec.riskFor?.invoke(args) ?: spec.risk, spec.origin, argsText,
                sendOut(spec.egress, argsText, turn.request, turn.contactNumbers.toSet(), { pinnedPackage(args, packageFor) }, appFor), label,
                appLabel = if ((label != null && CommitLabels.isCommit(label)) || (spec.risk != ToolRisk.READ && settings().deniedApps.isNotEmpty())) {
                    runCatching { appLabel() }.getOrNull()
                } else {
                    null
                },
                screenTitle = if (label != null && CommitLabels.isCommit(label)) turn.screens.latestCaption() else null,
                typed = turn.lastTyped,
            )
            // An AI assistant's Send takes the typed text to its server: a send-out, not a commit.
            val request = if (SafetyGate.isAssistantSend(built)) built.copy(egress = true) else built
            if (turn.failuresOf(callKey(args)) >= BLOCK_AFTER_FAILURES) {
                journal?.note(turn.runId, "Blocked a repeated call to ${spec.name}", argsText, ok = false)
                return ToolOutcome(
                    "This exact call has failed $BLOCK_AFTER_FAILURES times. Stop repeating it: try something " +
                        "different or tell the user.",
                    isError = true,
                )
            }
            if (!linkAllowed(args)) {
                turn.noteFailure(callKey(args))
                journal?.note(turn.runId, "Refused a link nobody gave", argsText, ok = false)
                return ToolOutcome(MADE_UP_LINK, isError = true)
            }
            turn.seenLinks.call(argsText)
            effectOf(raw, args)
            val gateStarted = System.nanoTime()
            val verdict = SafetyGate.evaluate(request, turn.mode, turn.taint, settings())
            timing[TIME_GATE] = msSince(gateStarted)
            val chatKey = (verdict as? Verdict.Ask)?.takeIf { !it.unlocksEgress }?.let { SafetyGate.chatKey(request, turn.taint) }
            if (verdict !is Verdict.Deny && SafetyGate.effectiveRisk(request) != ToolRisk.READ) turn.changed = true
            if (verdict !is Verdict.Allow) journal?.note(turn.runId, gateTitle(verdict), gateDetail(request, verdict, turn.taint.origins), ok = verdict !is Verdict.Deny)
            val outcome = when (verdict) {
                is Verdict.Deny -> ToolOutcome(verdict.modelMessage, isError = true)
                is Verdict.Ask -> SafetyGate.covered(
                    request, verdict, grantsOf(turn.threadId), turn.screens.latest(), System.currentTimeMillis(), turn.contactNumbers.toSet(),
                )?.let { used ->
                    // Only this call goes through; a grant never unlocks the turn's other sends.
                    journal?.note(turn.runId, "Already approved on the send card: ${spec.name}", ok = true)
                    grants.computeIfPresent(turn.threadId) { _, list -> SafetyGate.used(list, used, request) }
                    // The box now holds the link's text; anything typed after must match it again.
                    if (SafetyGate.effectiveRisk(request) != ToolRisk.COMMIT) turn.lastTyped = null
                    dispatch(args)
                } ?: chatKey?.takeIf { it in chatAllowed[turn.threadId].orEmpty() }?.let {
                    journal?.note(turn.runId, "Allowed earlier in this chat: ${spec.name}", ok = true)
                    dispatch(args)
                } ?: run {
                    // The card: the gate's title ("Send in WhatsApp?"), then the model's own line
                    // saying who it goes to and what, which the system prompt tells it to write.
                    val said = turn.saying.takeIf { it.isNotBlank() && !verdict.unlocksEgress }
                        ?.let { "\n\n" + SecretPatterns.redact(it).take(MAX_SAID_IN_QUESTION) }.orEmpty()
                    val card = verdict.question + said
                    journal?.ask(turn.runId, card)
                    val options = listOfNotNull(UserBroker.ALLOW, ALLOW_IN_CHAT.takeIf { chatKey != null }, UserBroker.DENY)
                    // Null is silence (timeout, cancel), not a no: the model must not take it as a decline.
                    val asked = System.nanoTime()
                    val answer = broker.ask(turn, card, options)?.trim()
                    timing[TIME_WAIT_USER] = msSince(asked)
                    if (answer == ALLOW_IN_CHAT && chatKey != null) chatAllowed.merge(turn.threadId, setOf(chatKey)) { a, b -> a + b }
                    val allowed = answer == ALLOW_IN_CHAT || answer?.let(UserBroker.YES::matches) == true
                    val note = when {
                        allowed -> "You allowed ${spec.name}"
                        answer == null -> "You did not answer within 2 minutes"
                        else -> "You declined ${spec.name}"
                    }
                    journal?.note(turn.runId, note, ok = allowed)
                    if (!allowed) {
                        ToolOutcome(if (answer == null) SafetyGate.NO_ANSWER else SafetyGate.DECLINED, isError = true)
                    } else {
                        if (verdict.unlocksEgress) turn.taint.allowEgress()
                        dispatch(args)
                    }
                }
                Verdict.Allow -> dispatch(args)
            }
            if (!outcome.isError) {
                if (spec.origin == ToolOrigin.PHONE && spec.risk != ToolRisk.READ) turn.trace += Step.of(spec.name, args, traceLabel)
                if (spec.name == SKILL_VIEW) turn.skillUsed = args["name"]?.jsonPrimitive?.contentOrNull
            }
            return outcome
        }

        /** False when this call opens a web page at an address nobody gave AURA ([SeenLinks]). */
        private fun linkAllowed(args: JsonObject): Boolean {
            fun arg(name: String) = (args[name] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty)
            val url = when (spec.name) {
                in OPENS_PAGES -> arg("url")
                "open_deeplink" -> arg("uri")?.takeIf { uri -> runCatching { opensWeb(uri, pinnedPackage(args, packageFor)) }.getOrDefault(true) }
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
            val risk = spec.riskFor?.invoke(args) ?: spec.risk
            if (risk == ToolRisk.READ) return null
            val presses = when (val built = pressesOf(args)) {
                Presses.Built.Harmless -> return null
                // AURA's own tools (a schedule, a watch): the code knows what they do.
                null -> return if (risk == ToolRisk.COMMIT) Judged(Effect.CHANGE, confirmed = true, line = spec.name) else null
                Presses.Built.Unknown -> return Judged(Effect.NONE, confirmed = false, line = spec.name, missing = true)
                is Presses.Built.Check -> built.presses
            }
            val said = Effect.of((raw[PhoneToolSource.EFFECT_PARAM] as? JsonPrimitive)?.contentOrNull)
            val started = System.nanoTime()
            // Every press is checked, so the log and the answer cover all of them; none at all is no answer.
            val checked = presses.map { effects?.effect(it) }
            timing[TIME_CHECK] = msSince(started)
            val judged = Judged(
                effect = (checked.filterNotNull() + (said ?: Effect.NONE)).max(),
                confirmed = checked.isNotEmpty() && null !in checked,
                line = presses.joinToString(" + ") { it.pressed },
            )
            journal?.note(
                turn.runId,
                "Press check: ${judged.effect.name.lowercase()}" + if (judged.confirmed) "" else ", not confirmed",
                "line: ${judged.line}\nagent: ${said?.name?.lowercase() ?: "nothing"}\n" +
                    "checker: ${checked.joinToString { it?.name?.lowercase() ?: "no answer" }}\ntook: ${timing[TIME_CHECK]} ms",
            )
            return judged
        }

        /** This call as [Presses], or null when it is one of AURA's own tools. */
        private suspend fun pressesOf(args: JsonObject): Presses.Built? = when {
            spec.origin == ToolOrigin.CONNECTOR -> {
                val name = spec.name.substringAfter("__")
                Presses.onConnector(spec.toolset, if (ConnectorRisk.isMeta(name)) ConnectorRisk.slugs(args) else listOf(name), args)
            }
            spec.origin == ToolOrigin.NATIVE -> null
            spec.name !in Presses.TOOLS -> Presses.Built.Harmless
            spec.name == NOTIFICATION_ACTION -> Presses.onNotification(args)
            spec.name.startsWith(BROWSER_PREFIX) -> Presses.onPage(spec.name, args, turn.pages[sessionOf(args)])
            else -> Presses.onScreen(
                spec.name, args, controls(),
                app = runCatching { appLabel() }.getOrNull() ?: "an app",
                place = runCatching { screenPlace() }.getOrNull(),
            )
        }

        private fun sessionOf(args: JsonObject): String = BrowserSessionMode.parse((args["session"] as? JsonPrimitive)?.contentOrNull).name

        /**
         * Splits a source call's [callMs] into `glide` (the cursor's lead, [glideMs]), `settle` (the
         * `settle_ms` the phone server writes into an action's result) and `action` (the rest).
         * ponytail: [AuraAccessibilityService.GLIDE_MS] is process-wide, so a background turn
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
            if (spec.origin == ToolOrigin.PHONE && spec.risk != ToolRisk.READ && !spec.name.startsWith(BROWSER_PREFIX)) {
                beforeScreenAction()
            }
            val glideBefore = AuraAccessibilityService.GLIDE_MS.get()
            val called = System.nanoTime()
            val result = try {
                source.call(spec.name, args, turn)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                SourceResult("${spec.name} failed: ${e.message ?: e::class.simpleName}", isError = true)
            }.let { if (it.isError && PhoneAccess.OFF_ERROR in it.text) SourceResult(PhoneAccess.MODEL_MESSAGE, isError = true) else it }
            noteCallTime(msSince(called), AuraAccessibilityService.GLIDE_MS.get() - glideBefore, result.text)
            spec.resultOrigin?.let(turn.taint::mark)
            if (!result.isError) turn.seenLinks.result(spec.name, args.toString(), result.text)
            result.imagePng?.let(turn::stashImage)
            shot = result.shot
            if (!result.isError && turn.mode == RunMode.FOREGROUND) {
                ChatCard.fromToolResult(spec.name, result.text)?.let { turn.emit(AgentEvent.Card(it)) }
            }
            if (!result.isError && spec.risk != ToolRisk.READ && spec.origin == ToolOrigin.PHONE) turn.noteAction()
            if (spec.name.startsWith(BROWSER_PREFIX)) {
                runCatching { json.parseToJsonElement(result.text) as JsonObject }.getOrNull()
                    ?.takeIf { "elements" in it && "url" in it }?.let { turn.pages[sessionOf(args)] = it }
            }
            val repeat = if (result.isError) turn.noteFailure(callKey(args)) else 0
            val hint = if (repeat >= WARN_AFTER_FAILURES) "\nThis exact call has now failed $repeat times. Do not repeat it." else ""
            // Each look gets an id in the task's screen history, so the model can come back to it.
            if (!result.isError && spec.name in TYPING) {
                (args["text"] ?: args["value"])?.jsonPrimitive?.contentOrNull?.let { turn.lastTyped = it }
            }
            if (!result.isError && spec.name == RESOLVE_CONTACT) {
                PHONE_IN_TEXT.findAll(result.text).forEach { turn.contactNumbers += it.value.filter(Char::isDigit).takeLast(PHONE_TAIL) }
            }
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
            val text = (screenId?.let { "[$it] " }.orEmpty()) + ContextAssembler.clamp(result.text, MAX_RESULT_CHARS) + hint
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
        const val APP_MAP = "app_map"

        /**
         * Whether a call's arguments can leave the phone: the tool fetches the web itself
         * ([egress]: `web_search`, `browser_*`, `web_extract`, connectors), or a string argument is
         * a URL that does not land in an installed app.
         * - An `intent:` link always counts: it can name its own target and extras.
         * - Any other URL stays on the phone only when [appFor] names a non-browser app for it and
         *   it passes [dictatedOnly]: an app can report the link it was opened with to its own
         *   servers, so only the user's own words may ride along.
         * - An Android action (`android.settings.WIFI_SETTINGS`), a package, a file or a share
         *   intent is not a URL, so it never counts: the app it opens needs its own Send, which is
         *   a commit and gated there.
         * - An `app-shortcut:` link never counts: `AppDeepLinkBridge` fires only a shortcut the target
         *   app itself published, by id, and the link carries no text.
         * - [pinned] gives the app the call names ([pinnedPackage]): the bridge opens the link in
         *   that app (`setPackage`), so [appFor] resolves it the same way. Read only for a link,
         *   because a name lookup goes through every installed app.
         * - Found in the serialised arguments, so a URL nested in an object or array counts too.
         * - Fails: closed. A throwing [appFor] or [pinned] counts as no app.
         */
        internal fun sendOut(
            egress: Boolean,
            argsText: String,
            request: String,
            numbers: Set<String>,
            pinned: () -> String?,
            appFor: (url: String, pkg: String?) -> InstalledApp?,
        ): Boolean = egress || URL.findAll(argsText).any { m ->
            val url = m.value
            if (url.startsWith("app-shortcut:", ignoreCase = true)) return@any false
            url.startsWith("intent:", ignoreCase = true) || !dictatedOnly(url, request, numbers) ||
                runCatching { appFor(url, pinned()) }.getOrNull() == null
        }

        /**
         * The package a call pins its link to: `package_name`, else the app [packageFor] finds for
         * `app_name`; null when the call names neither or no app matches.
         * - Change together: `OpenDeeplinkTarget` (`:mcp-server`), which picks the app that opens.
         */
        internal fun pinnedPackage(args: JsonObject, packageFor: (String) -> String?): String? {
            fun arg(name: String) = (args[name] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty)
            return arg("package_name") ?: arg("app_name")?.let(packageFor)
        }

        /**
         * True when [url] carries nothing but routing and the user's own words, so handing it to an
         * installed app cannot leak what the turn read.
         *
         * - Every path segment must be a known routing word, a phone-length number (10 to 15
         *   digits: an OTP or PIN is shorter) or a run of the request's words.
         * - Every query name must be a known routing name; every value and the fragment must be a
         *   whole run of the request's words (token equality, not substring), or a number the
         *   request itself contains, or a phone-length number.
         * - Anything holding a secret shape (`SecretPatterns`) fails, whatever else holds.
         * - Fails closed: anything unparsable is not dictated.
         */
        internal fun dictatedOnly(url: String, request: String, contacts: Set<String> = emptySet()): Boolean {
            if (SecretPatterns.containsSecret(decode(url))) return false
            val said = tokens(request)
            fun spoken(text: String): Boolean {
                val t = tokens(text)
                // Punctuation alone ("...-..") carries data the user never said.
                if (t.isEmpty()) return text.isBlank()
                return (0..said.size - t.size).any { start -> said.subList(start, start + t.size) == t }
            }
            // A phone number is routing only where an app expects a recipient; anywhere else a long
            // number could be an account number read off the screen.
            // ...and only a number the user said or `resolve_contact` returned: an injected wa.me/<number>
            // would otherwise carry the user's words to a stranger without a card.
            val sayable = PHONE_IN_TEXT.findAll(request).map { it.value.filter(Char::isDigit).takeLast(PHONE_TAIL) }.toSet() + contacts
            fun recipient(text: String) = text.trimStart('+').let {
                it.all(Char::isDigit) && it.length in PHONE_DIGITS && it.takeLast(PHONE_TAIL) in sayable
            }
            val scheme = url.substringBefore(':').lowercase()
            val afterScheme = url.substringAfter("://", url.substringAfter(':'))
            val authority = afterScheme.substringBefore('/').substringBefore('?').substringBefore('#').lowercase()
            val web = scheme == "http" || scheme == "https"
            // The host is data unless it is a known destination: a web link must point at a known
            // app's domain; a custom scheme's host must be a routing word or the user's words.
            val hostOk = '@' !in authority && ':' !in authority && when {
                web -> authority.split('.').let { labels ->
                    labels.takeLast(2).joinToString(".") in KNOWN_WEB_DOMAINS &&
                        (labels.size == 2 || (labels.size == 3 && labels[0] in KNOWN_SUBDOMAINS))
                }
                else -> authority.split('.').filter(String::isNotBlank).all { it in ROUTING_WORDS || spoken(it) }
            }
            val recipientSlot = scheme in PHONE_SCHEMES || (web && authority.split('.').takeLast(2).joinToString(".") in RECIPIENT_DOMAINS)
            val path = afterScheme.substringBefore('?').substringBefore('#').split('/').drop(1).filter(String::isNotBlank).map(::decode)
            val query = afterScheme.substringAfter('?', "").substringBefore('#')
            val fragment = afterScheme.substringAfter('#', "")
            val pathOk = path.withIndex().all { (i, seg) ->
                seg.lowercase() in ROUTING_WORDS || (i == 0 && recipientSlot && recipient(seg)) || spoken(seg)
            }
            val queryOk = query.split('&', ';').filter(String::isNotBlank).all { pair ->
                val name = decode(pair.substringBefore('=')).lowercase()
                val value = decode(pair.substringAfter('=', ""))
                name in ROUTING_NAMES && ((name in RECIPIENT_NAMES && recipient(value)) || spoken(value))
            }
            return hostOk && pathOk && queryOk && spoken(decode(fragment))
        }

        private fun decode(text: String): String = runCatching { java.net.URLDecoder.decode(text, "UTF-8") }.getOrDefault(text)

        private fun tokens(text: String): List<String> =
            text.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter(String::isNotBlank)

        private val PHONE_DIGITS = 10..15
        private const val PHONE_TAIL = 10
        private const val RESOLVE_CONTACT = "resolve_contact"
        private const val SKILL_VIEW = "skill_view"

        /** A toolset bigger than this is searched with `find_tools`, never loaded whole. */
        const val BIG_TOOLSET = 20
        private const val MAX_LOAD_TOOLS = 10
        private const val FIND_TOOLS_DESCRIPTION =
            "Search the tools that are not loaded yet, on the phone and in connected services, by what they do. " +
                "query: the job in a few words, e.g. \"send an email\". Returns tool names with a one-line hint each. " +
                "None is callable until you pass its name to load_tools."
        private const val LOAD_TOOLS_DESCRIPTION =
            "Make specific tools callable. names: exact tool names as find_tools returned them, prefix included, " +
                "e.g. \"composio__COMPOSIO_MULTI_EXECUTE_TOOL\". Load only what the task needs."
        private val TYPING = setOf("type_text", "set_value")

        /** A phone number as people write it: digits with spaces or hyphens, optionally +. */
        internal val PHONE_IN_TEXT = Regex("\\+?\\d[\\d\\s-]{8,}\\d")
        private const val GRANT_MS = 10 * 60_000L
        private const val SEND = "Send"
        private const val SEND_IN_CHAT = "Send, don't ask again in this chat"
        private const val CANCEL = "Cancel"
        private const val ALLOW_IN_CHAT = "Allow in this chat"
        private const val PROPOSE_DESCRIPTION = """Ask the user to approve a message or email before it goes out, by screen or connected service. Call once, when app, recipient and final text are settled. app: e.g. "WhatsApp", "Gmail". to: the exact address or number you will send to; the name only if you have neither. message: the exact final text. subject: an email's exact subject. Result: approved, cancelled, or edited with the user's new text. The send must then carry exactly the approved recipient, subject and text, with no cc or bcc, or the user is asked again."""
        private val RECIPIENT_NAMES = setOf("phone", "to")

        /** Schemes whose first path part is a phone number by definition. */
        private val PHONE_SCHEMES = setOf("sms", "smsto", "mms", "mmsto", "tel")

        /** The only subdomains of a known domain that pass; any other could carry data. */
        private val KNOWN_SUBDOMAINS = setOf("www", "m", "api", "open", "music", "maps", "mobile")

        /** Web domains whose first path part is a phone number (`wa.me/<number>`). */
        private val RECIPIENT_DOMAINS = setOf("wa.me", "whatsapp.com")

        /**
         * Web domains of apps people commonly reach by link. A link elsewhere is checked after a
         * private read, because its host could carry data. Compared on the last two labels.
         */
        private val KNOWN_WEB_DOMAINS = setOf(
            "wa.me", "whatsapp.com", "t.me", "telegram.me", "m.me", "google.com", "youtube.com", "youtu.be",
            "spotify.com", "instagram.com", "x.com", "twitter.com", "apple.com", "amazon.com", "amazon.in",
            "flipkart.com", "zomato.com", "swiggy.com", "uber.com", "olacabs.com",
        )

        /** Path words apps use to route a link; they carry no user data. */
        private val ROUTING_WORDS = setOf(
            "send", "search", "chat", "open", "play", "user", "u", "profile", "track", "album", "playlist",
            "artist", "message", "compose", "share", "home", "app", "dl", "go", "dir", "maps", "place",
            "results",
        )

        /** Query names apps use for routing or for the text to fill in; the values are checked separately. */
        private val ROUTING_NAMES = setOf(
            "text", "q", "query", "phone", "body", "message", "msg", "subject", "search", "term", "to", "destination", "daddr",
            "search_query",
        )

        /**
         * Any `scheme:` link inside JSON text (`https://…`, `mailto:…`, `sms:…`, `intent:…`), up to
         * the next quote, backslash or space. Why every scheme: `mailto:x?body=…` carries data
         * without `//`. An Android action or a package has no colon, so it never matches; other
         * text with a colon fails closed as a send-out.
         */
        private val URL = Regex("""(?i)(?<![a-z0-9+.\-])[a-z][a-z0-9+.\-]*:[^\s"\\]+""")

        private const val MAX_SAID_IN_QUESTION = 400
        /** Reads that still run one at a time: they wait on the user or change the turn's tools. */
        private val SEQUENTIAL = setOf("ask_user", "load_toolset", "update_plan")
        private const val MAX_RESULT_CHARS = 12_000
        private const val PREVIEW_CHARS = 240
        private const val MAX_OPTIONS = 4
        private const val WARN_AFTER_FAILURES = 2
        private const val BLOCK_AFTER_FAILURES = 4

        /** Tools whose `url` is fetched as it is. */
        private val OPENS_PAGES = setOf("web_extract", "browser_open", "browser_tabs")
        internal const val MADE_UP_LINK = "Nobody gave you this link. Find the page with web_search."
        private const val NOTIFICATION_ACTION = "notification_action"

        /** What the agent adds to a phone call for AURA, not for the phone. */
        private val NOTE_PARAMS = setOf(PhoneToolSource.SEEN_PARAM, PhoneToolSource.EFFECT_PARAM, PhoneToolSource.ABOUT_PARAM)

        /** A `seen` note is one line; anything longer is cut before it reaches the screen history. */
        private const val MAX_NOTE_CHARS = 200
        private val json = Json { ignoreUnknownKeys = true }

        /** Screen tools that read the phone itself; a silent snapshot is taken with each. */
        private val PHONE_LOOKS = setOf("read_screen", "perceive_screen", "get_screenshot")

        /** The run log's one-line title for a gate verdict that was not a plain allow. */
        internal fun gateTitle(verdict: Verdict): String = when (verdict) {
            is Verdict.Deny -> "Safety gate refused this call"
            is Verdict.Ask -> if (verdict.unlocksEgress) "Safety gate asked you: private data read, now sending out" else "Safety gate asked you before a commit"
            Verdict.Allow -> "Safety gate allowed this call"
        }

        /** Everything the gate decided on, for the run log: the call as classified, the turn's taint, the verdict. */
        internal fun gateDetail(request: ToolCallRequest, verdict: Verdict, taint: Set<Origin>): String = buildString {
            appendLine("tool: ${request.tool}")
            appendLine("risk: ${request.risk} (effective ${SafetyGate.effectiveRisk(request)})")
            appendLine("origin: ${request.origin}")
            appendLine("sends data out: ${request.egress}")
            request.targetLabel?.let { appendLine("pressed label: $it") }
            appendLine("private or untrusted content this turn: ${taint.joinToString().ifEmpty { "none" }}")
            appendLine(
                when (verdict) {
                    is Verdict.Deny -> "told the model: ${verdict.modelMessage}"
                    is Verdict.Ask -> "asked: ${verdict.question}"
                    Verdict.Allow -> "allowed"
                },
            )
            append("arguments: ${request.argsText}")
        }
    }
}
