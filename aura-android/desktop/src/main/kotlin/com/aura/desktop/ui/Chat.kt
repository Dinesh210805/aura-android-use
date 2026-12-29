package com.aura.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aura.aura_ui.ui.theme.AuraShape
import com.aura.aura_ui.ui.theme.AuraType
import com.aura.aura_ui.ui.theme.LocalAura
import com.aura.aura_ui.agentcore.AgentEvent
import com.aura.aura_ui.agentcore.ChatCard
import com.aura.aura_ui.agentcore.Entry
import com.aura.aura_ui.agentcore.ItemKind
import com.aura.aura_ui.agentcore.ItemRow
import com.aura.aura_ui.agentcore.SlashAction
import com.aura.aura_ui.agentcore.SlashCommands
import com.aura.aura_ui.agentcore.StepPhrase
import com.aura.aura_ui.agentcore.TaskState
import com.aura.aura_ui.agentcore.UserBroker
import com.aura.aura_ui.agentcore.attachments
import com.aura.aura_ui.agentcore.entries
import com.aura.desktop.attachmentAt
import java.awt.FileDialog
import java.awt.Frame
import kotlinx.coroutines.flow.flowOf

/** How wide a line of the chat gets on a wide window. */
private val COLUMN = 760.dp

/** The open chat: what was said, the card that waits for an answer, and the box to type in. */
@Composable
fun ChatPage(desk: Desk) {
    val aura = LocalAura.current
    val id = desk.chat
    val items by remember(id) { id?.let(desk.core.threads::items) ?: flowOf(emptyList()) }.collectAsState(emptyList())
    val running by desk.core.engine.runningThreads.collectAsState()
    val cards by desk.core.broker.pending.collectAsState()
    val working = id?.let { desk.working[it] }
    Column(Modifier.fillMaxSize().background(aura.canvas), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            if (items.isEmpty()) {
                Text("What can I do for you?", Modifier.align(Alignment.Center).padding(24.dp), style = AuraType.hero, color = aura.label)
            } else {
                key(id) { Transcript(desk, items, working?.reply, runningRun = if (id in running) items.lastOrNull { it.kind == ItemKind.RUN.name }?.text else null) }
            }
        }
        Column(Modifier.widthIn(max = COLUMN).fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            working?.plan?.let { Plan(it) }
            val card = cards.firstOrNull { it.threadId == id }
            card?.let { key(card.id) { AskCard(card) { desk.answer(card.id, it) } } }
            cards.firstOrNull { it.threadId != id }?.let { other -> PillButton("Question in another chat", filled = true) { desk.open(other.threadId) } }
            // A step is named as if it were done, which it is not while its card waits.
            if (working != null || id in running) Status(if (card != null) "Waiting for you" else working?.status ?: "Working")
            Composer(desk, isWorking = working != null)
        }
    }
}

