package com.aura.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aura.aura_ui.ui.theme.AuraShape
import com.aura.aura_ui.ui.theme.AuraType
import com.aura.aura_ui.ui.theme.LocalAura
import com.aura.aura_ui.agentcore.ChatHit
import com.aura.aura_ui.agentcore.state
import kotlinx.coroutines.launch

/** The chats, newest first with the pinned ones on top; typing searches their names and what was said. */
@Composable
fun Sidebar(desk: Desk) {
    val aura = LocalAura.current
    val threads by remember { desk.core.threads.threads() }.collectAsState(emptyList())
    val running by desk.core.engine.runningThreads.collectAsState()
    var query by remember { mutableStateOf("") }
    val chats by produceState(emptyList<ChatHit>(), threads, query) {
        value = if (query.isBlank()) threads.map { ChatHit(it, null) } else desk.core.threads.find(query)
    }
    Column(Modifier.width(280.dp).fillMaxHeight().background(aura.surface).padding(horizontal = 12.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.padding(start = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("AURA", Modifier.weight(1f), style = AuraType.hero.copy(fontSize = AuraType.hero.fontSize * 0.7f), color = aura.label)
            IconAction(Icons.Filled.Add, "New chat") { desk.open(null) }
        }
        Field(query, { query = it }, "Search chats", Modifier.fillMaxWidth())
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            items(chats, key = { it.chat.id }) { hit ->
                ChatRow(desk, hit, hit.chat.state(running)?.label, selected = desk.page == Page.Chat && desk.chat == hit.chat.id)
            }
            if (chats.isEmpty()) item { Text(if (query.isBlank()) "No chats yet" else "No chat matches", Modifier.padding(10.dp), style = AuraType.footnote, color = aura.secondary) }
        }
        Text(
            "Settings",
            Modifier.fillMaxWidth().clip(AuraShape.Inner).background(if (desk.page == Page.Settings) aura.well else aura.surface)
                .clickable(role = Role.Button) { desk.page = Page.Settings }.padding(horizontal = 10.dp, vertical = 10.dp),
            style = AuraType.callout,
            color = aura.label,
        )
    }
}

@Composable
private fun ChatRow(desk: Desk, hit: ChatHit, state: String?, selected: Boolean) {
    val aura = LocalAura.current
    val scope = rememberCoroutineScope()
    val chat = hit.chat
    var menu by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf(false) }

    name?.let { typed ->
        Column(Modifier.padding(4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Field(typed, { name = it }, "Chat name", Modifier.fillMaxWidth())
            Choice("Save", "Cancel", onNo = { name = null }) { scope.launch { desk.core.threads.rename(chat.id, typed) }; name = null }
        }
        return
    }
    if (deleting) {
        Column(Modifier.padding(4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Delete \"${chat.title}\"? This can't be undone.", Modifier.padding(horizontal = 6.dp), style = AuraType.footnote, color = aura.label)
            Choice("Delete", "Keep", onNo = { deleting = false }) { desk.delete(chat.id) }
        }
        return
    }
    Row(
        Modifier.fillMaxWidth().clip(AuraShape.Inner).background(if (selected) aura.well else aura.surface).clickable(role = Role.Button) { desk.open(chat.id) }
            .heightIn(min = 44.dp).padding(start = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
            Text(chat.title, style = AuraType.callout, color = aura.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
            (hit.words ?: listOfNotNull("Pinned".takeIf { chat.pinned }, state).joinToString(" · ").ifEmpty { null })?.let {
                Text(it, style = AuraType.caption, color = aura.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Box {
            IconAction(Icons.Filled.MoreVert, "Options for ${chat.title}", aura.tertiary) { menu = true }
            DropdownMenu(menu, { menu = false }) {
                MenuItem("Rename") { menu = false; name = chat.title }
                MenuItem(if (chat.pinned) "Unpin" else "Pin") { menu = false; scope.launch { desk.core.threads.pin(chat.id, !chat.pinned) } }
                MenuItem("Delete") { menu = false; deleting = true }
            }
        }
    }
}

@Composable
fun MenuItem(label: String, onClick: () -> Unit) = DropdownMenuItem({ Text(label, style = AuraType.callout) }, onClick)

@Composable
private fun Choice(yes: String, no: String, onNo: () -> Unit, onYes: () -> Unit) = Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    PillButton(yes, filled = true, onClick = onYes)
    PillButton(no, onClick = onNo)
}
