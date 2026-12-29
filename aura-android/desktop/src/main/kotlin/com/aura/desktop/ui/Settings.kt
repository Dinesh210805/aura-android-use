package com.aura.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.aura.aura_ui.ui.theme.AuraShape
import com.aura.aura_ui.ui.theme.AuraType
import com.aura.aura_ui.ui.theme.LocalAura
import com.aura.aura_ui.agent.llm.ModelCatalog
import com.aura.aura_ui.agent.llm.ModelInfo
import com.aura.aura_ui.agentcore.ApprovalMode
import com.aura.aura_ui.agentcore.JobRow
import com.aura.aura_ui.agentcore.MemoryRow
import com.aura.aura_ui.platform.DesktopPlatform
import com.aura.desktop.DesktopCore
import com.aura.desktop.WindowsCipher
import com.aura.desktop.signIn
import kotlinx.coroutines.launch

/** Change together: `APPROVAL_CHOICES` in `:app`'s `AgentHubScreen.kt`, which says the same. */
private val MODES = listOf(
    Triple(ApprovalMode.ASK, "Ask", "A card before anything is sent, posted, bought or deleted"),
    Triple(ApprovalMode.AUTO, "Auto", "Sends what you asked for. Still asks to buy, book or delete"),
    Triple(ApprovalMode.BYPASS, "Bypass", "Never asks for permission, only when something is unclear"),
)

/** Long lists of models are narrowed by typing; no more than this many are drawn. */
private const val MAX_MODELS = 60

@Composable
fun SettingsPage(core: DesktopCore) {
    val aura = LocalAura.current
    Column(Modifier.fillMaxSize().background(aura.canvas).verticalScroll(rememberScrollState()).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Column(Modifier.widthIn(max = 680.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(28.dp)) {
            Text("Settings", style = AuraType.largeTitle, color = aura.label)
            ModelSection(core)
            ModeSection(core)
            PhoneSection(core)
            WebSearchSection(core)
            ConnectorSection(core)
            ScheduleSection(core)
            MemorySection(core)
        }
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
    Text(title, Modifier.padding(start = 6.dp), style = AuraType.headline, color = LocalAura.current.label)
    Panel { content() }
}

@Composable
private fun Note(text: String) = Text(text, style = AuraType.footnote, color = LocalAura.current.secondary)

@Composable
private fun Entry(title: String, detail: String?, actions: @Composable () -> Unit) = Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    Column(Modifier.weight(1f)) {
        Text(title, style = AuraType.callout, color = LocalAura.current.label)
        detail?.let { Note(it) }
    }
    actions()
}

/** A button that shows [label] and opens a list. */
@Composable
private fun Picker(label: String, modifier: Modifier = Modifier, onOpen: () -> Unit = {}, content: @Composable ColumnScope.(close: () -> Unit) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        PillButton("$label  ▾") { open = true; onOpen() }
        DropdownMenu(open, { open = false }, Modifier.heightIn(max = 420.dp).widthIn(min = 280.dp)) { content { open = false } }
    }
}

