package com.aura.aura_ui.agentcore

import com.aura.aura_ui.platform.platform
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aura.aura_ui.presentation.components.AuraEmpty
import com.aura.aura_ui.presentation.components.AuraPage
import com.aura.aura_ui.ui.theme.AuraShape
import com.aura.aura_ui.ui.theme.AuraType
import com.aura.aura_ui.ui.theme.LocalAura
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * The list of chats, what a search finds in it, and what a long press on a chat can do. For the drawer
 * and the Chats page.
 */
class ChatListState(private val core: AppCore, private val scope: CoroutineScope) {
    val threads: StateFlow<List<ThreadHead>> = core.threads.threads().stateIn(scope, SharingStarted.Eagerly, emptyList())

    /** The chats a task is running in, on this screen or on another surface. */
    val running: StateFlow<Set<String>> = core.engine.runningThreads
    val query = MutableStateFlow("")

    /** The chats [query] finds; found again when a chat changes. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val hits: StateFlow<List<ChatHit>> = combine(query, threads) { query, _ -> query }
        .mapLatest(core.threads::find)
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    fun rename(id: String, name: String) = scope.launch { core.threads.rename(id, name) }

    fun pin(id: String, pinned: Boolean) = scope.launch { core.threads.pin(id, pinned) }

    fun delete(id: String) = scope.launch { core.threads.delete(id) }
}

/**
 * One chat in a list: its name, a mic when it was started by voice, a pin, and [detail] under it.
 * A long press, or a right click, opens Rename, Pin and Delete. A running chat cannot be deleted: its task would go on
 * writing to it.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ChatRow(chat: ThreadHead, state: TaskState?, detail: String?, actions: ChatListState, selected: Boolean = false, onOpen: () -> Unit) {
    val aura = LocalAura.current
    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    Box {
        Row(
            Modifier.fillMaxWidth().clip(AuraShape.Inner).then(if (selected) Modifier.background(aura.well) else Modifier)
                .onRightClick { menu = true }
                .combinedClickable(onClickLabel = "Open ${chat.title}", onLongClickLabel = "Rename, pin or delete", onLongClick = { menu = true }, onClick = onOpen)
                .heightIn(min = 40.dp).padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(chat.title, style = AuraType.callout, color = if (selected) aura.label else aura.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val under = listOfNotNull(state?.label, detail?.takeIf(String::isNotBlank)).joinToString(" · ")
                if (under.isNotEmpty()) {
                    Text(under, style = AuraType.footnote, color = if (state == TaskState.FAILED) aura.danger else aura.tertiary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            if (chat.voice) Mark(Icons.Outlined.Mic, "Started by voice")
            if (chat.pinned) Mark(Icons.Outlined.PushPin, "Pinned")
        }
        DropdownMenu(menu, onDismissRequest = { menu = false }, containerColor = aura.surfaceStrong, shape = AuraShape.Inner) {
            @Composable
            fun Choice(label: String, danger: Boolean = false, onClick: () -> Unit) = DropdownMenuItem(
                text = { Text(label, style = AuraType.body, color = if (danger) aura.danger else aura.label) },
                onClick = {
                    menu = false
                    onClick()
                },
            )
            Choice("Rename") { renaming = true }
            Choice(if (chat.pinned) "Unpin" else "Pin") { actions.pin(chat.id, !chat.pinned) }
            if (state != TaskState.RUNNING) Choice("Delete", danger = true) { deleting = true }
        }
    }
    if (renaming) {
        RenameDialog(chat.title, onDismiss = { renaming = false }) {
            renaming = false
            actions.rename(chat.id, it)
        }
    }
    if (deleting) {
        ConfirmDelete("Delete this chat?", "\"${chat.title}\" is removed from ${platform().deviceName}. This cannot be undone.", { deleting = false }) {
            deleting = false
            actions.delete(chat.id)
        }
    }
}

@Composable
private fun Mark(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String) =
    Icon(icon, contentDescription = label, tint = LocalAura.current.tertiary, modifier = Modifier.padding(start = 8.dp).size(16.dp))

@Composable
private fun RenameDialog(name: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    val aura = LocalAura.current
    var text by remember { mutableStateOf(name) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = aura.surfaceStrong,
        title = { Text("Rename chat", style = AuraType.title, color = aura.label) },
        text = { Box(Modifier.clip(AuraShape.Inner).background(aura.well)) { Field(text, { text = it }, "Name") } },
        confirmButton = { TextButton(onClick = { onSave(text) }, enabled = text.isNotBlank()) { Text("Save", style = AuraType.headline, color = aura.label) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", style = AuraType.headline, color = aura.label) } },
    )
}

/** Every chat, pinned first, then by day, with a search over names and what was said. Tapping one opens it on Home. */
@Composable
fun AllChatsPage(chats: ChatListState, onOpen: (String) -> Unit) {
    val threads by chats.threads.collectAsState()
    val running by chats.running.collectAsState()
    val query by chats.query.collectAsState()
    val hits by chats.hits.collectAsState()
    val groups = remember(threads) { groupByDay(threads) }
    AuraPage("Chats", scrollable = false) { padding ->
        if (threads.isEmpty()) {
            Box(Modifier.fillMaxSize()) { AuraEmpty("No chats yet", "Start one from Home.") }
        } else {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = padding) {
                item(key = "search") { SearchField(query, "Search chats") { chats.query.value = it } }
                if (query.isNotBlank()) {
                    items(hits, key = { it.chat.id }) { hit ->
                        ChatRow(hit.chat, hit.chat.state(running), hit.words ?: time(hit.chat), chats) { onOpen(hit.chat.id) }
                    }
                    if (hits.isEmpty()) item(key = "none") { Label("Nothing found") }
                } else {
                    groups.forEach { (label, rows) ->
                        item(key = "h-$label") { Label(label) }
                        items(rows, key = { it.id }) { chat -> ChatRow(chat, chat.state(running), time(chat), chats) { onOpen(chat.id) } }
                    }
                }
            }
        }
    }
}

@Composable
private fun Label(text: String) =
    Text(text, Modifier.padding(start = 12.dp, top = 18.dp, bottom = 6.dp), style = AuraType.footnote, color = LocalAura.current.secondary)

private val clock = DateTimeFormatter.ofPattern("d MMM HH:mm").withZone(ZoneId.systemDefault())

private fun time(chat: ThreadHead): String = clock.format(Instant.ofEpochMilli(chat.updatedAtMs))

/** [threads] in their order, under "Pinned" and then the day each was last used. */
internal fun groupByDay(threads: List<ThreadHead>): List<Pair<String, List<ThreadHead>>> {
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now(zone)
    return threads.groupBy { thread ->
        val day = Instant.ofEpochMilli(thread.updatedAtMs).atZone(zone).toLocalDate()
        when {
            thread.pinned -> "Pinned"
            day == today -> "Today"
            day == today.minusDays(1) -> "Yesterday"
            day.isAfter(today.minusDays(7)) -> "Previous 7 days"
            else -> "Older"
        }
    }.toList()
}
