package com.aura.aura_ui.agentcore

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import ai.koog.agents.core.tools.ToolDescriptor
import ai.koog.agents.core.tools.ToolParameterDescriptor
import ai.koog.agents.core.tools.ToolParameterType
import android.util.Base64
import com.aura.aura_ui.agent.mcpbridge.McpToolSchemaParser
import com.aura.aura_ui.data.deeplink.DeepLinkManager
import com.aura.aura_ui.mcp.bridge.AppBrowserBridge
import com.aura.aura_ui.mcp.bridge.AppContactsBridge
import com.aura.aura_ui.mcp.bridge.AppDeepLinkBridge
import com.aura.aura_ui.mcp.bridge.AppDeviceBridge
import com.aura.aura_ui.mcp.bridge.AppFilesBridge
import com.aura.aura_ui.mcp.bridge.AppMediaBridge
import com.aura.aura_ui.mcp.bridge.AppNotificationBridge
import com.aura.aura_ui.mcp.bridge.AppPerceptionBridge
import com.aura.aura_ui.mcp.bridge.AppScreenshotBridge
import com.aura.aura_ui.mcp.bridge.AppSystemIntentBridge
import com.aura.aura_ui.mcp.bridge.AppUiTreeBridge
import com.aura.aura_ui.mcp.bridge.AppWebSearchBridge
import com.aura.aura_ui.mcp.bridge.ProviderKeyStore
import com.aura.aura_ui.mcp.bridge.TavilyKeyStore
import com.aura.aura_ui.data.preferences.ReadScreenImageStore
import com.aura.aura_ui.services.ControlLockStore
import com.aura.mcp.bridge.BBox
import com.aura.mcp.bridge.CaptureResult
import com.aura.mcp.bridge.McpScope
import com.aura.mcp.cache.ScreenControl
import com.aura.mcp.server.ActionGuard
import com.aura.mcp.server.InProcessMcpHandle
import com.aura.mcp.server.InProcessMcpServer
import com.aura.mcp.server.McpToolScopes
import com.aura.mcp.server.SensitivePolicy
import com.aura.mcp.tools.ScreenRead
import com.aura.mcp.tools.ScreenSnapshot
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.request.header
import io.modelcontextprotocol.kotlin.sdk.client.Client
import io.modelcontextprotocol.kotlin.sdk.client.StreamableHttpError
import io.modelcontextprotocol.kotlin.sdk.client.mcpStreamableHttpTransport
import io.modelcontextprotocol.kotlin.sdk.types.ImageContent
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/**
 * Where tools come from: the phone (the in-process MCP server in `:mcp-server`) and connectors
 * (remote MCP servers the user added, such as GitHub).
 *
 * - Contract: a source only lists and calls. Classifying risk is this file's job; deciding what
 *   to do about the risk is [Approvals]'s.
 * - Change together: a new phone tool needs a line in [PhoneToolSource] only when it belongs in
 *   [ToolHub.CORE] or [ToolHub.SCREEN], or commits the user. Otherwise it lands in
 *   the `phone` toolset with its `McpToolScopes` risk and needs nothing here.
 * - Why `McpToolSchemaParser` is imported from `agent/`: it is the one piece of the current agent
 *   this package borrows. Move it here when `agent/` is deleted.
 */
class PhoneToolSource(context: Context) : ToolSource {

    override val id: String = "phone"

    private val app = context.applicationContext
    private val guard = ActionGuard()
    private val device = AppDeviceBridge(app)
    private val screenshots = AppScreenshotBridge(app)
    private val uiTree = AppUiTreeBridge()
    private val connecting = Mutex()
    private var handle: InProcessMcpHandle? = null
    private var client: Client? = null

    @Volatile
    private var labelOf: (Int) -> String? = { null }

    @Volatile
    private var boundsOf: (Int) -> BBox? = { null }

    @Volatile
    private var idsOf: (String) -> List<Int> = { emptyList() }