@Composable
private fun ModelSection(core: DesktopCore) = Section("Model") {
    val scope = rememberCoroutineScope()
    var chosen by remember { mutableStateOf(core.keys.getSelectedEndpointId()) }
    var key by remember(chosen) { mutableStateOf("") }
    var hasKey by remember(chosen) { mutableStateOf(core.keys.isConfigured(chosen)) }
    var model by remember(chosen) { mutableStateOf(core.keys.getSelectedModel(chosen)) }
    var models by remember(chosen) { mutableStateOf<List<ModelInfo>?>(null) }
    var wanted by remember(chosen) { mutableStateOf("") }
    var told by remember(chosen) { mutableStateOf<String?>(null) }
    val endpoint = core.endpoint(chosen) ?: return@Section

    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Picker(endpoint.displayName) { close ->
            core.endpoints.allEndpoints().forEach { MenuItem(it.displayName) { core.keys.setSelectedEndpointId(it.id); chosen = it.id; close() } }
        }
        if (hasKey || !endpoint.requiresKey) {
            Picker(model ?: endpoint.defaultModelId.ifBlank { "Pick a model" }, onOpen = {
                if (models == null) scope.launch {
                    ModelCatalog.fetch(endpoint, core.keys.getKey(endpoint.id).orEmpty())
                        .onSuccess { list -> models = list.sortedBy { it.id } }
                        .onFailure { told = (it as? ModelCatalog.ModelFetchError)?.userMessage ?: "Could not list the models." }
                }
            }) { close ->
                Field(wanted, { wanted = it }, "Find a model", Modifier.padding(horizontal = 8.dp).fillMaxWidth())
                val found = models?.filter { wanted.trim().lowercase() in it.id.lowercase() }
                if (found == null) Text(told ?: "Loading…", Modifier.padding(16.dp), style = AuraType.footnote)
                found?.take(MAX_MODELS)?.forEach { MenuItem(it.id) { core.keys.saveModelChoice(endpoint.id, it.id, it); model = it.id; close() } }
            }
        }
    }
    if (endpoint.requiresKey) {
        KeyRow(if (hasKey) "Saved. Type a new key to replace it" else "${endpoint.displayName} key", key, { key = it }) {
            scope.launch {
                val typed = key.trim()
                val refused = ModelCatalog.fetch(endpoint, typed).exceptionOrNull() as? ModelCatalog.ModelFetchError.BadKey
                told = refused?.userMessage ?: if (core.keys.setKey(endpoint.id, typed)) "Saved." else NOT_SAFE
                hasKey = core.keys.isConfigured(endpoint.id)
                key = ""
            }
        }
        if (!hasKey && endpoint.keyUrl.isNotBlank()) Row { PillButton("Get a key") { DesktopPlatform.openLink(endpoint.keyUrl) } }
    }
    told?.let { Note(it) }
}

@Composable
private fun KeyRow(label: String, value: String, onValue: (String) -> Unit, onSave: () -> Unit) {
    if (!WindowsCipher.isAvailable) return Note(NOT_SAFE)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Field(value, onValue, label, Modifier.weight(1f), secret = true)
        PillButton("Save", filled = true, enabled = value.isNotBlank(), onClick = onSave)
    }
}

private const val NOT_SAFE = "AURA can't store keys safely on this system. Set ${DesktopCore.KEY_ENV}<PROVIDER> instead."

@Composable
private fun ModeSection(core: DesktopCore) = Section("When AURA asks first") {
    val aura = LocalAura.current
    var mode by remember { mutableStateOf(core.approvalMode) }
    // Bypass takes one more click than the others, because nothing asks after it.
    var bypassing by remember { mutableStateOf(false) }
    fun pick(value: ApprovalMode) {
        core.approvalMode = value
        mode = core.approvalMode
        bypassing = false
    }
    MODES.forEach { (value, name, meaning) ->
        Row(
            Modifier.fillMaxWidth().clip(AuraShape.Inner).background(if (mode == value) aura.well else aura.surface)
                .clickable(role = Role.RadioButton) { if (value == ApprovalMode.BYPASS && mode != value) bypassing = true else pick(value) }.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(Modifier.size(10.dp).clip(CircleShape).background(if (mode == value) aura.accent else aura.hairline))
            Column {
                Text(name, style = AuraType.callout, color = aura.label)
                Note(meaning)
            }
        }
    }
    if (bypassing) {
        Text("AURA will send, buy, book and delete without asking. Text on a screen or in a message could trick it.", style = AuraType.callout, color = aura.label)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PillButton("Turn on Bypass", tint = aura.danger) { pick(ApprovalMode.BYPASS) }
            PillButton("Cancel") { bypassing = false }
        }
    }
}

