package com.aura.aura_ui.agentcore

import ai.koog.agents.core.tools.ToolDescriptor
import ai.koog.agents.core.tools.ToolParameterDescriptor
import ai.koog.agents.core.tools.ToolParameterType
import com.aura.aura_ui.agent.mcpbridge.McpToolSchemaParser
import com.aura.mcp.bridge.McpScope
import com.aura.mcp.server.McpToolScopes
import io.modelcontextprotocol.kotlin.sdk.types.Tool

/**
 * What the agent knows about the phone's tools, wherever they are called from: inside the app
 * (`PhoneToolSource`) or over the bridge from a computer (`BridgePhoneSource`).
 *
 * - Contract: pure. It lists and classifies; deciding what to do about a risk is [Approvals]'s job.
 * - Change together: a new phone tool needs a line here only when it belongs in [ToolHub.CORE] or
 *   [ToolHub.SCREEN], or commits the user. Otherwise it lands in the `phone` toolset with its
 *   [McpToolScopes] risk.
 */
object PhoneTools {
    /** What the server answers when accessibility is off; `PhoneAccess` opens the setting. */
    const val ACCESS_OFF_ERROR = "Accessibility service not running"

    /** What the model is told instead. */
    const val ACCESS_OFF_MESSAGE =
        "AURA's accessibility service is off, so it cannot tap, type or read the screen. Do not retry. " +
            "Tell the user in one line to tap Turn on in the card above the message box, then ask again."

    /** [tool] as the agent offers it, or null when the model never gets it. */
    fun spec(tool: Tool): ToolSpec? {
        if (tool.name in HIDDEN) return null
        val risk = riskOf(tool.name)
        return ToolSpec(
            descriptor = McpToolSchemaParser.parse(tool)
                .let { if (risk != ToolRisk.READ) withSeen(it) else it }
                .let { if (tool.name in Presses.TOOLS) withEffect(it) else it },
            risk = risk,
            origin = ToolOrigin.PHONE,
            toolset = toolsetOf(tool.name),
            resultOrigin = resultOriginOf(tool.name),
        )
    }

    /** Gestures that press the element they name. A swipe or scroll across one does not. */
    val PRESS_TOOLS = setOf("tap", "press_enter")

    /** Not offered to the model: a chat turn ends by replying, and `run_steps` is off. */
    val HIDDEN = setOf("end_session", "run_steps")

    /**
     * The direct routes, loaded from the first request: one call that does the job without
     * driving the screen. Deep links, contacts and files are here because a task that could
     * be one `open_deeplink` otherwise becomes ten taps.
     */
    val CORE_TOOLS = setOf(
        "system_intent", "web_search", "launch_app", "lookup_app", "media_control", "read_notifications",
        "get_device_status", "resolve_contact", "find_files", "open_file",
        "list_app_deeplinks", "open_deeplink",
    )

    val SCREEN_TOOLS = setOf(
        "read_screen", "perceive_screen", "get_screenshot", "request_screen_capture_permission",
        "tap", "type_text", "edit_text", "set_value", "scroll", "swipe", "press_key", "press_enter",
        "wait_for", "verify_action", "watch_device_events",
    )


    /** Acts on the world the moment it is called, with no screen the user confirms on. */
    val COMMIT_TOOLS = setOf("notification_action")

    /** Results the harness or the OS wrote; everything else from the phone is private content. */
    val TRUSTED_RESULTS = setOf("get_device_status", "volume", "request_screen_capture_permission")

    /** The optional note every phone action carries; `ToolHub` strips it before the gate and the server. */
    const val SEEN_PARAM = "seen"

    /**
     * [descriptor] with an optional [SEEN_PARAM] string added, unless it has one already.
     * - Why optional: a call without the note must still run; the run log shows how often it is missing.
     */
    fun withSeen(descriptor: ToolDescriptor): ToolDescriptor =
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
    fun withEffect(descriptor: ToolDescriptor): ToolDescriptor = descriptor.copy(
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

    fun riskOf(tool: String): ToolRisk = when {
        tool in COMMIT_TOOLS -> ToolRisk.COMMIT
        McpToolScopes.toolScopeMap[tool] == McpScope.READ -> ToolRisk.READ
        else -> ToolRisk.ACT
    }

    fun toolsetOf(tool: String): String = when {
        tool in CORE_TOOLS -> ToolHub.CORE
        tool in SCREEN_TOOLS -> ToolHub.SCREEN
        tool.startsWith("browser_") -> "browser"
        else -> "phone"
    }

    fun resultOriginOf(tool: String): Origin? = when {
        tool in TRUSTED_RESULTS -> null
        tool == "web_search" || tool.startsWith("browser_") -> Origin.WEB
        tool.contains("notification") || tool.contains("media") -> Origin.NOTIFICATION
        tool.contains("file") || tool.contains("contact") || tool == "clipboard" -> Origin.FILE
        else -> Origin.SCREEN
    }
}
