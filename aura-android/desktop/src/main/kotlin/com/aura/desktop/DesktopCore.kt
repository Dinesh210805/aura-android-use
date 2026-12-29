package com.aura.desktop

import com.aura.aura_ui.agent.DestructiveGoal
import com.aura.aura_ui.agent.llm.LlmEndpoint
import com.aura.aura_ui.agent.llm.ToolCallDebris
import com.aura.aura_ui.agent.memory.EncryptedJsonStore
import com.aura.aura_ui.agentcore.AgentEngine
import com.aura.aura_ui.agentcore.AgentEvent
import com.aura.aura_ui.agentcore.AgentTelemetry
import com.aura.aura_ui.agentcore.ApprovalMode
import com.aura.aura_ui.agentcore.Attachment
import com.aura.aura_ui.agentcore.Btw
import com.aura.aura_ui.agentcore.DeviceSnapshot
import com.aura.aura_ui.agentcore.EffectCheck
import com.aura.aura_ui.agentcore.Goals
import com.aura.aura_ui.agentcore.Host
import com.aura.aura_ui.agentcore.ItemKind
import com.aura.aura_ui.agentcore.JobStore
import com.aura.aura_ui.agentcore.MemoryStore
import com.aura.aura_ui.agentcore.ModelRole
import com.aura.aura_ui.agentcore.NativeToolSource
import com.aura.aura_ui.agentcore.SafetySettings
import com.aura.aura_ui.agentcore.SavedSettingsModelProvider
import com.aura.aura_ui.agentcore.SkillStore
import com.aura.aura_ui.agentcore.ThreadStore
import com.aura.aura_ui.agentcore.ToolHub
import com.aura.aura_ui.agentcore.UserBroker
import com.aura.aura_ui.agentcore.WebExtract
import com.aura.aura_ui.agentcore.memoryTools
import com.aura.aura_ui.agentcore.scheduleTools
import com.aura.aura_ui.agentcore.skillTools
import com.aura.aura_ui.agentcore.webTools
import com.aura.aura_ui.mcp.bridge.CustomEndpointStore
import com.aura.aura_ui.mcp.bridge.ProviderKeyStore
import java.io.File
import java.util.TimeZone
import kotlinx.coroutines.flow.Flow

/**
 * The agent on the PC, built once per run of the program: what `AgentCore` is in the Android app.
 *
 * - Contract: the terminal and the window use this and hold no agent logic of their own.
 *   [approvalMode] set through the constructor is for this run only and is not saved.
 * - Reads/Writes: everything under [root]: `aura.db`, `settings.json`, `keys.dat` (encrypted on
 *   Windows), `skills/`, `screens/`, `traces/`. Keys also come from `AURA_KEY_<PROVIDER>` in [env];
 *   those are never written.
 */
class DesktopCore(
    val root: File,
    env: Map<String, String> = System.getenv(),
    private val modeForThisRun: ApprovalMode? = null,
) : AutoCloseable {
    private val db = root.mkdirs().let { DesktopDatabase.open(root) }
    private val settings = FileStore(File(root, "settings.json"))
    private val secrets = FileStore(
        File(root, "keys.dat"),
        cipher = WindowsCipher.takeIf { it.isAvailable },
        fixed = keysIn(env),
        isSecret = { it.startsWith(ProviderKeyStore.keyNameFor("")) },
    )

    /** Provider keys, the chosen provider and its model. */
    val keys = ProviderKeyStore(secrets, isEncrypted = true)
    val endpoints = CustomEndpointStore(EncryptedJsonStore(settings, isEncrypted = false, failClosedWhenUnencrypted = false))
    private val models = SavedSettingsModelProvider({ keys }, endpoints::allEndpoints)

    val threads = ThreadStore(db.dao(), File(root, "screens"))
    val memory = MemoryStore(db.dao())
    val skills = SkillStore(File(root, "skills"))
    val jobs = JobStore(db.dao())
    val telemetry = AgentTelemetry(File(root, "traces"), VERSION)
    val broker = UserBroker()

    private val native = NativeToolSource(
        "native",
        memoryTools(memory, threads, broker::confirm) + skillTools(skills, broker::confirm) + scheduleTools(jobs) + webTools(WebExtract()),
    )

    private val hub = ToolHub(
        sources = { listOf(native) },
        broker = broker,
        effects = EffectCheck(::askFast),
        journal = telemetry.journal,
        settings = { SafetySettings(approvalMode) },
    )

    val engine = AgentEngine(
        models = models,
        hub = hub,
        threads = threads,
        memory = memory,
        device = { DeviceSnapshot(System.currentTimeMillis(), TimeZone.getDefault().id) },
        telemetry = telemetry,
        skillIndex = skills::index,
        refusal = { request -> DestructiveGoal.REFUSAL.takeIf { DestructiveGoal.isBulkDestruction(request) } },
        digest = { db.dao().insertDigest(it) },
        host = { Host.COMPUTER },
        maxRequests = { keys.getRunMaxRequests(keys.getSelectedEndpointId()) },
        tidy = ToolCallDebris::clean,
    )

    init {
        // The one provider with a key is the obvious choice until the user picks another.
        if (!isReady) endpoints.allEndpoints().firstOrNull { it.requiresKey && keys.isConfigured(it.id) }?.let { keys.setSelectedEndpointId(it.id) }
    }

    /** True when a request can be sent: a provider with a key and a model. */
    val isReady: Boolean get() = models.resolve(ModelRole.MAIN) != null

    /** "Gemini / gemini-3.5-flash-lite", or null before setup. */
    val modelLabel: String? get() = models.resolve(ModelRole.MAIN)?.label

    fun endpoint(id: String): LlmEndpoint? = endpoints.allEndpoints().firstOrNull { it.id.equals(id, ignoreCase = true) }

    /** How often AURA stops to check with the user; see [ApprovalMode]. */
    var approvalMode: ApprovalMode
        get() = modeForThisRun ?: settings.getString(KEY_MODE, null)?.let { runCatching { ApprovalMode.valueOf(it) }.getOrNull() } ?: ApprovalMode.ASK
        set(value) = settings.edit().putString(KEY_MODE, value.name).apply()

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

    /** One question to the FAST model, or null when it gave no answer. */
    suspend fun askFast(system: String, input: String): String? = models.resolve(ModelRole.FAST)?.ask(system, input)

    /** Answer a `/btw` side question in [threadId]; see [Btw.answer]. */
    suspend fun btw(threadId: String, question: String): String = Btw.answer(threads, models.resolve(ModelRole.FAST), threadId, question)

    override fun close() = db.close()

    companion object {
        const val VERSION = "desktop"
        const val KEY_ENV = "AURA_KEY_"
        private const val KEY_MODE = "approval_mode"

        /** `%APPDATA%/AURA` on Windows, `~/.aura-desktop` elsewhere. */
        fun defaultRoot(env: Map<String, String> = System.getenv()): File =
            env["APPDATA"]?.takeIf { WindowsCipher.isAvailable }?.let { File(it, "AURA") } ?: File(System.getProperty("user.home"), ".aura-desktop")

        /** `AURA_KEY_GEMINI` in [env] as the stored name of the `gemini` key. */
        private fun keysIn(env: Map<String, String>): Map<String, String> = env.filterValues(String::isNotBlank).entries
            .filter { it.key.startsWith(KEY_ENV) }
            .associate { ProviderKeyStore.keyNameFor(it.key.removePrefix(KEY_ENV).lowercase()) to it.value.trim() }
    }
}