@Composable
private fun Transcript(desk: Desk, items: List<ItemRow>, reply: String?, runningRun: String?) {
    val aura = LocalAura.current
    val list = rememberLazyListState()
    val shown = remember(items) { entries(items) }
    // An offset past the last item's end shows the newest words of a long reply.
    LaunchedEffect(shown.size, reply) { list.scrollToItem(shown.size, Int.MAX_VALUE / 2) }
    LazyColumn(Modifier.fillMaxSize(), list, PaddingValues(top = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        items(shown, key = { it.key }) { entry ->
            Line {
                when (entry) {
                    is Entry.Steps -> Steps(entry.rows)
                    is Entry.Run -> if (entry.row.text != runningRun) RunFooter(entry.row) { desk.page = Page.Log(entry.row.text) }
                    is Entry.One -> Item(entry.row, desk::pick)
                }
            }
        }
        item(key = "end") { Line { if (reply != null) RichText(reply, AuraType.body, aura.label) } }
    }
}

@Composable
private fun Line(content: @Composable ColumnScope.() -> Unit) = Column(Modifier.widthIn(max = COLUMN).fillMaxWidth().padding(horizontal = 20.dp), content = content)

@Composable
private fun ColumnScope.Item(item: ItemRow, onPick: (String) -> Unit) {
    val aura = LocalAura.current
    when (item.kind) {
        ItemKind.USER.name -> Column(Modifier.align(Alignment.End).padding(start = 56.dp).clip(AuraShape.Bubble).background(aura.well).padding(horizontal = 14.dp, vertical = 10.dp)) {
            attachments(item.attachmentsJson).forEach { Text(it.displayName, style = AuraType.footnote, color = aura.secondary) }
            if (item.text.isNotBlank()) SelectionContainer { Text(item.text, style = AuraType.body, color = aura.label) }
        }
        ItemKind.ASSISTANT.name -> SelectionContainer { RichText(item.text, AuraType.body, aura.label) }
        ItemKind.CARD.name -> ChatCard.decode(item.text)?.let { Card(it, onPick) }
        ItemKind.PROMPT.name -> Text("Asked: ${item.text}", style = AuraType.footnote, color = aura.secondary, maxLines = 3, overflow = TextOverflow.Ellipsis)
        else -> Text(item.text, Modifier.clip(AuraShape.Inner).background(aura.danger.copy(alpha = 0.12f)).padding(12.dp), style = AuraType.callout, color = aura.label)
    }
}

/** What a tool found, to look at or pick from. */
@Composable
private fun Card(card: ChatCard, onPick: (String) -> Unit) {
    val aura = LocalAura.current
    when (card) {
        is ChatCard.Files -> Panel { card.files.forEach { Text(it.name, style = AuraType.callout, color = aura.label) } }
        is ChatCard.Contacts -> Panel {
            card.people.forEach { person ->
                Column(Modifier.fillMaxWidth().clip(AuraShape.Inner).clickable(enabled = card.choose, role = Role.Button) { onPick(person.name) }.padding(4.dp)) {
                    Text(person.name, style = AuraType.callout, color = aura.label)
                    Text(person.number, style = AuraType.footnote, color = aura.secondary)
                }
            }
        }
        is ChatCard.Sources -> card.links.forEachIndexed { i, link ->
            Text(
                "${i + 1} · ${link.title.ifBlank { link.url }}",
                Modifier.clip(AuraShape.Pill).clickable(onClickLabel = "Open the page") { openPage(link.url) }.padding(vertical = 4.dp),
                style = AuraType.footnote, color = aura.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        is ChatCard.Result -> Panel {
            Text(card.title, style = AuraType.headline, color = aura.label)
            card.lines.forEach { Text(it, style = AuraType.callout, color = aura.label) }
        }
    }
}

/** The steps of a task in one line; a click shows them. */
@Composable
private fun Steps(steps: List<ItemRow>) {
    val aura = LocalAura.current
    var open by remember(steps.first().rowid) { mutableStateOf(false) }
    val failed = steps.count { it.ok == false }
    val summary = "${steps.size} ${if (steps.size == 1) "step" else "steps"}" + if (failed > 0) " · $failed did not work" else ""
    Text(
        summary,
        Modifier.clip(AuraShape.Pill).background(aura.well).clickable(onClickLabel = if (open) "Hide steps" else "Show steps") { open = !open }.padding(horizontal = 12.dp, vertical = 7.dp),
        style = AuraType.caption, color = aura.secondary,
    )
    if (open) {
        steps.forEach { step ->
            Text(StepPhrase.of(step.tool.orEmpty(), "{}", null), Modifier.padding(start = 12.dp, top = 6.dp), style = AuraType.footnote, color = if (step.ok == false) aura.danger else aura.secondary)
        }
    }
}

@Composable
private fun RunFooter(run: ItemRow, onLog: () -> Unit) {
    val aura = LocalAura.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        TaskState.of(run.tool, running = false)?.let { Text("${it.label} · ", style = AuraType.footnote, color = if (it == TaskState.FAILED) aura.danger else aura.secondary) }
        Text("View log", Modifier.clip(AuraShape.Pill).clickable(role = Role.Button, onClick = onLog).padding(vertical = 6.dp, horizontal = 2.dp), style = AuraType.footnote, color = aura.secondary)
    }
}

@Composable
private fun Plan(plan: AgentEvent.PlanUpdated) = Panel {
    val aura = LocalAura.current
    plan.steps.forEachIndexed { i, step ->
        Text("${if (i < plan.done) "✓" else "${i + 1}."}  $step", style = AuraType.footnote, color = if (i < plan.done) aura.tertiary else aura.label)
    }
}

@Composable
private fun Status(status: String) {
    val aura = LocalAura.current
    Row(Modifier.padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.size(6.dp).clip(CircleShape).background(aura.label))
        Text(status, style = AuraType.footnote, color = aura.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** A task waits here for the user: the yes first and the no last, as [UserBroker.Pending.options] gives them. */
@Composable
fun AskCard(card: UserBroker.Pending, onAnswer: (String) -> Unit) {
    val aura = LocalAura.current
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(if (card.isConfirm) aura.warning else aura.label))
            Text(if (card.isConfirm) "Needs your OK" else "AURA is asking", style = AuraType.footnote.copy(fontWeight = FontWeight.SemiBold), color = aura.secondary)
        }
        // A long draft scrolls instead of pushing the buttons off the window.
        Box(Modifier.heightIn(max = 240.dp).verticalScroll(rememberScrollState())) { RichText(card.question, AuraType.body, aura.label) }
        if (card.isConfirm) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                card.options.forEachIndexed { i, option ->
                    PillButton(option, filled = i == 0, tint = aura.danger.takeIf { i > 0 && i == card.options.lastIndex }) { onAnswer(option) }
                }
            }
        } else {
            card.options.forEach { option -> PillButton(option, Modifier.fillMaxWidth()) { onAnswer(option) } }
        }
        if (card.canChange || !card.isConfirm) {
            var typed by remember { mutableStateOf("") }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Field(typed, { typed = it }, if (card.isConfirm) "Or type a change" else "Your answer", Modifier.weight(1f))
                PillButton("Answer", enabled = typed.isNotBlank()) { onAnswer(typed.trim()) }
            }
        }
    }
}

