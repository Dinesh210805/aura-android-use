package com.aura.desktop.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.RecordVoiceOver
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import com.aura.aura_ui.agentcore.LogKeep
import com.aura.aura_ui.platform.platform
import com.aura.aura_ui.presentation.components.AuraDivider
import com.aura.aura_ui.presentation.components.AuraPage
import com.aura.aura_ui.presentation.components.AuraRow
import com.aura.aura_ui.presentation.components.AuraSection
import com.aura.aura_ui.presentation.navigation.AuraRoutes
import com.aura.aura_ui.presentation.screens.settings.LiveModelSection
import com.aura.aura_ui.presentation.screens.settings.LiveVoiceSection
import com.aura.aura_ui.presentation.screens.settings.MicModeSection
import com.aura.aura_ui.voice.live.MicMode
import com.aura.aura_ui.ui.theme.AppearanceStore
import com.aura.desktop.DesktopCore

private val ICON_INSET = 52.dp

/**
 * The PC's Settings: a list of rows that open the shared pages, and the one row only a PC has, the phone.
 * - Change together: `MonoSettingsScreen.kt` in `:app`, the phone's list. The rows both have carry the same words.
 */
@Composable
fun SettingsPage(core: DesktopCore, onOpen: (String) -> Unit) {
    val style by AppearanceStore.style.collectAsState()
    val platform = platform()
    AuraPage("Settings", orbits = true) {
        if (!core.isReady) {
            AuraSection {
                val chosen = core.keys.getSelectedEndpointId()
                if (core.endpoint(chosen)?.requiresKey != false && !core.keys.isConfigured(chosen)) {
                    AuraRow("Add an API key", icon = Icons.Outlined.Key, subtitle = "The agent needs one to think", onClick = { onOpen(AuraRoutes.apiKeys(chosen)) })
                } else {
                    AuraRow("Choose a model", icon = Icons.Outlined.Psychology, subtitle = "The agent needs one to think", onClick = { onOpen(AuraRoutes.AGENT_BRAIN) })
                }
            }
        }
        AuraSection(title = "General") {
            AuraRow("Appearance", icon = Icons.Outlined.Palette, value = style.title, onClick = { onOpen(AuraRoutes.SETTINGS_APPEARANCE) })
        }
        AuraSection(title = "AI") {
            AuraRow("On-device agent", icon = Icons.Outlined.Hub, onClick = { onOpen(AuraRoutes.AGENT) })
            AuraDivider(ICON_INSET)
            AuraRow("Voice calls", icon = Icons.Outlined.RecordVoiceOver, value = core.calls.micMode.title, onClick = { onOpen(AuraRoutes.AGENT_VOICE) })
            AuraDivider(ICON_INSET)
            AuraRow("API keys", icon = Icons.Outlined.Key, onClick = { onOpen(AuraRoutes.apiKeys()) })
        }
        AuraSection(title = "Connections") { PhoneRow(core) }
        AuraSection(title = "Privacy and security") {
            AuraRow("Keep run logs", icon = Icons.Outlined.History, value = LogKeep.label(core.keepLogDays), onClick = { onOpen(AuraRoutes.RUN_LOGS_KEEP) })
        }
        AuraSection(title = "About", footer = "The privacy policy and terms were written for the phone app. The PC app has no account and sends no diagnostics.") {
            AuraRow("Join the Discord", icon = Icons.Outlined.Forum, onClick = { platform.openLink(DISCORD_INVITE) })
            AuraDivider(ICON_INSET)
            AuraRow("Privacy policy", icon = Icons.Outlined.Shield, onClick = { onOpen(AuraRoutes.SETTINGS_PRIVACY) })
            AuraDivider(ICON_INSET)
            AuraRow("Terms of service", icon = Icons.Outlined.Description, onClick = { onOpen(AuraRoutes.SETTINGS_TERMS) })
            AuraDivider(ICON_INSET)
            AuraRow("Open-source licences", icon = Icons.Outlined.Code, onClick = { onOpen(AuraRoutes.SETTINGS_LICENSES) })
        }
    }
}

/** The mic, the Live model and the voice of a call. [onMicMode] tells a call that is open now. */
@Composable
fun VoiceCallsPage(core: DesktopCore, onMicMode: (MicMode) -> Unit) = AuraPage("Voice calls") {
    MicModeSection(core.calls, onMicMode)
    LiveModelSection(core.calls)
    LiveVoiceSection(core.calls)
}

/** Whether the phone is reached through `aura-mcp-connect`; a click looks again. */
@Composable
private fun PhoneRow(core: DesktopCore) {
    var look by remember { mutableIntStateOf(0) }
    var connected by remember { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(look) {
        connected = null
        runCatching { core.phone.list() }
        connected = core.phone.isConnected
    }
    AuraRow(
        "Phone",
        icon = Icons.Outlined.PhoneAndroid,
        // The same words while looking: a row that grew would move the ones below it from under the mouse.
        subtitle = if (connected == true) {
            "AURA can read and use the phone from here."
        } else {
            "Start aura-mcp-connect on this computer and pair it with the AURA app, then click to look again. Everything else works without it."
        },
        value = when (connected) { null -> "Looking…"; true -> "Connected"; false -> "Not connected" },
        onClick = { look++ },
    )
}

/** Change together: the same address in `MonoSettingsScreen.kt`. */
private const val DISCORD_INVITE = "https://discord.com/invite/H66ws9zMPF"
