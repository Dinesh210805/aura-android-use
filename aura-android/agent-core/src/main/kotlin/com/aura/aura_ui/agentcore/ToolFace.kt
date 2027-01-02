package com.aura.aura_ui.agentcore

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * What one tool call looks like to the user while it runs: a short name, and whose icon to show.
 *
 * - Contract: made from the call's whole arguments, before they are cut for a preview. Holds names of
 *   apps, services and tools only, never what was typed, searched or sent.
 */
data class ToolFace(
    /** "Gmail · fetch emails", "Contacts", "Web search". */
    val title: String,
    /** The connected service's logo slug (`gmail`, `notion`), or null for one of AURA's own tools. */
    val service: String? = null,
    /** The phone app the call names, as a label or a package, or null. */
    val app: String? = null,
    /** The call puts another app or page in front ([PhoneTools.takesScreen]). */
    val takesScreen: Boolean = false,
) {
    companion object {
        /** For a caller that only has the arguments as text; text that is not JSON counts as none. */
        fun of(tool: String, argsJson: String): ToolFace =
            of(tool, runCatching { Json.parseToJsonElement(argsJson) as? JsonObject }.getOrNull() ?: JsonObject(emptyMap()))

        fun of(tool: String, args: JsonObject): ToolFace {
            if (CONNECTOR_MARK in tool) return ofConnector(tool.substringBefore(CONNECTOR_MARK), tool.substringAfter(CONNECTOR_MARK), args)
            val app = listOf("app_name", "package_name", "app").firstNotNullOfOrNull { (args[it] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty) }
            return ToolFace(OWN[tool] ?: readable(tool), app = app?.take(MAX_NAME), takesScreen = PhoneTools.takesScreen(tool, args))
        }

        private fun ofConnector(id: String, name: String, args: JsonObject): ToolFace {
            // Composio runs other services' tools, named by slug: GMAIL_FETCH_EMAILS is Gmail's.
            val slugs = if (id == COMPOSIO_ID) ConnectorRisk.slugs(args) else emptyList()
            val slug = slugs.firstOrNull()
            val service = when {
                slug != null -> slug.substringBefore('_').lowercase()
                id == COMPOSIO_ID -> ComposioAccounts.appsIn(name, args).singleOrNull() ?: id
                else -> id
            }
            val action = readable(slug?.substringAfter('_') ?: name.removePrefix("COMPOSIO_")).lowercase()
            val more = if (slugs.size > 1) " +${slugs.size - 1}" else ""
            return ToolFace("${serviceName(service)} · ${action.take(MAX_NAME)}$more", service = service)
        }

        /** A logo slug as the service's own name. */
        fun serviceName(slug: String): String =
            COMPOSIO_APPS.firstOrNull { it.slug == slug }?.name ?: readable(slug)

        private fun readable(name: String): String =
            name.replace(Regex("[_-]+"), " ").trim().take(MAX_NAME).replaceFirstChar { it.uppercase() }

        private const val CONNECTOR_MARK = "__"
        private const val MAX_NAME = 40

        /** Names a person would use, where the tool's own name does not read like one. */
        private val OWN = mapOf(
            "find_tools" to "Finding tools", "load_tools" to "Getting tools", "load_toolset" to "Getting tools",
            "update_plan" to "Planning", "ask_user" to "Asking you", "search_history" to "Past chats",
            "skill_view" to "Reading a skill", "skill_save" to "Saving a skill",
            "schedule_task" to "Scheduling", "watch_for" to "Watching", "read_attachment" to "Reading your file",
            "web_search" to "Web search", "torch" to "Torch", "edit_text" to "Editing text", "web_extract" to "Reading a page", "resolve_contact" to "Contacts",
            "lookup_app" to "Your apps", "list_app_deeplinks" to "App links", "resolve_deeplink" to "App links",
            "open_deeplink" to "Opening a link", "launch_app" to "Opening an app", "open_file" to "Opening a file",
            "find_files" to "Your files", "read_notifications" to "Notifications", "notification_action" to "Notification",
            "dismiss_notification" to "Notification", "media_control" to "Media", "get_media_sessions" to "Media",
            "get_device_status" to "Phone status", "system_intent" to "Phone action",
            "read_screen" to "Reading the screen", "perceive_screen" to "Looking at the screen",
            "get_screenshot" to "Looking at the screen", "wait_for" to "Waiting", "verify_action" to "Checking",
            "browser_open" to "Opening a page", "browser_read" to "Reading the page", "browser_act" to "Using the page",
        )
    }
}
