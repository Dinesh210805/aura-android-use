package com.aura.aura_ui.agentcore

import android.text.format.DateUtils
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.aura.aura_ui.presentation.components.AuraButton
import com.aura.aura_ui.presentation.components.AuraDivider
import com.aura.aura_ui.presentation.components.AuraHint
import com.aura.aura_ui.presentation.components.AuraPage
import com.aura.aura_ui.presentation.components.AuraRow
import com.aura.aura_ui.presentation.components.AuraSection
import com.aura.aura_ui.ui.theme.AuraType
import com.aura.aura_ui.ui.theme.LocalAura
import kotlinx.coroutines.launch

/**
 * The pages that show the maps AURA keeps of apps ([AppMaps]): the list, and one app's map.
 *
 * - Contract: map text is drawn with plain `Text`, never `RichText`. It came from screens, so it
 *   must not turn into links or formatting.
 */
@Composable
fun AppMapsPage(onOpen: (String) -> Unit, vm: AgentPagesViewModel = viewModel()) {
    val maps by vm.appMaps.collectAsState()
    val labels by vm.appLabels.collectAsState()
    LaunchedEffect(Unit) { vm.loadAppMaps() }
    AuraPage("App maps") {
        val shown = maps ?: return@AuraPage
        AuraSection(footer = "Made by AURA from the screens it has seen. It uses them as hints and still checks the real screen.") {
            if (shown.isEmpty()) AuraHint("No app maps yet. AURA makes one after it uses an app.")
            shown.forEachIndexed { i, map ->
                if (i > 0) AuraDivider(16.dp)
                val count = "${map.screens.size} ${if (map.screens.size == 1) "screen" else "screens"}"
                val updated = map.updatedAtMs.takeIf { it > 0 }?.let { DateUtils.getRelativeTimeSpanString(it).toString() }
                AuraRow(labels[map.pkg] ?: map.pkg, subtitle = listOfNotNull(count, updated).joinToString(" · "), onClick = { onOpen(map.pkg) })
            }
        }
    }
}

/** [pkg]'s map: one folding row per screen, last seen first, and a button that deletes the map. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AppMapPage(pkg: String, onDeleted: () -> Unit, vm: AgentPagesViewModel = viewModel()) {
    val aura = LocalAura.current
    val scope = rememberCoroutineScope()
    val maps by vm.appMaps.collectAsState()
    val labels by vm.appLabels.collectAsState()
    var open by remember { mutableStateOf(emptySet<Long>()) }
    var target by remember { mutableStateOf<Long?>(null) }
    var confirming by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { vm.loadAppMaps() }
    val name = labels[pkg] ?: pkg
    AuraPage(name) {
        val loaded = maps ?: return@AuraPage
        val map = loaded.firstOrNull { it.pkg == pkg }
        if (map == null) {
            AuraSection { AuraHint("There is no map of this app.") }
            return@AuraPage
        }
        val byKey = remember(map) { map.screens.associateBy { it.layoutKey } }
        val spots = remember(map) { map.screens.associate { it.layoutKey to BringIntoViewRequester() } }
        LaunchedEffect(target) {
            val to = target ?: return@LaunchedEffect
            // One frame later the target has unfolded, so its full height is known.
            withFrameNanos {}
            spots[to]?.bringIntoView()
            target = null
        }
        AuraSection {
            map.recordedOn?.let { AuraHint("Recorded on version $it. The app is now ${map.versionName}, so parts may be out of date.") }
            map.screens.forEachIndexed { i, screen ->
                if (i > 0) AuraDivider(16.dp)
                val isOpen = screen.layoutKey in open
                Column(Modifier.fillMaxWidth().bringIntoViewRequester(spots.getValue(screen.layoutKey))) {
                    Row(
                        Modifier.fillMaxWidth()
                            .clickable(role = Role.Button, onClickLabel = if (isOpen) "Fold" else "Unfold") {
                                open = if (isOpen) open - screen.layoutKey else open + screen.layoutKey
                            }
                            .heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(screen.title, Modifier.weight(1f), style = AuraType.body, color = aura.label)
                        FoldArrow(isOpen, aura.tertiary)
                    }
                    if (isOpen) {
                        ScreenDetail(screen, byKey) { to ->
                            open = open + to
                            target = to
                        }
                    }
                }
            }
        }
        AuraButton("Delete this map", { confirming = true }, Modifier.fillMaxWidth().padding(top = 20.dp), destructive = true)
    }
    if (confirming) {
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text("Delete AURA's map of $name?") },
            text = { Text("AURA makes a new one the next time it uses the app.") },
            confirmButton = {
                TextButton(onClick = {
                    confirming = false
                    scope.launch {
                        vm.deleteAppMap(pkg)
                        onDeleted()
                    }
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirming = false }) { Text("Cancel") } },
        )
    }
}

private val AppMaps.Screen.title: String get() = name.ifBlank { "Unnamed screen" }

/** An unfolded screen: what it is, its controls, and where each leads. [onLead] opens another screen of the map. */
@Composable
private fun ScreenDetail(screen: AppMaps.Screen, byKey: Map<Long, AppMaps.Screen>, onLead: (Long) -> Unit) {
    val aura = LocalAura.current
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (screen.description.isNotBlank()) Text(screen.description, style = AuraType.footnote, color = aura.secondary)
        screen.controls.forEach { control ->
            Column(Modifier.fillMaxWidth().padding(start = 12.dp)) {
                Text(listOfNotNull(control.label, control.role, control.region).joinToString(" · "), style = AuraType.footnote, color = aura.label)
                if (!control.used) Text("Seen once, not used yet", style = AuraType.footnote, color = aura.tertiary)
                screen.leadsTo[control.key]?.let { lead ->
                    val to = byKey[lead.to]
                    Text(
                        "\u2192 ${to?.title ?: "another screen"}",
                        if (to == null) Modifier else Modifier.clickable(role = Role.Button) { onLead(lead.to) }.heightIn(min = 48.dp).padding(vertical = 14.dp),
                        style = AuraType.footnote, color = if (to == null) aura.tertiary else aura.label,
                    )
                }
            }
        }
    }
}
