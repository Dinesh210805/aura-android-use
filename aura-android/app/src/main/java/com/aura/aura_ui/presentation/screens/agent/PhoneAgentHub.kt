package com.aura.aura_ui.presentation.screens.agent

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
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
import com.aura.aura_ui.presentation.components.AuraRow
import com.aura.aura_ui.presentation.components.AuraToggleRow
import com.aura.aura_ui.presentation.navigation.AuraRoutes

/** The shared agent page with the rows only a phone has: [LockedUseScreen], and a digest of its notifications (`AgentCore.alwaysOn`). */
@Composable
fun AgentHubScreen(onOpen: (route: String) -> Unit) {
    val context = LocalContext.current
    val core = remember { AgentCore.get(context) }
    var digests by remember { mutableStateOf(core.alwaysOn) }
    AgentHubScreen(core, onOpen) {
        AuraRow(
            "On the lock screen",
            icon = Icons.Outlined.Lock,
            subtitle = "What AURA does before you unlock",
            onClick = { onOpen(AuraRoutes.AGENT_LOCKED) },
        )
        AuraDivider(52.dp)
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
