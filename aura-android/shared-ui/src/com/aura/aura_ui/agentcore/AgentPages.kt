package com.aura.aura_ui.agentcore

import com.aura.aura_ui.platform.platform
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.IosShare
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.TextButton
import com.aura.aura_ui.presentation.components.AuraRow
import com.aura.aura_ui.ui.theme.auraCard
import com.aura.aura_ui.ui.theme.auraCardStrong
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aura.aura_ui.presentation.components.AuraButton
import com.aura.aura_ui.presentation.components.AuraDivider
import com.aura.aura_ui.presentation.components.AuraEmpty
import com.aura.aura_ui.presentation.components.AuraHint
import com.aura.aura_ui.presentation.components.AuraPage
import com.aura.aura_ui.presentation.components.AuraSection
import com.aura.aura_ui.ui.theme.AuraType
import com.aura.aura_ui.ui.theme.LocalAura
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.launch

// ── Run logs ─────────────────────────────────────────────────────────────────

/**
 * What the agent did, run by run, newest first. Tap a run for its page; long-press to select
 * runs to delete. The first row sets how long logs are kept. Export hands over every raw log file
 * as one zip.
 * @param settings the app's own rows under "Keep logs".
 */
@Composable
fun RunLogsPage(pages: PagesState, onOpen: (String) -> Unit, onKeep: () -> Unit, settings: @Composable () -> Unit = {}) {
    val runs by pages.log.collectAsState()
    val keep by pages.keepDays.collectAsState()
    val scope = rememberCoroutineScope()
    val platform = platform()
    var selected by remember { mutableStateOf(emptySet<String>()) }
    var confirm by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { pages.loadLog() }
    val all = runs.orEmpty()
    Box(Modifier.fillMaxSize()) {
        AuraPage("Run logs", scrollable = false, actions = {
            if (all.isNotEmpty()) {
                com.aura.aura_ui.presentation.components.CircleButton(
                    Icons.Outlined.IosShare,
                    "Export all raw logs",
                    { scope.launch { platform.handOver(pages.exportLog(null, platform.exports)) } },
                )
            }
        }) { padding ->
            RunLogList(
                runs = all,
                selected = selected,
                onOpen = onOpen,
                onToggle = { id -> selected = if (id in selected) selected - id else selected + id },
                modifier = Modifier.fillMaxSize(),
                contentPadding = padding,
            ) {
                item(key = "keep") {
                    Column(Modifier.fillMaxWidth().auraCard()) {
                        AuraRow("Keep logs", icon = Icons.Outlined.History, value = LogKeep.label(keep), onClick = onKeep)
                        settings()
                    }
                }
                if (runs != null && all.isEmpty()) {
                    item(key = "empty") {
                        Box(Modifier.fillMaxWidth().heightIn(min = 280.dp)) {
                            AuraEmpty("No runs yet", "Each task AURA runs shows up here, step by step.")
                        }
                    }
                }
            }
        }
        SelectBar(selected.size, all.size, Modifier.align(Alignment.BottomCenter), { selected = all.map { it.id }.toSet() }, { selected = emptySet() }) { confirm = true }
    }
    if (confirm) {
        val count = selected.size
        ConfirmDelete(if (count == 1) "Delete 1 run?" else "Delete $count runs?", "Their steps, screenshots and model calls are removed from ${platform.deviceName}.", { confirm = false }) {
            confirm = false
            val ids = selected
            selected = emptySet()
            scope.launch { pages.deleteRuns(ids) }
        }
    }
}

/** How long run logs are kept. */
@Composable
fun LogKeepPage(pages: PagesState) {
    val aura = LocalAura.current
    val keep by pages.keepDays.collectAsState()
    AuraPage("Keep run logs") {
        AuraSection(footer = "Older logs, their screenshots and model calls are deleted. Logs leave ${platform().deviceName} only when you export them.") {
            LogKeep.CHOICES.forEachIndexed { i, days ->
                if (i > 0) AuraDivider(16.dp)
                AuraRow(LogKeep.label(days), onClick = { pages.setKeepDays(days) }, trailing = {
                    if (days == keep) Icon(Icons.Rounded.Check, contentDescription = "Selected", tint = aura.label, modifier = Modifier.size(20.dp))
                })
            }
        }
    }
}

/**
 * The bar that appears while rows are selected: the count, Select all or Clear, and Delete.
 * Draws nothing when [count] is 0.
 */
