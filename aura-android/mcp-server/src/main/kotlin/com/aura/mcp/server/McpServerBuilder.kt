package com.aura.mcp.server

import com.aura.mcp.bridge.ContactsBridge
import com.aura.mcp.bridge.DeepLinkBridge
import com.aura.mcp.bridge.FilesBridge
import com.aura.mcp.bridge.DeviceBridge
import com.aura.mcp.bridge.LearningsGateway
import com.aura.mcp.bridge.McpAuditLogger
import com.aura.mcp.bridge.NoOpLearningsGateway
import com.aura.mcp.bridge.MediaBridge
import com.aura.mcp.bridge.NoOpSessionLogSink
import com.aura.mcp.bridge.NotificationBridge
import com.aura.mcp.bridge.PerceptionBridge
import com.aura.mcp.bridge.ScreenshotBridge
import com.aura.mcp.bridge.SessionLogSink
import com.aura.mcp.bridge.SystemIntentBridge
import com.aura.mcp.bridge.ToolPhaseSink
import com.aura.mcp.bridge.UiTreeBridge
import com.aura.mcp.bridge.BrowserBridge
import com.aura.mcp.bridge.WebSearchBridge
import com.aura.mcp.cache.PerceptionCache
import com.aura.mcp.tools.registerAppTools
import com.aura.mcp.tools.registerDeepLinkTools
import com.aura.mcp.tools.registerDeviceTools
import com.aura.mcp.tools.registerAskUserTool
import com.aura.mcp.tools.registerEndSessionTool
import com.aura.mcp.tools.registerGestureTools
import com.aura.mcp.tools.registerKeyTools
import com.aura.mcp.tools.registerMediaTools
import com.aura.mcp.tools.registerNotificationTools
import com.aura.mcp.tools.registerContactTools
import com.aura.mcp.tools.registerFileTools
import com.aura.mcp.tools.registerPerceiveScreenTool
import com.aura.mcp.tools.registerPerceptionTools
import com.aura.mcp.tools.registerReadScreenTool
import com.aura.mcp.tools.registerStepTools
import com.aura.mcp.tools.registerTextTools
import com.aura.mcp.tools.registerSystemIntentTool
import com.aura.mcp.tools.registerVerifyActionTool
import com.aura.mcp.tools.registerWaitForTool
import com.aura.mcp.tools.registerBrowserTools
import com.aura.mcp.tools.registerWebSearchTool
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.server.ServerOptions
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.ServerCapabilities

/**
 * Pure factory for the MCP [Server] instance.
 *
 * Kept separate from [com.aura.mcp.McpServerController] so future bridge-wiring
 * tests can construct the same server without spinning up a Ktor engine.
 */
internal object McpServerBuilder {