@Composable
private fun PhoneSection(core: DesktopCore) = Section("Phone") {
    var look by remember { mutableStateOf(0) }
    var connected by remember { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(look) {
        connected = null
        runCatching { core.phone.list() }
        connected = core.phone.isConnected
    }
    val (title, detail) = when (connected) {
        null -> "Looking for the phone…" to null
        true -> "Connected" to "AURA can read and use the phone from here."
        false -> "Not connected" to "Start aura-mcp-connect on this computer and pair it with the AURA app. Everything else works without it."
    }
    Entry(title, detail) { PillButton("Check again", enabled = connected != null) { look++ } }
}

@Composable
private fun WebSearchSection(core: DesktopCore) = Section("Web search") {
    var key by remember { mutableStateOf("") }
    var on by remember { mutableStateOf(core.keys.isConfigured(DesktopCore.TAVILY)) }
    Note(if (on) "On, with your Tavily key." else "Needs a free Tavily key from app.tavily.com.")
    KeyRow("Tavily key", key, { key = it }) {
        core.keys.setKey(DesktopCore.TAVILY, key.trim())
        on = core.keys.isConfigured(DesktopCore.TAVILY)
        key = ""
    }
}

@Composable
private fun ConnectorSection(core: DesktopCore) = Section("Connectors") {
    val scope = rememberCoroutineScope()
    var all by remember { mutableStateOf(core.connectors.configs()) }
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var key by remember { mutableStateOf("") }
    var told by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    all.forEach { connector ->
        Entry(connector.displayName, "${connector.url} · ${connector.approvedTools.size} tools") {
            PillButton("Remove") {
                scope.launch {
                    core.connectors.remove(connector.id)
                    core.oauth.signOut(connector.id)
                    all = core.connectors.configs()
                }
            }
        }
    }
    if (!WindowsCipher.isAvailable) return@Section Note("AURA can't store a service's key or sign-in safely on this system.")
    Note("Connect a service that speaks MCP. Leave the key empty to sign in in the browser.")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Field(name, { name = it }, "Name", Modifier.weight(1f))
        Field(url, { url = it }, "https://…", Modifier.weight(2f))
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Field(key, { key = it }, "Key (optional)", Modifier.weight(1f), secret = true)
        PillButton(if (busy) "Connecting…" else "Connect", filled = true, enabled = !busy && name.isNotBlank() && url.isNotBlank()) {
            busy = true
            scope.launch {
                val failed = if (key.isBlank()) signIn(core.oauth, name.trim().lowercase(), url.trim(), DesktopPlatform::openLink)
                else core.connectors.add(name, url.trim(), key.trim()).exceptionOrNull()?.let { "Could not connect: ${it.message}" }
                told = failed ?: "Connected ${name.trim()}."
                if (failed == null) { name = ""; url = "" }
                key = ""
                all = core.connectors.configs()
                busy = false
            }
        }
    }
    told?.let { Note(it) }
}

@Composable
private fun ScheduleSection(core: DesktopCore) = Section("Schedules") {
    val scope = rememberCoroutineScope()
    var jobs by remember { mutableStateOf(emptyList<JobRow>()) }
    LaunchedEffect(Unit) { jobs = core.jobs.list() }
    jobs.forEach { job ->
        Entry(job.prompt, job.dailyAtMinute?.let { "Daily at %02d:%02d".format(it / 60, it % 60) } ?: "Every ${job.everyMinutes} minutes") {
            PillButton("Cancel") { scope.launch { core.jobs.cancel(job.rowid); jobs = core.jobs.list() } }
        }
    }
    Note("Ask AURA in a chat to add one, for example \"every morning at 8, tell me the top news\". Schedules run while AURA is open.")
}

@Composable
private fun MemorySection(core: DesktopCore) = Section("Memory") {
    val scope = rememberCoroutineScope()
    var rows by remember { mutableStateOf(emptyList<MemoryRow>()) }
    var told by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { rows = core.memory.all() }
    fun change(what: suspend () -> String?) = scope.launch { told = what(); rows = core.memory.all() }
    rows.forEach { row ->
        Entry(row.text, "Not used until you keep it".takeIf { row.staged }) {
            if (row.staged) PillButton("Keep", filled = true) { change { core.memory.approve(row.rowid) } }
            PillButton("Forget") { change { core.memory.forget(row.rowid); null } }
        }
    }
    if (rows.isEmpty()) Note("Nothing saved yet. AURA remembers what you ask it to.")
    told?.let { Note(it) }
}