@Composable
internal fun SelectBar(count: Int, total: Int, modifier: Modifier, onAll: () -> Unit, onClear: () -> Unit, onDelete: () -> Unit) {
    if (count == 0) return
    val aura = LocalAura.current
    Row(
        modifier.navigationBarsPadding().padding(16.dp).fillMaxWidth().auraCardStrong().padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("$count selected", Modifier.padding(start = 10.dp).weight(1f), style = AuraType.headline, color = aura.label, maxLines = 1)
        TextButton(onClick = if (count < total) onAll else onClear) {
            Text(if (count < total) "Select all" else "Clear", style = AuraType.callout, color = aura.label)
        }
        TextButton(onClick = onDelete) { Text("Delete", style = AuraType.headline, color = aura.danger) }
    }
}

// ── Scheduled tasks ──────────────────────────────────────────────────────────

private val clock = DateTimeFormatter.ofPattern("d MMM HH:mm").withZone(ZoneId.systemDefault())

/** Tasks the agent runs on a timer. */
@Composable
fun SchedulesPage(pages: PagesState) {
    val jobs by pages.jobs.collectAsState()
    var prompt by rememberSaveable { mutableStateOf("") }
    var whenText by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(Unit) { pages.loadJobs() }
    val full = jobs.size >= Schedule.MAX_JOBS
    val timeIsValid = Schedule.parseWhen(whenText) != null

    AuraPage("Scheduled tasks") {
        AuraSection(title = "Scheduled", footer = "Scheduled tasks run in the background and can only read. The result arrives as a notification and a chat.") {
            if (jobs.isEmpty()) AuraHint("Nothing scheduled. Add one below, or just ask: \"every day at 8, tell me what's on my calendar\".")
            jobs.forEachIndexed { i, job ->
                if (i > 0) AuraDivider(16.dp)
                val every = job.dailyAtMinute?.let { "Daily at %02d:%02d".format(it / 60, it % 60) } ?: "Every ${job.everyMinutes} min"
                DeletableRow(job.prompt, "$every · next ${clock.format(Instant.ofEpochMilli(job.nextRunMs))}", "Cancel this task", { pages.cancelJob(job.rowid) })
            }
        }
        val problem = when {
            full -> "There are already ${Schedule.MAX_JOBS} scheduled tasks, the most AURA keeps. Cancel one to add another."
            whenText.isNotBlank() && !timeIsValid -> "Type a time of day like 08:30, or the minutes between runs: ${Schedule.MIN_EVERY_MINUTES} to ${Schedule.MAX_EVERY_MINUTES}."
            else -> null
        }
        AuraSection(title = "New task", footer = problem) {
            Field(prompt, { prompt = it }, "What to do")
            AuraDivider(16.dp)
            Field(whenText, { whenText = it }, "When: 08:30, or minutes between runs")
        }
        Spacer(Modifier.height(16.dp))
        AuraButton("Schedule", {
            pages.addJob(prompt, whenText)
            prompt = ""
            whenText = ""
        }, Modifier.fillMaxWidth(), enabled = prompt.isNotBlank() && timeIsValid && !full)
    }
}

// ── Memory ───────────────────────────────────────────────────────────────────

/**
 * What the agent remembers about the user. Tap a memory to edit or pin it; long-press to select
 * several to forget. Memories learned from a task that read outside content wait at the top
 * until the user keeps or discards them.
 */