    fun build(
        serverName: String,
        version: String,
        deviceBridge: DeviceBridge,
        screenshotBridge: ScreenshotBridge,
        uiTreeBridge: UiTreeBridge,
        perceptionBridge: PerceptionBridge,
        webSearchBridge: WebSearchBridge,
        deepLinkBridge: DeepLinkBridge,
        notificationBridge: NotificationBridge,
        mediaBridge: MediaBridge,
        systemIntentBridge: SystemIntentBridge,
        // Nullable: hosts without contact resolution simply don't register the
        // resolve_contact tool (the agent then routes via the Contacts app UI).
        contactsBridge: ContactsBridge? = null,
        filesBridge: FilesBridge? = null,
        // Nullable for the same reason: a host with no browser surface simply
        // doesn't register the browser_* family rather than registering tools
        // that always fail.
        browserBridge: BrowserBridge? = null,
        auditLogger: McpAuditLogger,
        // Nullable, default null = "leave the installed sink alone". `phaseSink` is a
        // process-global, and TWO servers are built per process (the external WebRTC
        // server AND the agent's in-process server). The in-process build omits this arg,
        // so it must NOT reset the sink the external server installed — otherwise the
        // status-bar verb freezes during every on-device agent run. See
        // ToolPhaseSinkPreservationTest.
        toolPhaseSink: ToolPhaseSink? = null,
        sessionLogSink: SessionLogSink = NoOpSessionLogSink,
        // Spec 2026-07-17 — two-way shared memory; NoOp = pre-seam behavior.
        learningsGateway: LearningsGateway = NoOpLearningsGateway,
        /** Spec 2026-09-23 — per-call gate/post trail for the host's run log. */
        trailSink: ToolTrailSink = ToolTrailSink.NOOP,
        /** Wasted-turn guard for this server; pass one in to read its counters afterwards. */
        actionGuard: ActionGuard = ActionGuard(),
        /**
         * Registers `run_steps`. Off for every real server.
         * - Why: models put client-side tools such as `mark_step` in the batch, and each refusal
         *   costs a full model turn. The tests keep it on so the code stays covered.
         * - Change together: to offer it again, also restore it in `DeferredTools.CORE`, the
         *   `how_you_work` line in [Doctrine], [McpToolCatalog.offTools] and the aura-phone skill.
         */
        runStepsEnabled: Boolean = false,
        /** The som_id numbering; passed in only by tests that must number screens the way the server does. */
        somIds: com.aura.mcp.cache.SomIds = com.aura.mcp.cache.SomIds(),
        // Spec 2026-07-17 — device skills exposed as MCP prompts (slash-commands).
        promptSkills: List<PromptSkill> = emptyList(),
        /**
         * The host app's own package name — its overlay chip animates on every
         * tool call, so its accessibility events must not count as screen
         * activity when settling (E1). Null disables the filter.
         */
        ownPackageName: String? = null,
        /**
         * Receives a lookup from a som_id on the latest screen to that element's label, once,
         * while the server is built. A host uses it to see what a gesture is about to press.
         */
        labelLookup: ((somId: Int) -> String?) -> Unit = {},
        /**
         * As [labelLookup], for the element's bounds in screen pixels. A host uses it to mark
         * the pressed element on a screenshot in its run log.
         */
        boundsLookup: ((somId: Int) -> com.aura.mcp.bridge.BBox?) -> Unit = {},
        /** As [labelLookup], the other way: the som_ids carrying a label, for a host's label-anchored steps. */
        targetLookup: ((label: String) -> List<Int>) -> Unit = {},
        /** As [labelLookup], for everything on the latest screen, for a host that judges a press before it happens. */
        controlsLookup: (() -> List<com.aura.mcp.cache.ScreenControl>) -> Unit = {},
        /**
         * Spec 2026-07-31 — control lock. Reports whether the human currently has the
         * wheel; every tool call is refused while they do.
         *
         * Null = no human to yield to (unit tests, non-device hosts). Deliberately a
         * plain lambda rather than a bridge interface: the answer is one in-memory flag,
         * and giving it a whole port would imply state this layer has no business owning.
         *
         * It must be passed to BOTH servers built in this process — the external
         * WebRTC server and the agent's in-process one. The spec's ordering is
         * `human > local agent > MCP client`, so a pause that only reached remote clients
         * would leave the on-device agent still driving, which is the wrong half.
         */
        pausedByHuman: (() -> Boolean)? = null,
        /** Whether `read_screen` attaches its annotated screenshot. Read per call, so a toggle applies at once. */
        readScreenImage: () -> Boolean = { false },
        /**
         * Spec 2026-07-31 — *arms* the control lock. Fires on every tool call.
         *
         * Pass this on the server that faces **remote** clients only. That server's call
         * traffic is the sole evidence this process has that a PC is driving the phone,
         * because a remote client has no run lifecycle to report. The agent's in-process
         * server should leave it null and announce its own run boundaries instead —
         * inferring "the local agent is busy" from its own tool calls would keep the lock
         * armed through the gaps between them, which is where the user actually picks the
         * phone up.
         *
         * Null = nothing to arm (unit tests, non-device hosts). See [DriverActivitySink].
         */
        onToolDispatched: (() -> Unit)? = null,
        /**
         * Puts a question to the person on the phone and returns their answer, for outside
         * clients' `ask_user`. Null = no `ask_user` here: AURA's own agents bring their own.
         */
        askUser: (suspend (question: String, options: List<String>) -> String)? = null,
        /** Tool groups to register; a group left out is absent from `tools/list`. See [Toolset]. */
        toolsets: Set<Toolset> = Toolset.ALL,
    ): Server {
        // Perception cache: stores som_id → (center_x, center_y) mappings from
        // the latest perceive_screen call. Allows tap
        // to resolve som_id to full-resolution coordinates server-side, avoiding
        // coordinate-mismatch errors when the model eyeballs a downscaled image.
        // The rescue probe: when a counter claims the screen is dirty, ask the screen
        // itself before invalidating som_ids. Costs one tree read, and only on the
        // dirty path — it buys back the perceives that a no-pixel WRITE tool (volume,
        // media transport) or an unrelated notification used to throw away.
        val perceptionCache = PerceptionCache(
            screenProbe = {
                val snap = uiTreeBridge.snapshot()
                if (snap.ok) snap.payloadJson else null
            },
            somIds = somIds,
        )
        labelLookup(perceptionCache::labelFor)
        boundsLookup(perceptionCache::boundsFor)
        targetLookup(perceptionCache::idsFor)
        controlsLookup(perceptionCache::controls)
        val cvMemo = com.aura.mcp.cache.CvMemo()
        // Shared "when did we last look at the screen" baseline. Written by
        // perceive_screen and by every post-action settle, so change detection always
        // compares against the most recent observation from EITHER route.
        val lastSeenScreen = com.aura.mcp.cache.LastSeenScreen()

        // Phase 9 — the live tool-phase sink drives the status-bar chip and is
        // DELIBERATELY shared across servers. Only install when the caller
        // supplies one; a null (the in-process agent server) preserves the host's
        // sink so the agent's own tool calls keep driving the verb.
        if (toolPhaseSink != null) phaseSink = toolPhaseSink
        // E1+E2 — settle-then-observe after every screen-mutating WRITE tool:
        // event-quiescence wait (no more wait_for round trips for ordinary
        // transitions) + compact post-state bundled into the gesture result.
        val postObserver = PostActionObservation.observer(
            bridge = uiTreeBridge,
            config = ScreenSettle.Config(ignoredPackages = setOfNotNull(ownPackageName)),
            // Compare against the last time the server LOOKED — which is the previous
            // gesture's settle in a multi-step chain, not the last perceive.
            lastSeen = lastSeenScreen,
        )

        // GP5+GP6 — foreground gate reads the live tree root package, only for
        // gated tools (see ForegroundGuard), on every server (external + in-process).
        val foregroundGate = ForegroundGate.fromUiTree(uiTreeBridge)

        // The handshake carries only the survival kit: clients truncate `instructions`
        // (~2 KB in Claude Code). The full playbook is the aura://guide resource.
        val server = Server(
            serverInfo = Implementation(name = serverName, version = version),
            options = ServerOptions(
                capabilities = ServerCapabilities(
                    tools = ServerCapabilities.Tools(listChanged = true),
                    // Resources (read-only context) + Prompts (workflow templates)
                    // are static — no change notifications, no subscriptions.
                    resources = ServerCapabilities.Resources(subscribe = false, listChanged = false),
                    prompts = ServerCapabilities.Prompts(listChanged = false),
                ),
            ),
            instructions = AuraInstructions.survivalKit(toolsets),
        )

        // GP1 — bind this server's sinks BEFORE any tool registration, so
        // scopedTool() captures them into each handler closure. A later build
        // (the per-run in-process server) gets its own map entry and can never
        // clobber this server's already-registered handlers. `phase` carries the
        // effective (possibly host-preserved) chip sink resolved just above.
        server.installSinks(
            ServerSinks(
                audit = auditLogger,
                phase = phaseSink,
                session = sessionLogSink,
                observer = postObserver,
                gate = foregroundGate,
                lock = pausedByHuman?.let { ControlLockGate(it) } ?: ControlLockGate.NOOP,
                driver = onToolDispatched?.let { DriverActivitySink(it) } ?: DriverActivitySink.NOOP,
                // Read fresh on every call, never snapshotted: a handoff starts and ends
                // in the middle of a run, so a captured boolean would be stale by design.
                browserHandedOff = { browserBridge?.isHandedOff == true },
                learnings = learningsGateway,
                trail = trailSink,
                guard = actionGuard,
                controls = ScreenControls(perceptionCache, deviceBridge::frontApp),
                closeKeyboard = deviceBridge::closeKeyboard,
            ),
        )

        // Device control: tap, volume, device status
        server.registerDeviceTools(deviceBridge, perceptionCache)

        // Gestures, apps and keys
        server.registerGestureTools(
            deviceBridge, perceptionCache, uiTreeBridge,
            settleConfig = ScreenSettle.Config(ignoredPackages = setOfNotNull(ownPackageName)),
            lastSeen = lastSeenScreen,
        )
        server.registerAppTools(deviceBridge, perceptionCache, deepLinkBridge, uiTreeBridge)
        server.registerKeyTools(deviceBridge)
        server.registerTextTools(deviceBridge, perceptionCache)
        // set_value, clipboard, and run_steps when enabled (it dispatches through the handlers
        // registered here).
        server.registerStepTools(deviceBridge, perceptionCache, uiTreeBridge, runStepsEnabled)

        // Phase 4 — screenshot, events
        server.registerPerceptionTools(screenshotBridge, uiTreeBridge)

        // 2026-08-18 — read_screen: the cheap settled look, and the agent's default.
        // Shares perceptionCache (so read_screen → tap grounds without a perceive) and
        // lastSeenScreen (a read IS a look) with perceive_screen and the post-action
        // settle. Same settle config as the post-action observer — one definition of
        // "quiet" for the whole server.
        server.registerReadScreenTool(
            uiTreeBridge = uiTreeBridge,
            perceptionCache = perceptionCache,
            settleConfig = ScreenSettle.Config(ignoredPackages = setOfNotNull(ownPackageName)),
            lastSeenScreen = lastSeenScreen,
            screenshotBridge = screenshotBridge,
            perceptionBridge = perceptionBridge,
            annotateImage = readScreenImage,
        )

        // Phase 9 — single perception façade replaces the legacy raw trio
        // (perceive_screen / get_annotated_screenshot / omniparser_detect).
        // The underlying helpers in PerceptionAiTools.kt are still internal-
        // available for any future composition.
        server.registerPerceiveScreenTool(
            screenshotBridge,
            uiTreeBridge,
            perceptionBridge,
            perceptionCache,
            cvMemo = cvMemo,
            lastSeenScreen = lastSeenScreen,
        )

        // Phase 9 — flow-control trio. verify_action + wait_for close the
        // perceive→act→verify loop without the agent having to invent its own.
        server.registerVerifyActionTool(uiTreeBridge)
        server.registerWaitForTool(uiTreeBridge)

        // E4/P17 — dispatch-time text-targeted tap (live tree, no som cache involved).

        // Phase 10B — agent-callable session-close marker. Takes the device
        // bridge so a clean end_session restores the automation-suppressed
        // soft keyboard immediately.
        server.registerEndSessionTool(deviceBridge)
        askUser?.let { server.registerAskUserTool(it) }


        // Phase 6 — web_search via Tavily for task-grounding documentation
        server.registerWebSearchTool(webSearchBridge)

        // Browser plane — reading and driving web pages at DOM level instead of
        // screenshotting Chrome and tapping coordinates. Same open→read→act
        // vocabulary across every engine (see BrowserBridge).
        if (Toolset.BROWSER in toolsets) browserBridge?.let { server.registerBrowserTools(it) }

        // Deep links — discover (list/resolve, READ) and fire (open, WRITE) the
        // express-lane Intent path that skips gesture navigation entirely.
        server.registerDeepLinkTools(deepLinkBridge, deviceBridge::lookupApp)

        // Assistant plane — the non-gesture action surfaces Google Assistant
        // lives on: notifications (read/act/direct-reply/dismiss), cross-app
        // media transport control, and standard system verbs (alarm, dial,
        // SMS compose, calendar, share, navigate). All deterministic, none
        // touch pixels; the routing ladder in AuraInstructions prefers them
        // over gesture navigation.
        if (Toolset.ASSISTANT in toolsets) {
            server.registerNotificationTools(notificationBridge)
            server.registerMediaTools(mediaBridge)
        }
        server.registerSystemIntentTool(systemIntentBridge)

        // Contacts — on-device name→number resolution feeding system_intent
        // dial/SMS and wa.me-style deep-link templates.
        if (contactsBridge != null) server.registerContactTools(contactsBridge)

        // Files — MediaStore search + guarded viewer-open, replacing Files-app
        // gesture navigation for "open my <file>" goals.
        if (filesBridge != null) server.registerFileTools(filesBridge)

        // Resources — read-only context (policy doc, tool-selection guide, live
        // device status) the agent can pull on demand.
        server.registerResources(deviceBridge)

        // Prompts — vetted workflow runbooks (automate_task, open_app) so the
        // agent follows the perceive→act→verify, deep-link-first discipline.
        server.registerPrompts()

        // Spec 2026-07-17 — the phone's skills (bundled + user) as prompts, so
        // any client can invoke a vetted playbook as a slash-command.
        server.registerSkillPrompts(promptSkills)

        return server
    }
}
