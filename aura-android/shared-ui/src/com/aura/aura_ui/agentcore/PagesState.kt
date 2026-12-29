package com.aura.aura_ui.agentcore

import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * State for the agent's own pages: chats, run logs, scheduled tasks, memory, skills, connectors.
 *
 * - Contract: no agent logic; it forwards to the stores on [AppCore].
 *
 * @param signIn signs in to an MCP server in the browser and adds it as a connector, as the app does it: the id,
 *   the server's address and what opens the page. How it went is in [oauthStatus].
 */
class PagesState(private val core: AppCore, private val scope: CoroutineScope, private val signIn: suspend (id: String, url: String, open: (String) -> Unit) -> Unit) {
    val chats = ChatListState(core, scope)
    val connectors = MutableStateFlow(core.connectors.configs())
    val connectorStatus = MutableStateFlow<String?>(null)
    val jobs = MutableStateFlow(emptyList<JobRow>())
    val memories = MutableStateFlow(emptyList<MemoryRow>())
    val skills = MutableStateFlow(emptyList<Skill>())
    val drafts = MutableStateFlow(emptyList<Skill>())
    val staleSkills = MutableStateFlow(emptySet<String>())
    val log = MutableStateFlow<List<RunLog>?>(null)

    fun loadJobs() = scope.launch { jobs.value = core.jobs.list() }

    /** [whenText] is a time of day ("08:30") or a number of minutes between runs. */
    fun addJob(prompt: String, whenText: String) = scope.launch {
        val daily = Schedule.parseDailyAt(whenText)
        core.jobs.add(prompt.trim(), if (daily == null) whenText.trim().toIntOrNull() else null, daily)
        loadJobs()
    }

    fun cancelJob(id: Long) = scope.launch {
        core.jobs.cancel(id)
        loadJobs()
    }

    fun loadMemories() = scope.launch { memories.value = core.memory.all() }

    fun forget(ids: Set<Long>) = scope.launch {
        ids.forEach { core.memory.forget(it) }
        loadMemories()
    }

    /** Saves an edit; returns why it was refused, or null. */
    suspend fun editMemory(id: Long, text: String, pinned: Boolean): String? =
        core.memory.edit(id, text).also {
            if (it == null) core.memory.setPinned(id, pinned)
            loadMemories()
        }

    /** Keeps staged memories; returns the first refusal (a full memory), or null. */
    suspend fun approve(ids: Collection<Long>): String? =
        ids.firstNotNullOfOrNull { core.memory.approve(it) }.also { loadMemories() }

    fun loadSkills() = scope.launch {
        val all = withContext(Dispatchers.IO) { core.skills.list() }
        val waiting = withContext(Dispatchers.IO) { core.learning.drafts.list() }
        skills.value = all
        staleSkills.value = withContext(Dispatchers.IO) { all.filter(core.skills::isStale) }.map { it.name }.toSet()
        drafts.value = waiting
    }

    suspend fun draftBody(name: String): String = withContext(Dispatchers.IO) { core.learning.drafts.read(name).orEmpty() }

    /** Keeps a drafted skill; returns why it could not, or null. */
    suspend fun keepDraft(name: String): String? = withContext(Dispatchers.IO) { core.learning.keepDraft(name) }.also { loadSkills() }

    fun discardDraft(name: String) = scope.launch {
        withContext(Dispatchers.IO) { core.learning.drafts.delete(name) }
        loadSkills()
    }

    fun pinSkill(name: String, pinned: Boolean) = scope.launch {
        withContext(Dispatchers.IO) { core.skills.setPinned(name, pinned) }
        loadSkills()
    }

    suspend fun skillBody(name: String): String = withContext(Dispatchers.IO) { core.skills.read(name).orEmpty() }

    fun deleteSkill(name: String) = scope.launch {
        withContext(Dispatchers.IO) { core.skills.delete(name) }
        loadSkills()
    }

    fun loadLog() = scope.launch { log.value = withContext(Dispatchers.IO) { core.telemetry.recent() } }

    suspend fun runDetail(id: String): RunDetail = withContext(Dispatchers.IO) {
        val run = core.telemetry.run(id)
        RunDetail(run, run?.let(core.telemetry::systemPrompt))
    }

    /** Zips [ids]' raw log files (all logs when null) into [folder]. */
    suspend fun exportLog(ids: Set<String>?, folder: File): File = withContext(Dispatchers.IO) { core.telemetry.export(ids, folder) }

    suspend fun deleteRuns(ids: Set<String>) {
        core.telemetry.delete(ids)
        loadLog()
    }

    val keepDays = MutableStateFlow(core.keepLogDays)

    /** Saves the retention setting and prunes at once, so a shorter setting frees space now. */
    fun setKeepDays(days: Long) = scope.launch {
        core.keepLogDays = days
        keepDays.value = days
        core.telemetry.prune()
    }

