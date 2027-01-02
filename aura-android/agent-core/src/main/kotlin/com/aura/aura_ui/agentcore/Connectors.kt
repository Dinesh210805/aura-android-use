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
import io.modelcontextprotocol.kotlin.sdk.shared.RequestOptions
import io.modelcontextprotocol.kotlin.sdk.types.CallToolRequest
import io.modelcontextprotocol.kotlin.sdk.types.CallToolRequestParams
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.ContentBlock
import io.modelcontextprotocol.kotlin.sdk.types.EmbeddedResource
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.ListToolsRequest
import io.modelcontextprotocol.kotlin.sdk.types.PaginatedRequestParams
import io.modelcontextprotocol.kotlin.sdk.types.ResourceLink
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import io.modelcontextprotocol.kotlin.sdk.types.TextResourceContents
import io.modelcontextprotocol.kotlin.sdk.types.Tool
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.minutes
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
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient

/**
 * Waits for an MCP server at most [ms].
 * - Contract: call it inside the code that drops a broken connection, so the silent one is dropped. The
 *   error tells the model that an action may have happened.
 * - Why: the MCP client's own timeout does not fire when a server ends its answer without a result.
 */
suspend fun <T : Any> answerWithin(ms: Long, server: String, ask: suspend () -> T): T = withTimeoutOrNull(ms) { ask() }
    ?: throw IOException("$server did not answer. If this was an action it may have happened anyway: check before you repeat it.")

/**
 * Makes this client send each request one time only, for servers where a request is an action.
 * - Why: OkHttp sends a request again when the line drops, and the first may have run. Without that, a kept
 *   connection is a trap: a server closes an idle one unannounced (Node after five seconds), and the
 *   next request on it fails. So every request gets a connection of its own.
 */
fun OkHttpClient.Builder.sendsOnce(): OkHttpClient.Builder = retryOnConnectionFailure(false).connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS))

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
 *   prefixed with the connector id, so two connectors cannot collide, and are names every provider takes ([ToolNames]).
 * - Fails: [list] throws when the server is unreachable, rejects the token or takes longer than
 *   [LIST_TIMEOUT_MS]; `ToolHub.refresh` treats that as no tools. It is then left alone for
 *   [RETRY_AFTER_MS], so a dead server does not hold up every turn. A call throws after [CALL_MINUTES].
 *   A lost connection is opened again ([Reconnecting]).
 * - Reads/Writes: network host [ConnectorConfig.url] only.
 */
