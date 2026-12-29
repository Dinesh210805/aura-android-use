package com.aura.aura_ui.agentcore

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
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
import com.aura.aura_ui.mcp.bridge.TavilyKeyStore
import com.aura.aura_ui.data.preferences.ReadScreenImageStore
import com.aura.aura_ui.services.ControlLockStore
import com.aura.mcp.bridge.BBox
import com.aura.mcp.bridge.CaptureResult
import com.aura.mcp.cache.ScreenControl
import com.aura.mcp.server.ActionGuard
import com.aura.mcp.server.InProcessMcpHandle
import com.aura.mcp.server.InProcessMcpServer
import com.aura.mcp.server.SensitivePolicy
import com.aura.mcp.tools.ScreenRead
import com.aura.mcp.tools.ScreenSnapshot
import io.modelcontextprotocol.kotlin.sdk.client.Client
import io.modelcontextprotocol.kotlin.sdk.types.ImageContent
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/**
 * The phone's tools, from the in-process MCP server in `:mcp-server`.
 *
 * - Contract: lists and calls, and looks things up on the last screen read. What a tool is and how
 *   risky it is comes from [PhoneTools]; what to do about the risk is [Approvals]'s job.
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
        connected().listTools()?.tools.orEmpty().mapNotNull(PhoneTools::spec)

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
                webSearchBridge = AppWebSearchBridge(TavilyKeyStore(app)::getApiKey),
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
        private const val SHOT_WIDTH = 540
        private const val SHOT_QUALITY = 72
        private const val SHOT_TIMEOUT_MS = 1_500L

        /** Stands in for a sensitive app's screen in the screen history; nothing else of it is kept. */
        const val HIDDEN_SCREEN = "(hidden app: not recorded)"
    }
}
