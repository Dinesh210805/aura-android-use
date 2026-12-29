package com.aura.desktop

import com.aura.aura_ui.agent.DestructiveGoal
import com.aura.aura_ui.agent.llm.LlmEndpoint
import com.aura.aura_ui.agent.llm.ToolCallDebris
import com.aura.aura_ui.agent.memory.EncryptedJsonStore
import com.aura.aura_ui.agentcore.AgentChoices
import com.aura.aura_ui.agentcore.AgentEngine
import com.aura.aura_ui.agentcore.AgentEvent
import com.aura.aura_ui.agentcore.AgentTelemetry
import com.aura.aura_ui.agentcore.AppCore
import com.aura.aura_ui.agentcore.ApprovalMode
import com.aura.aura_ui.agentcore.Attachment
import com.aura.aura_ui.agentcore.ConnectorStore
import com.aura.aura_ui.agentcore.DeviceSnapshot
import com.aura.aura_ui.agentcore.EffectCheck
import com.aura.aura_ui.agentcore.Goals
import com.aura.aura_ui.agentcore.Host
import com.aura.aura_ui.agentcore.ItemKind
import com.aura.aura_ui.agentcore.JobRunner
import com.aura.aura_ui.agentcore.JobStore
import com.aura.aura_ui.agentcore.Learning
import com.aura.aura_ui.agentcore.LogKeep
import com.aura.aura_ui.agentcore.McpOAuth
import com.aura.aura_ui.agentcore.MemoryStore
import com.aura.aura_ui.agentcore.ModelRole
import com.aura.aura_ui.agentcore.NativeToolSource
import com.aura.aura_ui.agentcore.RunMode
import com.aura.aura_ui.agentcore.SafetySettings
import com.aura.aura_ui.agentcore.SavedSettingsModelProvider
import com.aura.aura_ui.agentcore.SkillStore
import com.aura.aura_ui.agentcore.ThreadStore
import com.aura.aura_ui.agentcore.ToolHub
import com.aura.aura_ui.agentcore.UserBroker
import com.aura.aura_ui.agentcore.WebExtract
import com.aura.aura_ui.agentcore.attachmentTools
import com.aura.aura_ui.agentcore.memoryTools
import com.aura.aura_ui.agentcore.scheduleTools
import com.aura.aura_ui.agentcore.skillTools
import com.aura.aura_ui.agentcore.webTools
import com.aura.aura_ui.mcp.bridge.AppWebSearchBridge
import com.aura.aura_ui.mcp.bridge.CustomEndpointStore
import com.aura.aura_ui.mcp.bridge.ProviderKeyStore
import com.aura.mcp.server.SensitivePolicy
import java.io.File
import java.util.TimeZone
import kotlinx.coroutines.flow.Flow

/**
 * The agent on the PC, built once per run of the program: what `AgentCore` is in the Android app.
 *
 * - Contract: the terminal and the window use this and hold no agent logic of their own.
 *   [approvalMode] set through the constructor is for this run only and is not saved.
 * - Why it is never closed: a list or a title still being read when the database is freed crashes the
 *   whole program in native code. A core lives until the program exits, which SQLite is safe with.
 * - Reads/Writes: everything under [root]: `aura.db`, `settings.json`, `keys.dat` (encrypted on
 *   Windows), `skills/`, `skill-drafts/`, `screens/`, `traces/`,
 *   `running/`. Keys also come from `AURA_KEY_<PROVIDER>` in [env];
 *   those are never written.
 */