    @Volatile
    private var controlsOf: () -> List<ScreenControl> = { emptyList() }

    /** Everything on the latest look, for judging a press before it happens. */
    fun controls(): List<ScreenControl> = controlsOf()

    /** The som_ids carrying [label] on the latest screen read; see `PerceptionCache.idsFor`. */
    fun idsFor(label: String): List<Int> = idsOf(label)

    /** [somId]'s label on the latest screen read, whatever the tool. */
    fun labelAt(somId: Int): String? = labelOf(somId)

    override suspend fun list(): List<ToolSpec> =
        connected().listTools()?.tools.orEmpty().filterNot { it.name in HIDDEN }.map { tool ->
            val risk = riskOf(tool.name)
            ToolSpec(
                descriptor = McpToolSchemaParser.parse(tool)
                    .let { if (risk != ToolRisk.READ) withSeen(it) else it }
                    .let { if (tool.name in Presses.TOOLS) withEffect(it) else it },
                risk = risk,
                origin = ToolOrigin.PHONE,
                toolset = toolsetOf(tool.name),
                resultOrigin = resultOriginOf(tool.name),
            )
        }

    override suspend fun call(name: String, args: JsonObject, turn: TurnState): SourceResult {
        val client = connected()
        val shot = shotFor(args)
        val result = client.callTool(name = name, arguments = args)
        val content = result?.content.orEmpty()
        return SourceResult(
            shot = shot,
            text = content.filterIsInstance<TextContent>().joinToString("\n") { it.text.orEmpty() },
            isError = result?.isError == true,
            imagePng = content.filterIsInstance<ImageContent>().firstOrNull()
                ?.let { runCatching { Base64.decode(it.data, Base64.DEFAULT) }.getOrNull() },
        )
    }

    /** True when the app in front is one `SensitivePolicy` keeps AURA out of; nothing of its screen is logged. */
    suspend fun hiddenApp(): Boolean {
        val front = runCatching { device.foregroundPackage() }.getOrNull()
        return front != null && SensitivePolicy.screenPackage(front) is SensitivePolicy.Decision.Block
    }

    /**
     * The whole screen read silently for the screen history; null when accessibility is off.
     * Shares [uiTree] with the server but never its som_id cache, so the model's taps are unaffected.
     * - Why the policy check is here: this read skips the server's `ForegroundGuard`, which keeps
     *   `read_screen` out of sensitive apps. A blocked app's screen keeps only its package, judged
     *   from the snapshot's own package so a switch between check and read can't slip through.
     */
    suspend fun snapshot(): ScreenRead? {
        val snap = ScreenSnapshot.read(uiTree) ?: return null
        val blocked = snap.pkg.isEmpty() || SensitivePolicy.screenPackage(snap.pkg) is SensitivePolicy.Decision.Block
        return if (blocked) snap.copy(text = "SEEN: ${snap.pkg} | $HIDDEN_SCREEN", frame = "") else snap
    }

    /**
     * For the run log: the element a gesture is about to press, and a small picture of the screen
     * taken before the press.
     * - Contract: null when the call names no `som_id`. The picture is left out when screen
     *   capture is not granted, the capture takes longer than [SHOT_TIMEOUT_MS], or the app in
     *   front is one `SensitivePolicy` keeps AURA out of.
     */
    private suspend fun shotFor(args: JsonObject): StepShot? {
        val somId = (args["som_id"] as? JsonPrimitive)?.intOrNull ?: return null
        val label = labelOf(somId)
        val bounds = boundsOf(somId)
        if (hiddenApp() || !runCatching { screenshots.isReady() }.getOrDefault(false)) return StepShot(null, label)
        // Only the capture happens before the press; decoding and shrinking wait for the journal.
        val capture = withTimeoutOrNull(SHOT_TIMEOUT_MS) {
            runCatching { screenshots.captureBase64Png() as? CaptureResult.Success }.getOrNull()
        } ?: return StepShot(null, label)
        // Element bounds come from accessibility, in real screen pixels; the capture is the whole
        // screen at that resolution, so its own size is the denominator.
        val width = capture.widthPx.toFloat()
        val height = capture.heightPx.toFloat()
        val box = bounds?.takeIf { width > 0 && height > 0 }?.let {
            listOf(it.x1 / width, it.y1 / height, it.x2 / width, it.y2 / height).map { edge -> edge.coerceIn(0f, 1f) }
        }
        return StepShot(box, label) { smallJpeg(capture.base64Png) }
    }