    /** Adds a server. One that refuses a request without a key may have a sign-in page: that is tried next. */
    fun addConnector(name: String, url: String, token: String, keyHeader: String, open: (String) -> Unit) = scope.launch {
        connectorStatus.value = "Connecting"
        val added = core.connectors.add(name, url, token.ifBlank { null }, keyHeader)
        connectorStatus.value = added.fold(
            onSuccess = { "$it tools approved. A tool that changes later stays hidden until you connect again." },
            onFailure = { it.message ?: "Could not connect." },
        )
        connectors.value = core.connectors.configs()
        if (added.isFailure && token.isBlank()) {
            var opened = false
            signIn(name.trim().lowercase(), url.trim()) { page ->
                opened = true
                connectorStatus.value = null
                open(page)
            }
            if (!opened) core.oauth.status.value = null
        }
    }

    fun removeConnector(id: String) = scope.launch {
        core.connectors.remove(id)
        core.oauth.signOut(id)
        connectors.value = core.connectors.configs()
        if (composio.connector() == null) apps.value = emptyMap()
    }

    private val composio = ComposioAccounts(core.connectors)

    /** How the last connector sign-in went; null when it worked or none ran. */
    val oauthStatus = core.oauth.status

    /** Each app's row state by toolkit slug; an app missing here is off. */
    val apps = MutableStateFlow<Map<String, AppState>>(composio.signedIn().associateWith { AppState.Connected })

    init {
        // A sign-in finishes after the browser returns; its last status change follows the new connector.
        scope.launch { core.oauth.status.collect { connectors.value = core.connectors.configs() } }
    }

    /** Opens Composio's sign-in page: AURA signs in with OAuth, no key to paste. */
    fun signInComposio(open: (String) -> Unit) = scope.launch {
        if (core.oauth.isSignedIn(COMPOSIO_ID)) {
            core.oauth.reconnect(COMPOSIO_ID, COMPOSIO_MCP_URL)
        } else {
            signIn(COMPOSIO_ID, COMPOSIO_MCP_URL, open)
        }
    }

    /**
     * The app's toggle. On asks Composio about [slug]: already signed in turns on at once,
     * otherwise its sign-in page goes to [open] and the row waits for the user's return.
     * Off stops AURA using the app.
     */
    fun toggleApp(slug: String, on: Boolean, open: (String) -> Unit) = scope.launch {
        val app = ComposioAccounts.normalizeSlug(slug) ?: return@launch
        if (!on) {
            composio.turnOff(app)
            apps.value = apps.value - app
            return@launch
        }
        apps.value = apps.value + (app to AppState.Working)
        val state = when (val link = composio.turnOn(app)) {
            ComposioLink.Active -> AppState.Connected
            is ComposioLink.SignIn -> AppState.Waiting(link.url).also { open(link.url) }
            ComposioLink.NotConnected -> AppState.Failed("Composio did not start a sign-in. Try again.")
            is ComposioLink.Failed -> AppState.Failed(link.reason)
        }
        apps.value = apps.value + (app to state)
    }

    /**
     * Called when the app comes back to the front: asks Composio in one `list` call which of the
     * listed apps, and any app on this page, are connected, and counts each connector's changed
     * tools.
     *
     * - Contract: Composio decides what is on, so the switches hold across restarts and
     *   reinstalls; an app the user turned off stays off. A check never turns an app off and
     *   never starts a sign-in: a connected app Composio no longer has shows "Sign in again", a
     *   row still waiting for its sign-in keeps waiting, and an unreachable Composio leaves every
     *   row as it was. Only the user's switch turns an app off.
     */
    fun recheck() = scope.launch {
        connectors.value = core.connectors.configs()
        apps.value = composio.signedIn().associateWith { AppState.Connected as AppState } + apps.value
        val links = composio.sync(COMPOSIO_APPS.map { it.slug }.toSet() + apps.value.keys - composio.turnedOff())
        apps.value = apps.value + links.mapNotNull { (app, link) ->
            val before = apps.value[app]
            val after = when (link) {
                ComposioLink.Active -> AppState.Connected
                ComposioLink.NotConnected -> if (before == AppState.Connected) AppState.Waiting(null, again = true) else null
                is ComposioLink.Failed -> if (before is AppState.Waiting) AppState.Failed(link.reason) else null
                is ComposioLink.SignIn -> null
            }
            after?.takeIf { before != AppState.Working }?.let { app to it }
        }
        changedTools.value = connectors.value.associate { it.id to core.connectors.changedTools(it.id) }.filterValues { it > 0 }
    }

    /** Per connector id, how many of its tools changed since the user approved them; they stay hidden until allowed. */
    val changedTools = MutableStateFlow<Map<String, Int>>(emptyMap())

    /** The user allows the connector's tools as they are now. */
    fun allowChangedTools(id: String) = scope.launch {
        core.connectors.approveCurrent(id)
        changedTools.value = changedTools.value - id
        connectors.value = core.connectors.configs()
    }
}

/** One app row on the Connectors page. */
sealed interface AppState {
    data object Working : AppState
    data object Connected : AppState

    /**
     * The user was sent to [url] to sign in; re-checked when AURA comes back to the front.
     * [again]: the app was connected and Composio no longer has it; [url] is null until the
     * user taps the row, which starts a new sign-in.
     */
    data class Waiting(val url: String?, val again: Boolean = false) : AppState
    data class Failed(val reason: String) : AppState
}
