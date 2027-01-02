package com.aura.desktop

import com.aura.aura_ui.agentcore.PhoneTools
import com.aura.aura_ui.agentcore.SourceResult
import com.aura.aura_ui.agentcore.ToolSource
import com.aura.aura_ui.agentcore.ToolSpec
import com.aura.aura_ui.agentcore.TurnState
import com.aura.aura_ui.agentcore.answerWithin
import com.aura.mcp.cache.FrontApp
import com.aura.mcp.cache.ScreenControl
import com.aura.mcp.cache.ScreenControlsJson
import com.aura.mcp.cache.ScreenFacts
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.sse.SSE
import io.modelcontextprotocol.kotlin.sdk.client.Client
import io.modelcontextprotocol.kotlin.sdk.client.mcpStreamableHttpTransport
import io.modelcontextprotocol.kotlin.sdk.shared.RequestOptions
import io.modelcontextprotocol.kotlin.sdk.types.CallToolRequest
import io.modelcontextprotocol.kotlin.sdk.types.CallToolRequestParams
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.ImageContent
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.RequestMeta
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/**
 * The phone's tools, reached through the `aura-mcp-connect` bridge on this computer.
 *
 * - Contract: lists the tools the phone lets this computer use, in the shape the Android app gives them
 *   ([PhoneTools]). Every call asks for what is on the screen ([ScreenControlsJson]), so `ToolHub` judges a press
 *   here as it does on the phone. The phone's own rules (paused, sensitive apps, trusted
 *   devices) run on the phone and still apply.
 * - Fails: with no bridge or no phone, [list] throws and the hub shows no phone tools. A call that
 *   breaks is never repeated: the tap may have happened. The next call opens a new connection.
 */
class BridgePhoneSource(private val bridgeUrl: String) : ToolSource {
    override val id: String = "phone"

    private val http by lazy {
        // A look with the vision model, or a wait for the screen, is slower than OkHttp's 10 seconds.
        // Windows takes two seconds to say that nothing listens on a local port; a bridge that is there answers at once.
        // OkHttp sends a request again by itself when the line drops, and the first tap may have happened.
        HttpClient(OkHttp) {
            install(SSE)
            engine { config { retryOnConnectionFailure(false); connectTimeout(CONNECT_MS, TimeUnit.MILLISECONDS); readTimeout(CALL_MINUTES, TimeUnit.MINUTES) } }
        }
    }
    private val connecting = Mutex()
    private var client: Client? = null

    /** What the phone said after the last call that worked; null when it said nothing (an older app). */
    @Volatile
    private var facts: ScreenFacts? = NOTHING_SEEN

    /** True when the last [list] found the phone. */
    @Volatile
    var isConnected: Boolean = false
        private set

    /** The app in front after the last call; null when unknown. */
    val frontApp: FrontApp? get() = facts?.app

    /** Everything on the last look, empty before the first; null when the phone does not say. */
    fun controls(): List<ScreenControl>? = facts?.controls

    /** The som_ids carrying [label], interactive ones when any match, as `PerceptionCache.idsFor` finds them. */
    fun idsFor(label: String): List<Int> {
        fun norm(s: String) = s.trim().lowercase().replace(Regex("\\s+"), " ")
        val hits = controls().orEmpty().filter { it.named && norm(it.line) == norm(label) }
        return hits.filter { it.interactive }.ifEmpty { hits }.map { it.somId }
    }

    fun labelAt(somId: Int): String? = controls()?.firstOrNull { it.somId == somId && it.named }?.line

    override suspend fun list(): List<ToolSpec> {
        isConnected = false
        val hadConnection = connecting.withLock { client != null }
        val tools = withTimeout(LIST_TIMEOUT_MS) {
            try {
                connected { it.listTools() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!hadConnection) throw e
                // A bridge that restarted no longer knows the old connection. Asking twice is safe here.
                connected { it.listTools() }
            }
        }.tools
        return tools.mapNotNull(PhoneTools::spec).also { isConnected = it.isNotEmpty() }
    }

    override suspend fun call(name: String, args: JsonObject, turn: TurnState): SourceResult {
        val request = CallToolRequest(CallToolRequestParams(name = name, arguments = args, meta = RequestMeta(JsonObject(mapOf(ScreenControlsJson.KEY to JsonPrimitive(true))))))
        val result = connected { client -> answerWithin(CALL_MINUTES * 60_000, "The phone") { client.callTool(request, RequestOptions(timeout = CALL_MINUTES.minutes)) } }
        if (result.isError != true) facts = factsAfter(result)
        return SourceResult(
            text = result.content.filterIsInstance<TextContent>().joinToString("\n") { it.text },
            isError = result.isError == true,
            imagePng = result.content.filterIsInstance<ImageContent>().firstOrNull()?.let { runCatching { Base64.getDecoder().decode(it.data) }.getOrNull() },
        )
    }

    /** A call that did not look leaves the controls as they were: they are still what the som_ids mean. */
    private fun factsAfter(result: CallToolResult): ScreenFacts? {
        val told = result.meta?.get(ScreenControlsJson.KEY)?.let { runCatching { it.jsonObject }.getOrNull() }?.let(ScreenControlsJson::decode) ?: return null
        return told.copy(controls = told.controls ?: facts?.controls.orEmpty())
    }

    private suspend fun <T> connected(call: suspend (Client) -> T): T {
        val current = connecting.withLock {
            client ?: answerWithin(LIST_TIMEOUT_MS, "The phone") {
                Client(clientInfo = Implementation(name = "aura-desktop", version = "1")).also { it.connect(http.mcpStreamableHttpTransport("$bridgeUrl/mcp")) }
            }.also { client = it }
        }
        return try {
            call(current)
        } catch (e: Exception) {
            // A stopped call says nothing about the line; anything else gets a new one next time.
            if (e !is CancellationException || !isConnected) withContext(NonCancellable) { drop(current) }
            throw e
        }
    }

    private suspend fun drop(broken: Client) = connecting.withLock {
        if (client === broken) client = null
        runCatching { broken.close() }
        Unit
    }

    override suspend fun close() {
        connecting.withLock { client.also { client = null } }?.let { runCatching { it.close() } }
        runCatching { http.close() }
    }

    private companion object {
        val NOTHING_SEEN = ScreenFacts(app = null, controls = emptyList())
        const val LIST_TIMEOUT_MS = 10_000L
        const val CALL_MINUTES = 2L
        const val CONNECT_MS = 500L
    }
}