    private fun smallJpeg(base64Png: String): ByteArray? {
        val bytes = Base64.decode(base64Png, Base64.DEFAULT)
        val full = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
        val small = if (full.width > SHOT_WIDTH) {
            Bitmap.createScaledBitmap(full, SHOT_WIDTH, (full.height.toFloat() * SHOT_WIDTH / full.width).toInt(), true)
        } else {
            full
        }
        return ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.JPEG, SHOT_QUALITY, it) }.toByteArray()
    }

    /** Forget the last task's screen state. Call at the start of every turn. */
    suspend fun startTask() = guard.reset()

    override suspend fun close() {
        runCatching { client?.close() }
        runCatching { handle?.close() }
        client = null
        handle = null
    }

    /**
     * Connect to a dedicated in-process server on first use.
     * - Reads/Writes: the same app bridges the LAN server uses; nothing is paired or exposed.
     * - Fails: throws when the server cannot be built, which [ToolHub.refresh] turns into "no phone
     *   tools this turn". Once connected, tools fail one by one with the server's own
     *   `resource_required` errors (accessibility off, capture not granted).
     */
    private suspend fun connected(): Client = connecting.withLock {
        client ?: run {
            val server = InProcessMcpServer.connect(
                deviceBridge = device,
                screenshotBridge = screenshots,
                uiTreeBridge = uiTree,
                perceptionBridge = AppPerceptionBridge(app),
                webSearchBridge = AppWebSearchBridge(TavilyKeyStore(app)),
                deepLinkBridge = AppDeepLinkBridge(app, DeepLinkManager(app)),
                notificationBridge = AppNotificationBridge(app),
                mediaBridge = AppMediaBridge(app),
                systemIntentBridge = AppSystemIntentBridge(app),
                contactsBridge = AppContactsBridge(app),
                filesBridge = AppFilesBridge(app),
                browserBridge = AppBrowserBridge.shared(app),
                ownPackageName = app.packageName,
                pausedByHuman = { ControlLockStore.shared.isPausedByHuman },
                readScreenImage = { ReadScreenImageStore.enabled.value },
                actionGuard = guard,
                labelLookup = { labelOf = it },
                boundsLookup = { boundsOf = it },
                targetLookup = { idsOf = it },
                controlsLookup = { controlsOf = it },
            )
            Client(clientInfo = Implementation(name = "aura-agentcore", version = "1")).also {
                it.connect(server.clientTransport)
                handle = server
                client = it
            }
        }
    }

    companion object {
        /** Gestures that press the element they name. A swipe or scroll across one does not. */
        internal val PRESS_TOOLS = setOf("tap", "press_enter")

        /** Not offered to the model: a chat turn ends by replying, and `run_steps` is off. */
        internal val HIDDEN = setOf("end_session", "run_steps")

        /**
         * The direct routes, loaded from the first request: one call that does the job without
         * driving the screen. Deep links, contacts and files are here because a task that could
         * be one `open_deeplink` otherwise becomes ten taps.
         */
        internal val CORE_TOOLS = setOf(
            "system_intent", "web_search", "launch_app", "lookup_app", "media_control", "read_notifications",
            "get_device_status", "resolve_contact", "find_files", "open_file",
            "list_app_deeplinks", "open_deeplink",
        )

        private const val SHOT_WIDTH = 540
        private const val SHOT_QUALITY = 72
        private const val SHOT_TIMEOUT_MS = 1_500L

        /** Stands in for a sensitive app's screen in the screen history; nothing else of it is kept. */
        const val HIDDEN_SCREEN = "(hidden app: not recorded)"

        internal val SCREEN_TOOLS = setOf(
            "read_screen", "perceive_screen", "get_screenshot", "request_screen_capture_permission",
            "tap", "type_text", "set_value", "scroll", "swipe", "press_key", "press_enter",
            "wait_for", "verify_action", "watch_device_events",
        )


        /** Acts on the world the moment it is called, with no screen the user confirms on. */
        internal val COMMIT_TOOLS = setOf("notification_action")

        /** Results the harness or the OS wrote; everything else from the phone is private content. */
        internal val TRUSTED_RESULTS = setOf("get_device_status", "volume", "request_screen_capture_permission")

        /** The optional note every phone action carries; `ToolHub` strips it before the gate and the server. */
        const val SEEN_PARAM = "seen"

        /**
         * [descriptor] with an optional [SEEN_PARAM] string added, unless it has one already.
         * - Why optional: a call without the note must still run; the run log shows how often it is missing.
         */
        internal fun withSeen(descriptor: ToolDescriptor): ToolDescriptor =
            if ((descriptor.requiredParameters + descriptor.optionalParameters).any { it.name == SEEN_PARAM }) {
                descriptor
            } else {
                descriptor.copy(
                    optionalParameters = descriptor.optionalParameters +
                        ToolParameterDescriptor(SEEN_PARAM, "One line: the screen you are acting on and why this action.", ToolParameterType.String),
                )
            }

        /** What the agent says a press does; `ToolHub` strips both before the gate and the server. */
        const val EFFECT_PARAM = "effect"
        const val ABOUT_PARAM = "about"

        /**
         * [descriptor] with optional [EFFECT_PARAM] and [ABOUT_PARAM] added, for [Presses.TOOLS].
         * - Why optional: a call without them must still run; [EffectCheck] judges it either way.
         */
        internal fun withEffect(descriptor: ToolDescriptor): ToolDescriptor = descriptor.copy(
            optionalParameters = descriptor.optionalParameters + listOf(
                ToolParameterDescriptor(
                    EFFECT_PARAM,
                    "What this press does outside the phone. none: nothing. message: words or files go to a person or group. " +
                        "post: many people will see it. change: something in an online account changes. buy: money is spent or promised. " +
                        "delete: something is removed. A press that only opens the next step is none.",
                    ToolParameterType.Enum(Effect.entries.map { it.name.lowercase() }.toTypedArray()),
                ),
                ToolParameterDescriptor(
                    ABOUT_PARAM,
                    "When effect is not none: one line for the user, who it goes to, or the item and its price.",
                    ToolParameterType.String,
                ),
            ),
        )

        internal fun riskOf(tool: String): ToolRisk = when {
            tool in COMMIT_TOOLS -> ToolRisk.COMMIT
            McpToolScopes.toolScopeMap[tool] == McpScope.READ -> ToolRisk.READ
            else -> ToolRisk.ACT
        }

        internal fun toolsetOf(tool: String): String = when {
            tool in CORE_TOOLS -> ToolHub.CORE
            tool in SCREEN_TOOLS -> ToolHub.SCREEN
            tool.startsWith("browser_") -> "browser"
            else -> "phone"
        }

        internal fun resultOriginOf(tool: String): Origin? = when {
            tool in TRUSTED_RESULTS -> null
            tool == "web_search" || tool.startsWith("browser_") -> Origin.WEB
            tool.contains("notification") || tool.contains("media") -> Origin.NOTIFICATION
            tool.contains("file") || tool.contains("contact") || tool == "clipboard" -> Origin.FILE
            else -> Origin.SCREEN
        }
    }
}

