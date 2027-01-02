package com.aura.aura_ui.agentcore

import android.app.Application
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.aura.aura_ui.presentation.components.AuraDivider
import com.aura.aura_ui.presentation.components.AuraRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Keeps the agent's pages' [PagesState] through a rotation, and holds what only the phone has: the app
 * maps and the screen review.
 */
class AgentPagesViewModel(app: Application) : AndroidViewModel(app) {
    private val core = AgentCore.get(app)

    /** The browser comes back through `MainActivity`, which finishes the sign-in. */
    val pages = PagesState(core, viewModelScope) { name, url, open -> core.oauth.start(name, url).onSuccess(open) }

    /** The after-run screen review ([ScreenReview]): true is "Cloud". */
    val screenReview = MutableStateFlow(ScreenReview.isOn(app))

    fun setScreenReview(on: Boolean) {
        ScreenReview.setOn(getApplication(), on)
        screenReview.value = on
    }

    /** Every app's map, newest first; null until [loadAppMaps] has read them. */
    val appMaps = MutableStateFlow<List<AppMaps.AppMap>?>(null)

    /** Package to app name, for the maps whose app is installed. */
    val appLabels = MutableStateFlow(emptyMap<String, String>())

    fun loadAppMaps() = viewModelScope.launch {
        withContext(Dispatchers.IO) {
            val maps = core.appMaps.list()
            val pm = getApplication<Application>().packageManager
            appLabels.value = maps.mapNotNull { m ->
                runCatching { m.pkg to pm.getApplicationLabel(pm.getApplicationInfo(m.pkg, 0)).toString() }.getOrNull()
            }.toMap()
            appMaps.value = maps
        }
    }

    suspend fun deleteAppMap(pkg: String) {
        withContext(Dispatchers.IO) { core.appMaps.delete(pkg) }
    }
}

// Each page with the state this phone keeps for it.

@Composable
fun AllChatsPage(onOpen: (String) -> Unit, vm: AgentPagesViewModel = viewModel()) = AllChatsPage(vm.pages.chats, onOpen)

@Composable
fun RunLogsPage(onOpen: (String) -> Unit, onKeep: () -> Unit, vm: AgentPagesViewModel = viewModel()) = RunLogsPage(vm.pages, onOpen, onKeep) {
    val on by vm.screenReview.collectAsState()
    AuraDivider(16.dp)
    // After a run, the FAST model names each app screen from its interface words only.
    AuraRow("Screen review", icon = Icons.Outlined.Visibility, value = if (on) "Cloud" else "Off", onClick = { vm.setScreenReview(!on) })
}

@Composable
fun RunDetailPage(id: String, onDeleted: () -> Unit, vm: AgentPagesViewModel = viewModel()) = RunDetailPage(vm.pages, id, onDeleted)

@Composable
fun LogKeepPage(vm: AgentPagesViewModel = viewModel()) = LogKeepPage(vm.pages)

@Composable
fun SchedulesPage(vm: AgentPagesViewModel = viewModel()) = SchedulesPage(vm.pages)

@Composable
fun MemoryPage(vm: AgentPagesViewModel = viewModel()) = MemoryPage(vm.pages)

@Composable
fun SkillsPage(vm: AgentPagesViewModel = viewModel()) = SkillsPage(vm.pages)

@Composable
fun ConnectorsPage(vm: AgentPagesViewModel = viewModel()) = ConnectorsPage(vm.pages)
