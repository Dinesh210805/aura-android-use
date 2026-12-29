package com.aura.aura_ui.presentation.screens.agent

import com.aura.aura_ui.agentcore.AppCore
import com.aura.aura_ui.presentation.navigation.LocalHasRoute
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.PersonOff
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.TaskAlt
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import com.aura.aura_ui.agentcore.ApprovalMode
import com.aura.aura_ui.agentcore.TalkStyle
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import com.aura.aura_ui.ui.theme.LocalAura
import androidx.compose.material.icons.outlined.Cable
import androidx.compose.material.icons.outlined.Construction
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Map
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Timeline
import androidx.compose.material.icons.outlined.WbSunny
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.aura.aura_ui.presentation.components.AuraDivider
import com.aura.aura_ui.presentation.components.AuraPage
import com.aura.aura_ui.presentation.components.AuraRow
import com.aura.aura_ui.presentation.components.AuraSection
import com.aura.aura_ui.presentation.components.AuraToggleRow
import com.aura.aura_ui.presentation.navigation.AuraRoutes

private val ICON_INSET = 52.dp

/** The approval modes as the user reads them. Change together: `ApprovalMode` in `Approvals.kt`. */
private val APPROVAL_CHOICES = listOf(
    Triple(ApprovalMode.ASK, "Ask", "A card before anything is sent, posted, bought or deleted"),
    Triple(ApprovalMode.AUTO, "Auto", "Sends what you asked for. Still asks to buy, book or delete"),
    Triple(ApprovalMode.BYPASS, "Bypass", "Never asks for permission, only when something is unclear"),
)

private val APPROVAL_ICONS = mapOf(
    ApprovalMode.ASK to Icons.Outlined.TaskAlt,
    ApprovalMode.AUTO to Icons.Outlined.AutoAwesome,
    ApprovalMode.BYPASS to Icons.Outlined.Bolt,
)

/**
 * The on-device agent: its model, what it knows, what it can do, and what it does in the background.
 *
 * - Contract: settings that change how the agent behaves live here; how the app behaves lives in
 *   Settings. With no key for the selected provider, the first row sends the user to API keys.
 * - Reads/Writes: `AppCore.choices`, the briefing job (`AppCore.setBriefing`), the selected provider and model in `ProviderKeyStore`.
 *
 * @param background rows only one app has, drawn first under "In the background"; each ends with a divider.
 */