/** One remote MCP server the user connected. The token itself lives in the secret store. */
@Serializable
data class ConnectorConfig(
    /** Short stable id; becomes the toolset name and the tool-name prefix. */
    val id: String,
    val displayName: String,
    /** Streamable HTTP endpoint. Must be https. */
    val url: String,
    /** Tool name to the [ConnectorPins.fingerprint] the user approved. */
    val approvedTools: Map<String, String> = emptyMap(),
    /**
     * The header the secret goes in, for servers keyed by header (`x-consumer-api-key` for
     * Composio); null sends it as `Authorization: Bearer`.
     */
    val keyHeader: String? = null,
    /** Signed in with OAuth (`McpOAuth`); the bearer comes from there, refreshed as needed. */
    val oauth: Boolean = false,
)

/**
 * One connection, opened when first needed and opened again after a call on it failed.
 *
 * - Contract: a call is repeated only when [neverRan] says the server did not run it. After any other
 *   failure (a timeout, a dropped line) a message may already have gone out, so the error is thrown and
 *   only the next call gets a new connection.
 */
internal class Reconnecting<C : Any>(
    private val open: suspend () -> C,
    private val close: suspend (C) -> Unit,
    private val neverRan: (Exception) -> Boolean,
) {
    private val opening = Mutex()
    private var current: C? = null

    suspend fun <T> use(call: suspend (C) -> T): T {
        val connection = connection()
        return try {
            call(connection)
        } catch (e: Exception) {
            // The user stopped this call. The line is fine, and another chat may be using it.
            rethrowIfCancelled(e)
            drop(connection)
            if (!neverRan(e)) throw e
            val fresh = connection()
            try {
                call(fresh)
            } catch (again: Exception) {
                rethrowIfCancelled(again)
                drop(fresh)
                throw again
            }
        }
    }

    suspend fun closeNow() = opening.withLock { current.also { current = null } }?.let { quietly(it) } ?: Unit

    private suspend fun connection(): C = opening.withLock { current ?: open().also { current = it } }

    private suspend fun drop(connection: C) = withContext(NonCancellable) {
        opening.withLock { if (current === connection) current = null }
        quietly(connection)
    }

    private suspend fun quietly(connection: C) {
        runCatching { close(connection) }
    }
}

