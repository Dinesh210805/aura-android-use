package com.aura.aura_ui.agentcore

import ai.koog.agents.core.tools.ToolDescriptor
import com.aura.aura_ui.agent.mcpbridge.McpToolSchemaParser
import com.aura.aura_ui.mcp.bridge.ProviderKeyStore
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.request.header
import io.modelcontextprotocol.kotlin.sdk.client.Client
import io.modelcontextprotocol.kotlin.sdk.client.StreamableHttpError
import io.modelcontextprotocol.kotlin.sdk.client.mcpStreamableHttpTransport
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import io.modelcontextprotocol.kotlin.sdk.types.Tool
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
import com.aura.aura_ui.KeyValueStore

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
    /** Tool name to its approved definition as JSON; see [ConnectorDefinitions]. */
    val definitions: Map<String, String> = emptyMap(),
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
 * - Contract: only tools the user approved are listed, in the words they approved
 *   ([ConnectorDefinitions]); the rest stay hidden until allowed in Settings, and [trouble] says so. Tool names are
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
    /** Hears definitions that match an approval made before they were stored. */
    private val onLearned: (Map<String, String>) -> Unit = {},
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

    @Volatile
    private var waiting = 0

    override val label: String = config.displayName

    override val trouble: String?
        get() = when {
            retryAtMs > 0 && specs == null -> "not answering now; AURA tries again by itself"
            waiting > 0 -> "$waiting ${if (waiting == 1) "tool" else "tools"} changed and cannot be used until the user taps Allow on AURA's Connectors page"
            else -> null
        }

    /** Every tool the server lists now. Throws when it cannot be reached. */
    suspend fun offered(): List<Tool> = connected { it.listTools() }?.tools.orEmpty()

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
        val usable = ConnectorDefinitions.usable(offered(), config)
        waiting = usable.waiting
        if (usable.learned.isNotEmpty()) onLearned(usable.learned)
        return usable.tools.map { tool ->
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
                "Each tool in this call needs its tool_slug, so AURA can check it against the apps the user turned off. Call again with the slugs."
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
 *   front of the model. A changed fingerprint means the live text must not reach it.
 * - Contract: pure.
 */
object ConnectorPins {
    fun fingerprint(tool: Tool): String = fingerprint(tool.name, tool.description.orEmpty(), tool.inputSchema.toString())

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
 *   the user's approval. What a later change means for a tool is [ConnectorDefinitions]'s rule.
 * - Reads/Writes: key [KEY] in the prefs file passed in (a JSON list of [ConnectorConfig]);
 *   `connector_apps_<id>` there, the apps signed in through a connector, and
 *   `connector_apps_off_<id>`, the apps the user turned off (string sets);
 *   tokens in `ProviderKeyStore` under `connector_<id>`, never in the JSON.
 * - Fails: [add] returns the reason as a failure and saves nothing.
 */
class ConnectorStore(
    private val prefs: KeyValueStore,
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
        val offered = try {
            probe.offered()
        } finally {
            probe.close()
        }
        require(offered.isNotEmpty()) { "The server listed no tools. Check the address and the token." }
        if (token.isNullOrBlank()) keys.clearKey(keyFor(id)) else keys.setKey(keyFor(id), token)
        save(configs().filterNot { it.id == id } + approving(ConnectorConfig(id, name.trim(), url.trim(), keyHeader = header, oauth = oauth), offered))
        Result.success(offered.size)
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
            ConnectorPins.needsReview(offeredBy(config).associate { it.name to ConnectorPins.fingerprint(it) }, config.approvedTools).size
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
        val offered = offeredBy(config)
        if (offered.isEmpty()) return
        save(configs().map { if (it.id == id) approving(it, offered) else it })
    }

    private fun approving(config: ConnectorConfig, offered: List<Tool>) = config.copy(
        approvedTools = offered.associate { it.name to ConnectorPins.fingerprint(it) },
        definitions = offered.associate { it.name to ConnectorDefinitions.of(it) },
    )

    /** Stores definitions beside the approval they match. The live source has them already. */
    private fun learn(id: String, found: Map<String, String>) = synchronized(this) {
        write(configs().map { if (it.id == id) it.copy(definitions = it.definitions + found) else it })
    }

    private suspend fun offeredBy(config: ConnectorConfig): List<Tool> {
        val probe = source(config)
        return try {
            probe.offered()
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

    /** The apps signed in through connector [id] and not turned off, by name; `ToolHub`'s `toolsetApps`. */
    fun appNames(id: String): List<String> = (signedInApps(id) - offApps(id)).sorted().map(ToolFace::serviceName)

    private fun appsKey(id: String) = "connector_apps_$id"

    private fun offKey(id: String) = "connector_apps_off_$id"

    private suspend fun save(configs: List<ConnectorConfig>) {
        write(configs)
        val old = live
        live = configs.map(::source)
        old.forEach { it.close() }
    }

    private fun write(configs: List<ConnectorConfig>) = prefs.edit().putString(KEY, Json.encodeToString(serializer, configs)).apply()

    private fun source(config: ConnectorConfig) = ConnectorToolSource(
        config,
        token = { if (config.oauth) oauthToken(config.id) else keys.getKey(keyFor(config.id)) },
        turnedOff = { offApps(config.id) },
        onActive = { found -> setSignedInApps(config.id, signedInApps(config.id) + (found - offApps(config.id))) },
        onLearned = { learn(config.id, it) },
    )

    private fun keyFor(id: String) = "connector_$id"

    private companion object {
        const val KEY = "connectors"
        const val MAX_ID = 20

        /** Toolset and source names a connector must not take. */
        val RESERVED = setOf(ToolHub.CORE, ToolHub.SCREEN, "phone", "browser", "native", "control")
    }
}
