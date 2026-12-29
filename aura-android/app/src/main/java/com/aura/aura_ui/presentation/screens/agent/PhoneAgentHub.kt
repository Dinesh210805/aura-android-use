package com.aura.aura_ui.presentation.screens.agent

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.aura.aura_ui.agentcore.AgentCore
import com.aura.aura_ui.presentation.components.AuraDivider
import com.aura.aura_ui.presentation.components.AuraToggleRow

/** The shared agent page with the row only a phone has: a digest of its notifications (`AgentCore.alwaysOn`). */
@Composable
fun AgentHubScreen(onOpen: (route: String) -> Unit) {
    val context = LocalContext.current
    val core = remember { AgentCore.get(context) }
    var digests by remember { mutableStateOf(core.alwaysOn) }
    AgentHubScreen(core, onOpen) {
        AuraToggleRow(
            "Notification digests",
            digests,
            {
                core.alwaysOn = it
                digests = it
            },
            icon = Icons.Outlined.NotificationsActive,
            subtitle = "A summary of what came in while you were away",
        )
        AuraDivider(52.dp)
    }
}