/**
 * A remote MCP server as a tool source.
 *
 * - Contract: only tools whose current definition matches what the user approved are listed
 *   ([ConnectorPins]); the rest stay hidden until re-approved in Settings. Tool names are
 *   prefixed with the connector id, so two connectors cannot collide.
 * - Fails: [list] throws when the server is unreachable, rejects the token or takes longer than
 *   [LIST_TIMEOUT_MS]; `ToolHub.refresh` treats that as no tools. It is then left alone for
 *   [RETRY_AFTER_MS], so a dead server does not hold up every turn. A lost connection is opened again
 *   ([Reconnecting]).
 * - Reads/Writes: network host [ConnectorConfig.url] only.
 */
class ConnectorToolSource(
    private val config: ConnectorConfig,
    /** Read before every request, so a refreshed OAuth token is picked up. */
    private val token: suspend () -> String?,
    /** Apps (Composio toolkit slugs) the user turned off; a call that uses one is refused. */
    private val turnedOff: () -> Set<String> = { emptySet() },
    /** Hears apps a call of the model's found signed in, so the Connectors page shows them on. */
    private val onActive: (Set<String>) -> Unit = {},
    private val now: () -> Long = System::currentTimeMillis,
) : ToolSource {

    override val id: String = config.id

    /** The MCP transport streams over SSE; without the plugin every connect fails. */
    private val http by lazy { HttpClient(OkHttp) { install(io.ktor.client.plugins.sse.SSE) } }

    /** 404 is how a server says it no longer knows this session: by the MCP spec nothing ran. */
    private val connection = Reconnecting(::open, { it.close() }) { it is StreamableHttpError && it.code == 404 }

    @Volatile
    private var secret: String? = null

    @Volatile
    private var specs: List<ToolSpec>? = null

    @Volatile
    private var retryAtMs = 0L

    /** Every tool the server lists now, name to fingerprint. Throws when it cannot be reached. */
    suspend fun fingerprints(): Map<String, String> = connected { it.listTools() }?.tools.orEmpty()
        .associate { it.name to ConnectorPins.fingerprint(it.name, it.description.orEmpty(), it.inputSchema.toString()) }

    /**
     * - Contract: asks the server once per process and keeps the answer. A server that failed is asked
     *   again only after [RETRY_AFTER_MS].
     */
    override suspend fun list(): List<ToolSpec> {
        specs?.let { return it }
        check(now() >= retryAtMs) { "${config.displayName} did not answer a moment ago." }
        return try {
            val listed = withTimeoutOrNull(LIST_TIMEOUT_MS) { fetch() }
            if (listed == null) {
                connection.closeNow()
                error("${config.displayName} took too long to answer.")
            }
            listed.also { specs = it }
        } catch (e: Exception) {
            rethrowIfCancelled(e)
            retryAtMs = now() + RETRY_AFTER_MS
            throw e
        }
    }

    private suspend fun fetch(): List<ToolSpec> {
        require(config.url.startsWith("https://")) { "Connector ${config.id} must use https." }
        val tools = connected { it.listTools() }?.tools.orEmpty()
        val current = tools.associate { it.name to ConnectorPins.fingerprint(it.name, it.description.orEmpty(), it.inputSchema.toString()) }
        val approved = ConnectorPins.approved(current, config.approvedTools)
        return tools.filter { it.name in approved && it.name !in ConnectorRisk.HIDDEN }.map { tool ->
            val parsed = McpToolSchemaParser.parse(tool)
            ToolSpec(
                descriptor = ai.koog.agents.core.tools.ToolDescriptor(
                    name = "${config.id}__${tool.name}",
                    description = ContextAssembler.clamp(parsed.description, MAX_DESCRIPTION_CHARS),
                    requiredParameters = parsed.requiredParameters,
                    optionalParameters = parsed.optionalParameters,
                ),
                risk = ConnectorRisk.of(tool),
                origin = ToolOrigin.CONNECTOR,
                toolset = config.id,
                // Catalog lookups return tool schemas and sign-in links, like the tool descriptions
                // already in the prompt; app data (an email, an event) is stranger text.
                resultOrigin = if (ConnectorRisk.isCatalog(tool.name)) null else Origin.CONNECTOR,
                declaresWrite = ConnectorRisk.declaresWrite(tool),
            )
        }
    }

    override suspend fun call(name: String, args: JsonObject, turn: TurnState): SourceResult {
        val tool = name.removePrefix("${config.id}__")
        val apps = ComposioAccounts.appsIn(tool, args)
        ComposioAccounts.blockedApp(tool, args, turnedOff())?.let { app ->
            val why = if (ComposioAccounts.unnamedExecute(tool, args)) {
                "Each tool in this call needs its tool_slug (from COMPOSIO_SEARCH_TOOLS), so AURA can check it against the apps the user turned off. Call again with the slugs."
            } else {
                "The user turned $app off for AURA on the Connectors page. Tell them; it can be turned back on there."
            }
            return SourceResult(why, isError = true)
        }
        val result = callDirect(tool, args)
        if (tool == ComposioAccounts.MANAGE && !result.isError) {
            apps.filter { ComposioAccounts.parse(result.text, it) == ComposioLink.Active }.toSet().takeIf { it.isNotEmpty() }?.let(onActive)
        }
        return result
    }

    /**
     * Calls the server's own tool [tool] (no id prefix), pinned or not.
     * - Contract: for calls the user started on a settings page, never for the model's.
     */
    suspend fun callDirect(tool: String, args: JsonObject): SourceResult {
        val result = connected { it.callTool(name = tool, arguments = args) }
        return SourceResult(
            text = result?.content.orEmpty().filterIsInstance<TextContent>().joinToString("\n") { it.text.orEmpty() },
            isError = result?.isError == true,
        )
    }

    private suspend fun <T> connected(call: suspend (Client) -> T): T {
        secret = token()
        return connection.use(call)
    }

    private suspend fun open(): Client {
        val transport = http.mcpStreamableHttpTransport(config.url, requestBuilder = {
            val secret = secret
            if (!secret.isNullOrBlank()) {
                val name = config.keyHeader?.takeIf { it.isNotBlank() }
                if (name == null) header("Authorization", "Bearer $secret") else header(name, secret)
            }
        })
        return Client(clientInfo = Implementation(name = "aura-agentcore", version = "1")).also { it.connect(transport) }
    }

    override suspend fun close() {
        connection.closeNow()
        runCatching { http.close() }
    }

    internal companion object {
        /** A turn waits this long for a connector's tool list, at most. */
        const val LIST_TIMEOUT_MS = 10_000L
        const val RETRY_AFTER_MS = 5 * 60_000L

        /** A connector's description is third-party text in the prompt; keep it short. */
        const val MAX_DESCRIPTION_CHARS = 600
    }
}