class DesktopCore(
    val root: File,
    env: Map<String, String> = System.getenv(),
    private val modeForThisRun: ApprovalMode? = null,
    /** Where `aura-mcp-connect` listens. */
    bridgeUrl: String = "http://127.0.0.1:${env["AURA_MCP_PORT"] ?: "4816"}",
) : AppCore {
    internal val dao = root.mkdirs().let { DesktopDatabase.open(root) }.dao()
    private val settings = FileStore(File(root, "settings.json"))
    private val secrets = FileStore(
        File(root, "keys.dat"),
        cipher = WindowsCipher.takeIf { it.isAvailable },
        fixed = keysIn(env),
        isSecret = { it.startsWith(ProviderKeyStore.keyNameFor("")) },
    )

    /** Provider keys, the chosen provider and its model. */
    override val keys = ProviderKeyStore(secrets, isEncrypted = true)
    override val endpoints = CustomEndpointStore(EncryptedJsonStore(settings, isEncrypted = false, failClosedWhenUnencrypted = false))
    override val choices = AgentChoices(settings)
    override val models = SavedSettingsModelProvider({ keys }, endpoints::allEndpoints)

    override val threads = ThreadStore(dao, File(root, "screens"))
    override val memory = MemoryStore(dao)
    override val skills = SkillStore(File(root, "skills"))
    override val jobs = JobStore(dao)
    override val telemetry = AgentTelemetry(File(root, "traces"), VERSION, keepDays = { keepLogDays })

    /** The idle-time review; see [Learning]. Its drafts wait in `skill-drafts/` for the user. */
    override val learning = Learning(dao, memory, skills, SkillStore(File(root, "skill-drafts")), ask = ::askFast)
    private val running = RunningMarks(File(root, "running"))
    override val broker = UserBroker()

    private val files = DesktopAttachmentReader()

    /** OAuth sign-in for connectors; a finished sign-in adds the server as a connector. */
    override val oauth: McpOAuth = McpOAuth(keys) { id, url -> connectors.add(id.replaceFirstChar(Char::uppercase), url, null, oauth = true) }
    override val connectors: ConnectorStore = ConnectorStore(settings, keys) { id -> oauth.accessToken(id) }
    private val webSearch = AppWebSearchBridge(::webSearchKey)

    /** The phone, when `aura-mcp-connect` runs on this PC and is connected to it. */
    val phone = BridgePhoneSource(bridgeUrl)

    private val native = NativeToolSource(
        "native",
        memoryTools(memory, threads, broker::confirm) + skillTools(skills, broker::confirm) + scheduleTools(jobs) +
            attachmentTools(files, threads) + webTools(WebExtract()),
    )

    private val hub = ToolHub(
        // Connectors come last: the first source to claim a tool name keeps it.
        sources = { listOfNotNull(native, phone, webSearchSource(webSearch)) + connectors.sources() },
        broker = broker,
        effects = EffectCheck(::askFast),
        journal = telemetry.journal,
        controls = phone::controls,
        screenPlace = { phone.frontApp?.takeUnless { it.isBrowser }?.packageName },
        browserInFront = { phone.frontApp?.isBrowser != false },
        appLabel = { phone.frontApp?.label },
        findTarget = phone::idsFor,
        elementLabel = phone::labelAt,
        hiddenApp = { phone.frontApp?.let { SensitivePolicy.screenPackage(it.packageName) is SensitivePolicy.Decision.Block } == true },
        opensWeb = { url, _ -> url.substringBefore(':').lowercase() !in APP_SCHEMES },
        settings = { SafetySettings(approvalMode, choices.deniedApps, choices.deniedContacts) },
        toolsetNote = connectors::toolsetNote,
    )

    override val engine = AgentEngine(
        models = models,
        hub = hub,
        threads = threads,
        memory = memory,
        device = { DeviceSnapshot(System.currentTimeMillis(), TimeZone.getDefault().id) },
        telemetry = telemetry,
        files = files,
        skillIndex = skills::index,
        refusal = { request -> DestructiveGoal.REFUSAL.takeIf { DestructiveGoal.isBulkDestruction(request) } },
        digest = { dao.insertDigest(it) },
        host = { if (phone.isConnected) Host.COMPUTER_WITH_PHONE else Host.COMPUTER },
        maxRequests = { keys.getRunMaxRequests(keys.getSelectedEndpointId()) },
        style = { choices.talkStyle },
        tidy = ToolCallDebris::clean,
        markRunning = running::mark,
    )

    /** Hears each finished schedule: its title, what it found, and the chat that holds it. */
    @Volatile
    var onScheduled: (title: String, text: String, threadId: String) -> Unit = { _, _, _ -> }

    private val jobRunner = JobRunner({ id, text -> engine.runTurn(id, text, mode = RunMode.BACKGROUND) }, threads, jobs) { title, text, id -> onScheduled(title, text, id) }

    /** Runs due schedules, and between tasks the idle review, until the caller is cancelled; see [runSchedules]. */
    suspend fun keepSchedules() = runSchedules(root, jobRunner) {
        skills.curate()
        if (engine.isIdle()) learning.review()
    }

    init {
        // The one provider with a key is the obvious choice until the user picks another.
        if (!isReady) endpoints.allEndpoints().firstOrNull { it.requiresKey && keys.isConfigured(it.id) }?.let { keys.setSelectedEndpointId(it.id) }
    }

    /** True when a request can be sent: a provider with a key and a model. */
    val isReady: Boolean get() = models.resolve(ModelRole.MAIN) != null

    /** "Gemini / gemini-3.5-flash-lite", or null before setup. */
    val modelLabel: String? get() = models.resolve(ModelRole.MAIN)?.label

    fun endpoint(id: String): LlmEndpoint? = endpoints.allEndpoints().firstOrNull { it.id.equals(id, ignoreCase = true) }

    override var approvalMode: ApprovalMode
        get() = modeForThisRun ?: choices.approvalMode
        set(value) { choices.approvalMode = value }

    override var keepLogDays: Long
        get() = settings.getLong(KEY_KEEP_DAYS, LogKeep.DEFAULT)
        set(value) = settings.edit().putLong(KEY_KEEP_DAYS, value).apply()

    override fun webSearchKey(): String? = keys.getKey(TAVILY)
    override fun setWebSearchKey(value: String?): Boolean = if (value == null) { keys.clearKey(TAVILY); true } else keys.setKey(TAVILY, value)

    override fun interrupted(): Pair<String, String>? = running.left()
    override fun forgetInterrupted(threadId: String) = running.mark(threadId, null)

    /** Start [text] as a new turn in [threadId], or as a goal when it begins with `/goal`. */
    fun send(threadId: String, text: String, files: List<Attachment> = emptyList(), stream: Boolean = false): Flow<AgentEvent> {
        val goal = Goals.goalIn(text) ?: return engine.runTurn(threadId, text, files, stream = stream)
        return Goals.goalLoop(
            goal,
            turn = { said, quiet -> engine.runTurn(threadId, said, files.takeIf { !quiet }.orEmpty(), quiet = quiet, stream = stream) },
            judge = { evidence -> askFast(Goals.JUDGE_SYSTEM, evidence) },
            notice = { threads.append(threadId, ItemKind.NOTICE, it) },
        )
    }

    companion object {
        const val VERSION = "desktop"
        const val KEY_ENV = "AURA_KEY_"

        /** The name the web-search key is kept under, beside the providers' keys. */
        const val TAVILY = "tavily"
        /**
         * Links that open an app and never a page. The PC cannot see which app takes any other link, so it
         * counts as a web link, which must be one somebody gave AURA.
         */
        private val APP_SCHEMES = setOf("geo", "google.navigation", "tel", "sms", "smsto", "mailto", "spotify", "whatsapp")
        private const val KEY_KEEP_DAYS = "keep_days"

        /** `%APPDATA%/AURA` on Windows, `~/.aura-desktop` elsewhere. */
        fun defaultRoot(env: Map<String, String> = System.getenv()): File =
            env["APPDATA"]?.takeIf { WindowsCipher.isAvailable }?.let { File(it, "AURA") } ?: File(System.getProperty("user.home"), ".aura-desktop")

        /** `AURA_KEY_GEMINI` in [env] as the stored name of the `gemini` key. */
        private fun keysIn(env: Map<String, String>): Map<String, String> = env.filterValues(String::isNotBlank).entries
            .filter { it.key.startsWith(KEY_ENV) }
            .associate { ProviderKeyStore.keyNameFor(it.key.removePrefix(KEY_ENV).lowercase()) to it.value.trim() }
    }
}