@Composable
fun AgentHubScreen(core: AppCore, onOpen: (route: String) -> Unit, modifier: Modifier = Modifier, background: @Composable () -> Unit = {}) {
    val keys = remember { core.keys }
    val endpoint = remember { keys.getSelectedEndpointId() }
    val provider = remember { core.endpoints.allEndpoints().firstOrNull { it.id == endpoint } }
    val needsKey = remember { provider?.requiresKey != false && !keys.isConfigured(endpoint) }
    val model = remember { (keys.getSelectedModel(endpoint) ?: provider?.defaultModelId?.takeIf { it.isNotBlank() && !needsKey })?.substringAfterLast('/') }
    var approvals by remember { mutableStateOf(core.approvalMode) }
    var style by remember { mutableStateOf(core.choices.talkStyle) }
    var deniedApps by remember { mutableStateOf(core.choices.deniedApps) }
    var deniedContacts by remember { mutableStateOf(core.choices.deniedContacts) }
    var editing by remember { mutableStateOf<String?>(null) }
    var briefing by remember { mutableStateOf(false) }
    var confirmBypass by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { briefing = core.briefingOn() }

    if (confirmBypass) {
        BypassDialog(
            onConfirm = {
                core.approvalMode = ApprovalMode.BYPASS
                approvals = ApprovalMode.BYPASS
                confirmBypass = false
            },
            onDismiss = { confirmBypass = false },
        )
    }

    AuraPage("On-device agent", modifier) {
        AuraSection {
            if (needsKey) {
                AuraRow("Add an API key", icon = Icons.Outlined.Key, subtitle = "The agent needs one to think", onClick = { onOpen(AuraRoutes.apiKeys(endpoint)) })
                AuraDivider(ICON_INSET)
            }
            AuraRow("Model", icon = Icons.Outlined.Psychology, value = model ?: "Choose", onClick = { onOpen(AuraRoutes.AGENT_BRAIN) })
        }
        PageRows(
            "Knowledge",
            listOf(
                Triple("Memory", Icons.Outlined.Memory, AuraRoutes.AGENT_MEMORY),
                Triple("Skills", Icons.Outlined.AutoAwesome, AuraRoutes.AGENT_SKILLS),
                Triple("App maps", Icons.Outlined.Map, AuraRoutes.AGENT_APP_MAPS),
                Triple("Connectors", Icons.Outlined.Cable, AuraRoutes.AGENT_CONNECTORS),
            ),
            onOpen,
        )
        AuraSection(
            title = "When AURA checks with you",
            footer = "AURA never enters card numbers or passwords and never opens banking apps, whatever you pick.",
        ) {
            APPROVAL_CHOICES.forEachIndexed { i, (mode, title, subtitle) ->
                if (i > 0) AuraDivider(ICON_INSET)
                AuraRow(
                    title,
                    icon = APPROVAL_ICONS.getValue(mode),
                    subtitle = subtitle,
                    onClick = {
                        if (mode == ApprovalMode.BYPASS && approvals != mode) {
                            confirmBypass = true
                        } else {
                            core.approvalMode = mode
                            approvals = mode
                        }
                    },
                    trailing = {
                        if (mode == approvals) {
                            Icon(Icons.Rounded.Check, contentDescription = "Selected", tint = LocalAura.current.label, modifier = Modifier.size(20.dp))
                        }
                    },
                )
            }
        }
        AuraSection(title = "How AURA talks") {
            TalkStyle.entries.forEachIndexed { i, choice ->
                if (i > 0) AuraDivider(ICON_INSET)
                AuraRow(
                    choice.label,
                    icon = Icons.Outlined.ChatBubbleOutline,
                    subtitle = choice.subtitle,
                    onClick = {
                        core.choices.talkStyle = choice
                        style = choice
                    },
                    trailing = {
                        if (choice == style) {
                            Icon(Icons.Rounded.Check, contentDescription = "Selected", tint = LocalAura.current.label, modifier = Modifier.size(20.dp))
                        }
                    },
                )
            }
        }
        AuraSection(
            title = "Never",
            footer = "AURA refuses these whatever the approval setting. Separate names with commas.",
        ) {
            AuraRow(
                "Apps AURA must not use",
                icon = Icons.Outlined.Block,
                subtitle = deniedApps.sorted().joinToString(", ").ifEmpty { "None" },
                onClick = { editing = NEVER_APPS },
            )
            AuraDivider(ICON_INSET)
            AuraRow(
                "People AURA must not message",
                icon = Icons.Outlined.PersonOff,
                subtitle = deniedContacts.sorted().joinToString(", ").ifEmpty { "None" },
                onClick = { editing = NEVER_PEOPLE },
            )
        }
        editing?.let { which ->
            NeverListDialog(
                title = if (which == NEVER_APPS) "Apps AURA must not use" else "People AURA must not message",
                current = if (which == NEVER_APPS) deniedApps else deniedContacts,
                onDone = { list ->
                    if (which == NEVER_APPS) {
                        core.choices.deniedApps = list
                        deniedApps = core.choices.deniedApps
                    } else {
                        core.choices.deniedContacts = list
                        deniedContacts = core.choices.deniedContacts
                    }
                    editing = null
                },
                onDismiss = { editing = null },
            )
        }
        PageRows(
            "Capabilities",
            listOf(
                Triple("Tools", Icons.Outlined.Construction, AuraRoutes.AGENT_TOOLS),
                Triple("Hooks", Icons.Outlined.Security, AuraRoutes.AGENT_HOOKS),
            ),
            onOpen,
        )
        AuraSection(title = "In the background") {
            background()
            AuraToggleRow(
                "Morning briefing",
                briefing,
                { on ->
                    scope.launch {
                        core.setBriefing(on)
                        briefing = core.briefingOn()
                    }
                },
                icon = Icons.Outlined.WbSunny,
                subtitle = "At 8:00, today's calendar and what needs you",
            )
            AuraDivider(ICON_INSET)
            AuraRow("Scheduled tasks", icon = Icons.Outlined.Schedule, onClick = { onOpen(AuraRoutes.SCHEDULES) })
            AuraDivider(ICON_INSET)
            AuraRow("Run logs", icon = Icons.Outlined.Timeline, onClick = { onOpen(AuraRoutes.RUN_LOGS) })
        }
    }
}

/** Rows that open a page; one whose page this app does not have is left out, and so is an empty section. */
@Composable
private fun PageRows(title: String, rows: List<Triple<String, ImageVector, String>>, onOpen: (String) -> Unit) {
    val has = LocalHasRoute.current
    val shown = rows.filter { (_, _, route) -> has(route) }
    if (shown.isEmpty()) return
    AuraSection(title = title) {
        shown.forEachIndexed { i, (label, icon, route) ->
            if (i > 0) AuraDivider(ICON_INSET)
            AuraRow(label, icon = icon, onClick = { onOpen(route) })
        }
    }
}

private const val NEVER_APPS = "apps"
private const val NEVER_PEOPLE = "people"

/** Bypass takes one more tap than the other modes, because nothing asks after it. */
@Composable
private fun BypassDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { androidx.compose.material3.Text("Turn on Bypass?") },
        text = {
            androidx.compose.material3.Text(
                "AURA will send, buy, book and delete without asking. Text on a screen or in a message could trick it.",
            )
        },
        confirmButton = { androidx.compose.material3.TextButton(onClick = onConfirm) { androidx.compose.material3.Text("Turn on") } },
        dismissButton = { androidx.compose.material3.TextButton(onClick = onDismiss) { androidx.compose.material3.Text("Cancel") } },
    )
}

/** Edits one deny list as comma-separated text. */
@Composable
private fun NeverListDialog(title: String, current: Set<String>, onDone: (Set<String>) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf(current.sorted().joinToString(", ")) }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { androidx.compose.material3.Text(title) },
        text = {
            androidx.compose.material3.OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                placeholder = { androidx.compose.material3.Text("e.g. Instagram, Tinder") },
            )
        },
        confirmButton = {
            androidx.compose.material3.TextButton(onClick = { onDone(text.split(',').map(String::trim).filter(String::isNotEmpty).toSet()) }) {
                androidx.compose.material3.Text("Save")
            }
        },
        dismissButton = { androidx.compose.material3.TextButton(onClick = onDismiss) { androidx.compose.material3.Text("Cancel") } },
    )
}