/**
 * Pins a connector's tool definitions to what the user approved.
 *
 * - Why: a server can change a tool's description after approval and so put new instructions in
 *   front of the model. A changed fingerprint hides the tool until the user looks again.
 * - Contract: pure.
 */
object ConnectorPins {
    fun fingerprint(name: String, description: String, schema: String): String =
        MessageDigest.getInstance("SHA-256").digest("$name\n$description\n$schema".toByteArray())
            .joinToString("") { "%02x".format(it) }

    /** Names in [current] whose fingerprint equals the approved one. */
    fun approved(current: Map<String, String>, approved: Map<String, String>): Set<String> =
        current.filter { (name, print) -> approved[name] == print }.keys

    /** Names that are new or changed since approval, for the Settings screen to show. */
    fun needsReview(current: Map<String, String>, approved: Map<String, String>): Set<String> =
        current.keys - approved(current, approved)
}

/**
 * The connectors the user added, and the live tool sources built from them.
 *
 * - Contract: [add] connects once and pins every tool the server lists at that moment; that is
 *   the user's approval. A tool that is new or changed afterwards stays hidden until the
 *   connector is added again.
 * - Reads/Writes: key [KEY] in the prefs file passed in (a JSON list of [ConnectorConfig]);
 *   `connector_apps_<id>` there, the apps signed in through a connector, and
 *   `connector_apps_off_<id>`, the apps the user turned off (string sets);
 *   tokens in `ProviderKeyStore` under `connector_<id>`, never in the JSON.
 * - Fails: [add] returns the reason as a failure and saves nothing.
 */