class ConnectorToolSource(
    private val config: ConnectorConfig,
    /**
     * Read before every request, so a refreshed OAuth token is picked up. `rejected` is the token the server
     * has just refused, or null: that one must not come back.
     */
    private val token: suspend (rejected: String?) -> String?,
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
    private val http by lazy {
        HttpClient(OkHttp) {
            install(io.ktor.client.plugins.sse.SSE)
            engine { config { sendsOnce(); readTimeout(CALL_MINUTES, TimeUnit.MINUTES) } }
        }
    }

    /** 404 is how a server says it no longer knows this session: by the MCP spec nothing ran. */
    private val connection = Reconnecting(::open, { it.close() }) { it is StreamableHttpError && it.code == 404 }

    @Volatile
    private var secret: String? = null

    @Volatile
    private var specs: List<ToolSpec>? = null

    private val names = ToolNames(config.id)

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

    /** Every tool the server lists now. Throws when it cannot be reached, or after [LIST_TIMEOUT_MS]. */
    suspend fun offered(): List<Tool> = withTimeoutOrNull(LIST_TIMEOUT_MS) { connected(::allPages) } ?: run {
        connection.closeNow()
        error("${config.displayName} took too long to answer.")
    }

    /** A server may cut its list into pages. One that never ends its list is read up to [MAX_PAGES]. */
    private suspend fun allPages(client: Client): List<Tool> {
        val tools = mutableListOf<Tool>()
        val seen = mutableSetOf<String>()
        var cursor: String? = null
        do {
            val page = client.listTools(ListToolsRequest(PaginatedRequestParams(cursor)))
            tools += page.tools
            cursor = page.nextCursor
        } while (cursor != null && seen.add(cursor) && seen.size < MAX_PAGES)
        return tools.distinctBy { it.name }
    }

    /**
     * - Contract: asks the server once per process and keeps the answer. A server that failed is asked
     *   again only after [RETRY_AFTER_MS].
     */
    override suspend fun list(): List<ToolSpec> {
        specs?.let { return it }
        check(now() >= retryAtMs) { "${config.displayName} did not answer a moment ago." }
        return try {
            fetch().also { specs = it }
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
                    name = names.of(tool.name),
                    description = ContextAssembler.wholeText(ContextAssembler.clamp(parsed.description, MAX_DESCRIPTION_CHARS)),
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
                serverName = tool.name,
            )
        }
    }

    override suspend fun call(name: String, args: JsonObject, turn: TurnState): SourceResult {
        val tool = names.serverName(name)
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
        val request = CallToolRequest(CallToolRequestParams(name = tool, arguments = args))
        val result = connected { client ->
            answerWithin(CALL_MINUTES * 60_000, config.displayName) { client.callTool(request, RequestOptions(timeout = CALL_MINUTES.minutes)) }
        }
        return SourceResult(resultText(result), isError = result.isError == true)
    }

    /** A server may refuse a token before its time is up. A refused request ran nothing, so it is sent again with a new one. */
    private suspend fun <T> connected(call: suspend (Client) -> T): T {
        val sent = token(null)
        secret = sent
        return try {
            connection.use(call)
        } catch (e: Exception) {
            if (!config.oauth || sent == null || !refused(e)) throw e
            secret = token(sent) ?: throw e
            connection.use(call)
        }
    }

    private fun refused(e: Exception): Boolean = generateSequence<Throwable>(e) { it.cause }.take(MAX_CAUSES).any { it is StreamableHttpError && it.code == 401 }

    private suspend fun open(): Client {
        val transport = http.mcpStreamableHttpTransport(config.url, requestBuilder = {
            val secret = secret
            if (!secret.isNullOrBlank()) {
                val name = config.keyHeader?.takeIf { it.isNotBlank() }
                if (name == null) header("Authorization", "Bearer $secret") else header(name, secret)
            }
        })
        return answerWithin(LIST_TIMEOUT_MS, config.displayName) {
            Client(clientInfo = Implementation(name = "aura-agentcore", version = "1")).also { it.connect(transport) }
        }
    }

    override suspend fun close() {
        connection.closeNow()
        runCatching { http.close() }
    }

    internal companion object {
        /** A turn waits this long for a connector's tool list, and for a connection, at most. */
        const val LIST_TIMEOUT_MS = 10_000L

        /** A real action can be slow (a report, an upload). */
        const val CALL_MINUTES = 2L
        const val RETRY_AFTER_MS = 5 * 60_000L

        /** A connector's description is third-party text in the prompt; keep it short. */
        const val MAX_DESCRIPTION_CHARS = 600
        private const val MAX_PAGES = 50
        private const val MAX_CAUSES = 4
    }
}

/**
 * The names a connector's tools have for the model, and back.
 * - Contract: a name every provider takes is the id, `__` and the server's name. In another name the
 *   characters a provider refuses become `_`, and a hash of the server's name keeps two such names apart.
 *   The same name always gives the same answer.
 * - Why: providers refuse the whole request when one tool's name is not [LEGAL].
 */
internal class ToolNames(private val id: String) {
    private val serverNames = ConcurrentHashMap<String, String>()

    fun of(tool: String): String {
        val plain = "${id}__$tool"
        val name = if (LEGAL.matches(plain)) plain else "${plain.replace(REFUSED, "_").take(MAX - HASH_CHARS - 1)}_${hash(tool)}"
        serverNames[name] = tool
        return name
    }

    fun serverName(name: String): String = serverNames[name] ?: name.removePrefix("${id}__")

    private fun hash(tool: String) = ConnectorPins.fingerprint(tool, "", "").take(HASH_CHARS)