/** Enter sends, Shift and Enter starts a new line, and "/" lists the commands. */
@Composable
private fun Composer(desk: Desk, isWorking: Boolean) {
    val aura = LocalAura.current
    val focus = remember { FocusRequester() }
    var draft by remember { mutableStateOf(TextFieldValue()) }
    fun send() {
        desk.send(draft.text.trim())
        draft = TextFieldValue()
    }
    LaunchedEffect(desk.chat) { focus.requestFocus() }
    SlashCommands.matching(draft.text) { it.action != SlashAction.FIND && it.action != SlashAction.FILES && (it.action != SlashAction.STOP || isWorking) }.forEach { command ->
        Text(
            "${command.name}   ${command.hint}",
            Modifier.fillMaxWidth().clip(AuraShape.Inner).clickable(role = Role.Button) {
                draft = if (command.takesText) TextFieldValue("${command.name} ", TextRange(command.name.length + 1)) else TextFieldValue()
                when (command.action) {
                    SlashAction.NEW -> desk.open(null)
                    SlashAction.MODEL -> desk.page = Page.Settings
                    SlashAction.STOP -> desk.chat?.let(desk::stop)
                    else -> focus.requestFocus()
                }
            }.padding(horizontal = 14.dp, vertical = 8.dp),
            style = AuraType.callout, color = aura.label,
        )
    }
    Column(Modifier.fillMaxWidth().clip(AuraShape.Composer).background(aura.surface).border(1.dp, aura.hairline, AuraShape.Composer).padding(8.dp)) {
        desk.files.forEach { file ->
            Text(
                "${file.displayName}   ✕",
                Modifier.padding(start = 6.dp, bottom = 6.dp).clip(AuraShape.Pill).background(aura.well).clickable(onClickLabel = "Remove ${file.displayName}") { desk.files.remove(file) }.padding(horizontal = 12.dp, vertical = 6.dp),
                style = AuraType.footnote, color = aura.label, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            IconAction(Icons.Filled.Add, "Attach a file") { desk.files.addAll(chosenFiles()) }
            Box(Modifier.weight(1f).padding(vertical = 6.dp)) {
                val hint = if (isWorking) "Add something to the task" else "What can I do for you?"
                if (draft.text.isEmpty()) Text(hint, style = AuraType.body, color = aura.tertiary)
                BasicTextField(
                    draft,
                    { draft = it },
                    Modifier.fillMaxWidth().heightIn(max = 160.dp).focusRequester(focus).semantics { contentDescription = "Message" }.onPreviewKeyEvent { event ->
                        val sends = (event.key == Key.Enter || event.key == Key.NumPadEnter) && !event.isShiftPressed
                        if (sends && event.type == KeyEventType.KeyDown) send()
                        sends
                    },
                    textStyle = AuraType.body.copy(color = aura.label),
                    cursorBrush = SolidColor(aura.label),
                )
            }
            if (isWorking) RoundButton("Stop", { desk.chat?.let(desk::stop) }) { Box(Modifier.size(12.dp).background(aura.onAccent)) }
            if (!isWorking || draft.text.isNotBlank()) {
                RoundButton("Send", ::send, enabled = draft.text.isNotBlank() || desk.files.isNotEmpty()) {
                    Icon(Icons.Filled.KeyboardArrowUp, contentDescription = null, tint = aura.onAccent, modifier = Modifier.size(24.dp))
                }
            }
        }
    }
}

@Composable
private fun RoundButton(label: String, onClick: () -> Unit, enabled: Boolean = true, icon: @Composable () -> Unit) {
    val aura = LocalAura.current
    Box(
        Modifier.size(40.dp).clip(CircleShape).background(if (enabled) aura.accent else aura.hairline).clickable(enabled = enabled, role = Role.Button, onClick = onClick).semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { icon() }
}

/** The files picked in the system's own dialog. One that is too big or cannot be read is left out. */
private fun chosenFiles() = FileDialog(null as Frame?, "Attach files").run {
    isMultipleMode = true
    isVisible = true
    files.mapNotNull { attachmentAt(it.path) }
}