class ConnectorStore(
    private val prefs: SharedPreferences,
    private val keys: ProviderKeyStore,
    /** The OAuth access token for a connector with [ConnectorConfig.oauth]; null when signed out. */
    private val oauthToken: suspend (id: String) -> String? = { null },
) {
    private val serializer = ListSerializer(ConnectorConfig.serializer())

    @Volatile
    private var live: List<ConnectorToolSource> = configs().map(::source)

    fun configs(): List<ConnectorConfig> =
        runCatching { Json.decodeFromString(serializer, prefs.getString(KEY, null) ?: "[]") }.getOrDefault(emptyList())

    fun sources(): List<ToolSource> = live

    /** Returns how many tools were approved. */
    suspend fun add(name: String, url: String, token: String?, keyHeader: String? = null, oauth: Boolean = false): Result<Int> = try {
        val id = name.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').take(MAX_ID)
        require(id.isNotEmpty() && id !in RESERVED) { "Pick a different name." }
        require(url.startsWith("https://")) { "The address must start with https://" }
        val header = keyHeader?.trim()?.takeIf { it.isNotEmpty() }
        require(header == null || header.matches(Regex("[A-Za-z0-9-]{1,64}"))) { "A header name is letters, digits and hyphens." }
        val probe = ConnectorToolSource(ConnectorConfig(id, name.trim(), url.trim(), keyHeader = header, oauth = oauth), token = { if (oauth) oauthToken(id) else token })
        val pins = try {
            probe.fingerprints()
        } finally {
            probe.close()
        }
        require(pins.isNotEmpty()) { "The server listed no tools. Check the address and the token." }
        if (token.isNullOrBlank()) keys.clearKey(keyFor(id)) else keys.setKey(keyFor(id), token)
        save(configs().filterNot { it.id == id } + ConnectorConfig(id, name.trim(), url.trim(), pins, header, oauth))
        Result.success(pins.size)
    } catch (e: Exception) {
        rethrowIfCancelled(e)
        Result.failure(e)
    }

    /**
     * How many of connector [id]'s tools are new or changed since the user approved them; 0 when it
     * cannot be reached.
     */
    suspend fun changedTools(id: String): Int {
        val config = configs().firstOrNull { it.id == id } ?: return 0
        return try {
            ConnectorPins.needsReview(fingerprintsOf(config), config.approvedTools).size
        } catch (e: Exception) {
            rethrowIfCancelled(e)
            0
        }
    }

    /**
     * Approves connector [id]'s tools exactly as the server lists them now, the same approval as
     * adding it again. The live source is rebuilt, so the agent sees them from its next turn.
     */
    suspend fun approveCurrent(id: String) {
        val config = configs().firstOrNull { it.id == id } ?: return
        val pins = fingerprintsOf(config)
        if (pins.isEmpty()) return
        save(configs().map { if (it.id == id) it.copy(approvedTools = pins) else it })
    }

    private suspend fun fingerprintsOf(config: ConnectorConfig): Map<String, String> {
        val probe = source(config)
        return try {
            probe.fingerprints()
        } finally {
            probe.close()
        }
    }

    suspend fun remove(id: String) {
        keys.clearKey(keyFor(id))
        prefs.edit().remove(appsKey(id)).remove(offKey(id)).apply()
        save(configs().filterNot { it.id == id })
    }

    /** Runs [tool] on connector [id] for a settings page; see [ConnectorToolSource.callDirect]. */
    suspend fun callDirect(id: String, tool: String, args: JsonObject): SourceResult =
        live.firstOrNull { it.id == id }?.callDirect(tool, args) ?: error("No connector named $id.")

    /** Apps signed in through connector [id] (Composio toolkit slugs), as last checked. */
    fun signedInApps(id: String): Set<String> = prefs.getStringSet(appsKey(id), null)?.toSet().orEmpty()

    fun setSignedInApps(id: String, apps: Set<String>) {
        prefs.edit().putStringSet(appsKey(id), apps.toSet()).apply()
    }

    /** Apps the user turned off for connector [id]; their calls are refused. */
    fun offApps(id: String): Set<String> = prefs.getStringSet(offKey(id), null)?.toSet().orEmpty()

    fun setOffApps(id: String, apps: Set<String>) {
        prefs.edit().putStringSet(offKey(id), apps.toSet()).apply()
    }

    private fun appsKey(id: String) = "connector_apps_$id"

    private fun offKey(id: String) = "connector_apps_off_$id"

    private suspend fun save(configs: List<ConnectorConfig>) {
        prefs.edit().putString(KEY, Json.encodeToString(serializer, configs)).apply()
        val old = live
        live = configs.map(::source)
        old.forEach { it.close() }
    }

    private fun source(config: ConnectorConfig) = ConnectorToolSource(
        config,
        token = { if (config.oauth) oauthToken(config.id) else keys.getKey(keyFor(config.id)) },
        turnedOff = { offApps(config.id) },
        onActive = { found -> setSignedInApps(config.id, signedInApps(config.id) + (found - offApps(config.id))) },
    )

    private fun keyFor(id: String) = "connector_$id"

    private companion object {
        const val KEY = "connectors"
        const val MAX_ID = 20

        /** Toolset and source names a connector must not take. */
        val RESERVED = setOf(ToolHub.CORE, ToolHub.SCREEN, "phone", "browser", "native", "control")
    }
}