    private companion object {
        const val MAX = 64
        const val HASH_CHARS = 8
        val LEGAL = Regex("[a-zA-Z0-9_-]{1,$MAX}")
        val REFUSED = Regex("[^a-zA-Z0-9_-]")
    }
}

/** What a connector's answer says to the model. Never empty for an answer that held something: it then names the kind. */
internal fun resultText(result: CallToolResult): String {
    val said = result.content.mapNotNull(::textOf).joinToString("\n")
    if (said.isNotBlank()) return said
    result.structuredContent?.let { return it.toString() }
    val kinds = result.content.filterNot { it is TextContent }.map { it.type.value.replace('_', ' ') }.distinct()
    return if (kinds.isEmpty()) said else "[The service answered with ${kinds.joinToString(" and ")} content, which AURA cannot read.]"
}

private fun textOf(part: ContentBlock): String? = when (part) {
    is TextContent -> part.text
    is EmbeddedResource -> (part.resource as? TextResourceContents)?.text
    is ResourceLink -> "${part.name}: ${part.uri}"
    else -> null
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
    /** The OAuth access token for a connector with [ConnectorConfig.oauth] at `url`, never `rejected`; null when signed out. */
    private val oauthToken: suspend (id: String, url: String, rejected: String?) -> String? = { _, _, _ -> null },
) {
    private val serializer = ListSerializer(ConnectorConfig.serializer())

    @Volatile
    private var live: List<ConnectorToolSource> = configs().map(::source)

    fun configs(): List<ConnectorConfig> =
        runCatching { Json.decodeFromString(serializer, prefs.getString(KEY, null) ?: "[]") }.getOrDefault(emptyList())

    fun sources(): List<ToolSource> = live

    /** Returns how many tools were approved. */
    suspend fun add(name: String, url: String, token: String?, keyHeader: String? = null, oauth: Boolean = false): Result<Int> = try {
        val id = requireNotNull(idFor(name)) { "Pick a different name." }
        require(url.startsWith("https://")) { "The address must start with https://" }
        val header = keyHeader?.trim()?.takeIf { it.isNotEmpty() }
        require(header == null || header.matches(Regex("[A-Za-z0-9-]{1,64}"))) { "A header name is letters, digits and hyphens." }
        val probe = ConnectorToolSource(ConnectorConfig(id, name.trim(), url.trim(), keyHeader = header, oauth = oauth), token = { rejected -> if (oauth) oauthToken(id, url.trim(), rejected) else token })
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
        token = { rejected -> secretFor(config, rejected) },
        turnedOff = { offApps(config.id) },
        onActive = { found -> setSignedInApps(config.id, signedInApps(config.id) + (found - offApps(config.id))) },
        onLearned = { learn(config.id, it) },
    )

    /**
     * The secret for [config], only while that is still the saved connector of its id.
     * - Why: another open AURA may have replaced it by a service at another address, whose key this one must not see.
     */
    private suspend fun secretFor(config: ConnectorConfig, rejected: String?): String? = when {
        configs().none { it.id == config.id && it.url == config.url } -> null
        config.oauth -> oauthToken(config.id, config.url, rejected)
        else -> keys.getKey(keyFor(config.id))
    }

    private fun keyFor(id: String) = "connector_$id"

    companion object {
        private const val KEY = "connectors"
        private const val MAX_ID = 20

        /** Toolset and source names a connector must not take. */
        private val RESERVED = setOf(ToolHub.CORE, ToolHub.SCREEN, "phone", "browser", "native", "control")

        /**
         * The id of a connector the user calls [name], or null when it cannot have that name.
         * - Contract: an id gives itself back. A sign-in saves its token under this id before [add] knows the service.
         */
        fun idFor(name: String): String? =
            name.lowercase().replace(Regex("[^a-z0-9]+"), "_").trimStart('_').take(MAX_ID).trimEnd('_').takeIf { it.isNotEmpty() && it !in RESERVED }

        /** The name shown for a connector added by signing in, when only its [id] is known. */
        fun nameOf(id: String): String = id.replace('_', ' ').replaceFirstChar(Char::uppercase)
    }
}
