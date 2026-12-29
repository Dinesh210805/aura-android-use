package com.aura.aura_ui.agentcore

import com.aura.aura_ui.presentation.navigation.LocalHasRoute
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Cable
import androidx.compose.material.icons.outlined.EventRepeat
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Lan
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aura.aura_ui.presentation.components.AuraMark
import com.aura.aura_ui.presentation.navigation.AuraRoutes
import com.aura.aura_ui.ui.theme.AuraShape
import com.aura.aura_ui.ui.theme.AuraType
import com.aura.aura_ui.ui.theme.LocalAura

/** How many recent chats the drawer lists under the pinned ones, before "View all". */
private const val RECENT_CHATS = 8

/**
 * The list beside the chat, in a drawer or always open: where to go in the app, the latest chats, and the account.
 *
 * - Contract: navigation only. [onOpenChat] gets null for a new chat. Switches and appearance live on the agent page and in Settings.
 * - Change together: each app registers the routes: `AuraAppShell.kt` in `:app`, `Window.kt` in `:desktop`.
 */
@Composable
fun ChatDrawer(
    chat: ChatState,
    onNavigate: (String) -> Unit,
    close: () -> Unit = {},
    onOpenChat: (id: String?) -> Unit = chat::open,
) {
    val aura = LocalAura.current
    val threads by chat.chats.threads.collectAsState()
    val running by chat.chats.running.collectAsState()
    val current by chat.current.collectAsState()
    val profile by chat.profile.collectAsState()
    val has = LocalHasRoute.current
    val go: (String) -> Unit = { route ->
        close()
        onNavigate(route)
    }

    Column(Modifier.fillMaxSize().background(aura.surfaceStrong).statusBarsPadding().navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            AuraMark(size = 26.dp)
            Text("AURA", Modifier.padding(start = 10.dp).weight(1f), style = AuraType.title, color = aura.label)
        }
        LazyColumn(Modifier.weight(1f).padding(horizontal = 8.dp)) {
            if (has(AuraRoutes.AGENT)) item { NavRow("On-device agent", Icons.Outlined.Psychology) { go(AuraRoutes.AGENT) } }
            if (has(AuraRoutes.AGENT_CONNECTORS)) item { NavRow("Connectors", Icons.Outlined.Cable) { go(AuraRoutes.AGENT_CONNECTORS) } }
            if (has(AuraRoutes.AGENT_COMPANION)) item { NavRow("Voice", Icons.Outlined.GraphicEq) { go(AuraRoutes.AGENT_COMPANION) } }
            if (has(AuraRoutes.SCHEDULES)) item { NavRow("Scheduled tasks", Icons.Outlined.EventRepeat) { go(AuraRoutes.SCHEDULES) } }
            if (has(AuraRoutes.RUN_LOGS)) item { NavRow("Run logs", Icons.Outlined.History) { go(AuraRoutes.RUN_LOGS) } }
            if (has(AuraRoutes.SETTINGS_MCP_CENTER)) item { NavRow("MCP server", Icons.Outlined.Lan) { go(AuraRoutes.SETTINGS_MCP_CENTER) } }
            if (has(AuraRoutes.SETTINGS)) item { NavRow("Settings", Icons.Outlined.Settings) { go(AuraRoutes.SETTINGS) } }
            if (threads.isNotEmpty()) {
                item { SectionLabel("Chats") }
            }
            items(threads.filter { it.pinned } + threads.filterNot { it.pinned }.take(RECENT_CHATS), key = { it.id }) { thread ->
                ChatRow(thread, thread.state(running), detail = null, chat.chats, selected = thread.id == current) {
                    onOpenChat(thread.id)
                    close()
                }
            }
            if (threads.isNotEmpty()) {
                item {
                    Text(
                        "View all",
                        Modifier.fillMaxWidth().clip(AuraShape.Inner).clickable(role = Role.Button) { go(AuraRoutes.CHATS) }
                            .heightIn(min = 40.dp).padding(horizontal = 12.dp, vertical = 10.dp),
                        style = AuraType.footnote,
                        color = aura.secondary,
                    )
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.clip(AuraShape.Pill).background(aura.accent).clickable(onClickLabel = "New chat", role = Role.Button) {
                    onOpenChat(null)
                    close()
                }.heightIn(min = 44.dp).padding(horizontal = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.Edit, contentDescription = null, tint = aura.onAccent, modifier = Modifier.size(17.dp))
                Text("New chat", Modifier.padding(start = 8.dp), style = AuraType.callout, color = aura.onAccent)
            }
            Spacer(Modifier.weight(1f))
            Avatar(profile, 38) { go(AuraRoutes.SETTINGS) }
        }
    }
}

/** The small grey heading over the chats, after a hairline that ends the places above. */
@Composable
private fun SectionLabel(text: String) {
    val aura = LocalAura.current
    Box(Modifier.padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 4.dp).fillMaxWidth().height(1.dp).background(aura.hairline))
    Text(text, Modifier.padding(start = 12.dp, top = 8.dp, bottom = 4.dp), style = AuraType.footnote, color = aura.tertiary)
}

/** A place in the app: a plain outline icon and its name, one line. */
@Composable
private fun NavRow(label: String, icon: ImageVector, onClick: () -> Unit) {
    val aura = LocalAura.current
    Row(
        Modifier.fillMaxWidth().clip(AuraShape.Inner).clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 44.dp).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = aura.secondary, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(14.dp))
        Text(label, style = AuraType.callout, color = aura.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