@Composable
fun MemoryPage(pages: PagesState) {
    val all by pages.memories.collectAsState()
    val (staged, memories) = all.partition { it.staged }
    var selected by remember { mutableStateOf(emptySet<Long>()) }
    var confirm by remember { mutableStateOf<Set<Long>?>(null) }
    var editing by remember { mutableStateOf<MemoryRow?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { pages.loadMemories() }
    Box(Modifier.fillMaxSize()) {
        AuraPage("Memory") {
            if (staged.isNotEmpty()) {
                AuraSection(
                    title = "AURA learned ${staged.size} ${if (staged.size == 1) "thing" else "things"}",
                    footer = notice ?: "From tasks that read screens, pages or messages. Keep only what is true.",
                ) {
                    staged.forEachIndexed { i, memory ->
                        if (i > 0) AuraDivider(16.dp)
                        Row(Modifier.fillMaxWidth().padding(start = 16.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(memory.text, style = AuraType.body, color = LocalAura.current.label, modifier = Modifier.weight(1f))
                            TextButton(onClick = { pages.forget(setOf(memory.rowid)) }) { Text("Discard") }
                            TextButton(onClick = { scope.launch { notice = pages.approve(listOf(memory.rowid)) } }) { Text("Keep") }
                        }
                    }
                    if (staged.size > 1) {
                        AuraDivider(16.dp)
                        AuraRow("Keep all", onClick = { scope.launch { notice = pages.approve(staged.map { it.rowid }) } })
                    }
                }
            }
            AuraSection(footer = "AURA uses these in later chats. Tap one to edit or pin it.") {
                if (memories.isEmpty()) AuraHint("Nothing saved yet. Tell AURA something about yourself, like \"I'm vegetarian\".")
                memories.forEachIndexed { i, memory ->
                    if (i > 0) AuraDivider(16.dp)
                    val id = memory.rowid
                    DeletableRow(
                        memory.text,
                        memoryDetail(memory),
                        "Forget this",
                        onDelete = { confirm = setOf(id) },
                        onOpen = { editing = memory },
                        selected = if (selected.isEmpty()) null else id in selected,
                        onSelect = { selected = if (id in selected) selected - id else selected + id },
                    )
                }
            }
            if (selected.isNotEmpty()) Spacer(Modifier.height(72.dp))
        }
        SelectBar(selected.size, memories.size, Modifier.align(Alignment.BottomCenter), { selected = memories.map { it.rowid }.toSet() }, { selected = emptySet() }) {
            confirm = selected
        }
    }
    confirm?.let { ids ->
        ConfirmDelete(if (ids.size == 1) "Forget this?" else "Forget ${ids.size} memories?", "AURA stops using them in chats.", { confirm = null }) {
            pages.forget(ids)
            selected = selected - ids
            confirm = null
        }
    }
    editing?.let { memory ->
        MemoryEditDialog(memory, onDismiss = { editing = null }) { text, pinned -> pages.editMemory(memory.rowid, text, pinned).also { if (it == null) editing = null } }
    }
}

/** "You said · User · Pinned": who the memory came from and what it is about. */
private fun memoryDetail(memory: MemoryRow): String = listOfNotNull(
    when (memory.source) {
        MemorySource.LEARNED.name -> "Learned from a task"
        MemorySource.IMPORTED.name -> "Imported"
        else -> "You said"
    },
    memory.kind.lowercase().replaceFirstChar { it.uppercase() },
    memory.app,
    "Pinned".takeIf { memory.pinned },
).joinToString(" · ")

/** Edits one memory's text and pin. [onSave] returns why the text was refused, or null. */
@Composable
private fun MemoryEditDialog(memory: MemoryRow, onDismiss: () -> Unit, onSave: suspend (String, Boolean) -> String?) {
    var text by remember { mutableStateOf(memory.text) }
    var pinned by remember { mutableStateOf(memory.pinned) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit memory") },
        text = {
            Column {
                androidx.compose.material3.OutlinedTextField(value = text, onValueChange = { text = it; error = null }, isError = error != null)
                error?.let { Text(it, style = AuraType.footnote, color = LocalAura.current.secondary) }
                TextButton(onClick = { pinned = !pinned }) { Text(if (pinned) "Pinned: kept when you clear learned memories" else "Pin this memory") }
            }
        },
        confirmButton = { TextButton(onClick = { scope.launch { error = onSave(text, pinned) } }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

// ── Skills ───────────────────────────────────────────────────────────────────

/** Saved how-tos the agent reads before a matching task. */
@Composable
fun SkillsPage(pages: PagesState) {
    val aura = LocalAura.current
    val skills by pages.skills.collectAsState()
    val drafts by pages.drafts.collectAsState()
    val stale by pages.staleSkills.collectAsState()
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf<String?>(null) }
    var body by remember { mutableStateOf("") }
    var notice by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { pages.loadSkills() }
    AuraPage("Skills") {
        if (drafts.isNotEmpty()) {
            AuraSection(
                title = "AURA drafted ${drafts.size} ${if (drafts.size == 1) "skill" else "skills"}",
                footer = notice ?: "From tasks that worked. Read the steps; keep only what you want AURA to follow.",
            ) {
                drafts.forEachIndexed { i, draft ->
                    if (i > 0) AuraDivider(16.dp)
                    Column(
                        Modifier.fillMaxWidth().clickable {
                            open = if (open == "draft:" + draft.name) null else "draft:" + draft.name
                            scope.launch { body = pages.draftBody(draft.name) }
                        }.padding(horizontal = 16.dp, vertical = 12.dp),
                    ) {
                        Text(draft.name, style = AuraType.body, color = aura.label)
                        Text(draft.description, style = AuraType.footnote, color = aura.secondary)
                        // Keep appears only with the steps on screen: a kept skill is followed as instructions.
                        if (open == "draft:" + draft.name) {
                            RichText(body, AuraType.footnote, aura.label)
                            Row {
                                TextButton(onClick = { pages.discardDraft(draft.name) }) { Text("Discard") }
                                TextButton(onClick = { scope.launch { notice = pages.keepDraft(draft.name) } }) { Text("Keep") }
                            }
                        } else {
                            Text("Tap to read the steps", style = AuraType.footnote, color = aura.tertiary)
                        }
                    }
                }
            }
        }
        AuraSection(footer = "After a task works, ask AURA to save it as a skill, and it follows the same steps next time.") {
            if (skills.isEmpty()) AuraHint("No skills yet.")
            skills.forEachIndexed { i, skill ->
                if (i > 0) AuraDivider(16.dp)
                Column(Modifier.fillMaxWidth()) {
                    Row(
                        Modifier.fillMaxWidth().clickable {
                            if (open == skill.name) {
                                open = null
                            } else {
                                open = skill.name
                                scope.launch { body = pages.skillBody(skill.name) }
                            }
                        }.padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(skill.name, style = AuraType.body, color = aura.label)
                            Text(skill.description, style = AuraType.footnote, color = aura.secondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            val state = listOfNotNull(
                                "Pinned".takeIf { skill.usage.pinned },
                                "Steps stopped working".takeIf { skill.usage.needsRelearning },
                                "Unused for a month; archived after two".takeIf { skill.name in stale },
                            )
                            if (state.isNotEmpty()) Text(state.joinToString(" · "), style = AuraType.footnote, color = aura.tertiary)
                        }
                        FoldArrow(open == skill.name, aura.tertiary)
                    }
                    if (open == skill.name) {
                        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            RichText(body, AuraType.footnote, aura.label)
                            TextButton(onClick = { pages.pinSkill(skill.name, !skill.usage.pinned) }) {
                                Text(if (skill.usage.pinned) "Unpin" else "Pin: never archive this skill")
                            }
                            AuraButton("Delete skill", {
                                pages.deleteSkill(skill.name)
                                open = null
                            }, destructive = true)
                        }
                    }
                }
            }
        }
    }
}

// ── Pieces ───────────────────────────────────────────────────────────────────

/**
 * A table row with a trash button; tapping the row itself runs [onOpen] when given.
 * - Contract: with [onSelect] set, a long press selects the row. [selected] non-null means the
 *   page is selecting: the row shows a check instead of the trash and a tap toggles it.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun DeletableRow(
    title: String,
    detail: String,
    deleteLabel: String,
    onDelete: () -> Unit,
    onOpen: (() -> Unit)? = null,
    selected: Boolean? = null,
    onSelect: (() -> Unit)? = null,
) {
    val aura = LocalAura.current
    val tap = if (selected != null) onSelect else onOpen
    Row(
        Modifier.fillMaxWidth()
            .then(
                if (tap != null || onSelect != null) {
                    Modifier.combinedClickable(onLongClickLabel = "Select", onLongClick = onSelect, onClick = tap ?: {})
                } else {
                    Modifier
                },
            )
            .then(if (onSelect != null) Modifier.onRightClick(onSelect) else Modifier)
            .heightIn(min = 56.dp).padding(start = 16.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = AuraType.body, color = aura.label, maxLines = 3, overflow = TextOverflow.Ellipsis)
            if (detail.isNotBlank()) Text(detail, style = AuraType.footnote, color = aura.secondary)
        }
        if (selected != null) {
            Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) { SelectMark(selected) }
        } else {
            Box(Modifier.size(48.dp).clickable(onClickLabel = deleteLabel, role = Role.Button, onClick = onDelete), contentAlignment = Alignment.Center) {
                Icon(Icons.Outlined.Delete, contentDescription = deleteLabel, tint = aura.tertiary, modifier = Modifier.size(19.dp))
            }
        }
    }
}
