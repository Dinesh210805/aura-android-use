package com.aura.aura_ui.presentation.navigation

import androidx.compose.runtime.staticCompositionLocalOf

/**
 * The app's routes. Home is the chat; everything else is opened from the chat's drawer or from
 * another page, and goes back with the page's own back button ([LocalBack]).
 *
 * - Contract: agent-behaviour screens live under `agent/`, app-behaviour screens under
 *   `settings/`. The chat agent's own pages (chats, run logs, schedules) sit at the top level.
 */

object AuraRoutes {
    const val HOME = "home"
    const val AGENT = "agent"
    const val ACTIVITY = "activity"
    const val SETTINGS = "settings"

    const val AGENT_BRAIN = "agent/brain"
    const val AGENT_TOOLS = "agent/tools"
    const val AGENT_HOOKS = "agent/hooks"
    const val AGENT_SKILLS = "agent/skills"
    const val AGENT_APP_MAPS = "agent/app_maps"
    const val AGENT_APP_MAP = "agent/app_maps/{pkg}"

    fun appMap(pkg: String) = "agent/app_maps/$pkg"
    const val AGENT_MEMORY = "agent/memory"
    const val AGENT_CONNECTORS = "agent/connectors"

    /** What AURA does before the phone is unlocked. Only the phone has it. */
    const val AGENT_LOCKED = "agent/locked"

    /** The chat agent's pages, opened from the chat's drawer. */
    const val CHATS = "chats"
    const val RUN_LOGS = "run_logs"
    const val RUN_LOG = "run_log/{id}"
    const val RUN_LOGS_KEEP = "run_logs_keep"

    fun runLog(id: String) = "run_log/$id"
    const val SCHEDULES = "schedules"
    const val AGENT_COMPANION = "agent/companion"
    const val AGENT_VOICE = "agent/voice"

    /** The status dashboard that used to be Home. Reached from the chat drawer. */
    const val HOME_DASHBOARD = "home/dashboard"

    const val SETTINGS_APPEARANCE = "settings/appearance"

    /** The one place API keys are entered (besides onboarding). See [apiKeys]. */
    const val SETTINGS_API_KEYS = "settings/api_keys?provider={provider}"

    /** The API keys page, opening the key editor for [provider] (an endpoint id, or "tavily"). */
    fun apiKeys(provider: String? = null) = if (provider == null) "settings/api_keys" else "settings/api_keys?provider=$provider"
    const val SETTINGS_MCP_CENTER = "settings/mcp_center"
    const val SETTINGS_TRUSTED_DEVICES = "settings/trusted_devices"
    const val SETTINGS_RESTRICTED_APPS = "settings/restricted_apps"
    const val SETTINGS_PERMISSIONS = "settings/permissions"
    const val SETTINGS_PRIVACY = "settings/privacy"
    const val SETTINGS_TERMS = "settings/terms"
    const val SETTINGS_LICENSES = "settings/licenses"

    /**
     * Debug-only eval cockpit. Registered behind `BuildConfig.DEBUG` below, so in a release build
     * this string names a destination the graph does not contain.
     */
    const val EVAL_SUITE = "eval"

    const val ACTIVITY_SESSION = "activity/session/{sessionId}"
    const val ACTIVITY_RETENTION = "activity/retention"

    fun sessionDetail(sessionId: String) = "activity/session/$sessionId"
}

/**
 * Whether this app has a page for a route. A row that leads to a page the app does not have is not drawn.
 * - Why: it is the one rule that hides the phone-only parts on the PC. The phone has every page.
 */
val LocalHasRoute = staticCompositionLocalOf<(String) -> Boolean> { { true } }
