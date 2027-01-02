package com.aura.aura_ui.presentation.navigation

import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.Settings
import android.os.Bundle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.hilt.navigation.compose.hiltViewModel
import com.aura.aura_ui.remote.GateState
import com.aura.aura_ui.remote.RemoteGateViewModel
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.google.firebase.analytics.FirebaseAnalytics
import com.google.firebase.crashlytics.FirebaseCrashlytics
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.aura.aura_ui.presentation.screens.CompanionScreen
import com.aura.aura_ui.presentation.screens.McpCenterScreen
import com.aura.aura_ui.presentation.screens.RestrictedAppsScreen
import com.aura.aura_ui.presentation.screens.McpLogRetentionScreen
import com.aura.aura_ui.BuildConfig
import com.aura.aura_ui.presentation.screens.eval.EvalSuiteScreen
import com.aura.aura_ui.presentation.screens.McpSessionDetailScreen
import com.aura.aura_ui.presentation.screens.McpSessionLogScreen
import com.aura.aura_ui.presentation.screens.TrustedDevicesScreen
import com.aura.aura_ui.presentation.screens.ProviderSettingsScreen
import com.aura.aura_ui.presentation.screens.VoiceSettingsScreen
import com.aura.aura_ui.presentation.screens.agent.AgentHubScreen
import com.aura.aura_ui.presentation.screens.agent.HooksScreen
import com.aura.aura_ui.presentation.screens.agent.ToolsScreen
import com.aura.aura_ui.presentation.screens.home.AuraHomeScreen
import com.aura.aura_ui.presentation.screens.legal.LicensesScreen
import com.aura.aura_ui.presentation.screens.legal.PrivacyPolicyScreen
import com.aura.aura_ui.presentation.screens.legal.TermsScreen
import com.aura.aura_ui.presentation.screens.settings.MonoSettingsScreen
import com.aura.aura_ui.presentation.screens.settings.ApiKeysScreen
import com.aura.aura_ui.presentation.screens.settings.AppearanceScreen
import com.aura.aura_ui.presentation.screens.settings.PermissionsHealthScreen
import com.aura.aura_ui.ui.theme.Mono
import com.aura.aura_ui.ui.theme.LocalAura
import com.aura.aura_ui.presentation.components.LocalBack
import com.aura.aura_ui.agentcore.AgentCore
import com.aura.aura_ui.agentcore.AllChatsPage
import com.aura.aura_ui.agentcore.AppMapPage
import com.aura.aura_ui.agentcore.AppMapsPage
import com.aura.aura_ui.agentcore.ConnectorsPage
import com.aura.aura_ui.agentcore.MemoryPage
import com.aura.aura_ui.agentcore.RunLogsPage
import com.aura.aura_ui.agentcore.RunDetailPage
import com.aura.aura_ui.agentcore.LogKeepPage
import com.aura.aura_ui.agentcore.RunDetailPage
import com.aura.aura_ui.agentcore.LogKeepPage
import com.aura.aura_ui.agentcore.SchedulesPage
import com.aura.aura_ui.agentcore.SkillsPage
import androidx.compose.runtime.CompositionLocalProvider

/**
 * @param onStartChat open the chat overlay (optionally seeded with an example command).
 * @param onRequestScreenCapture launch the MediaProjection consent (needs the Activity).
 */
@Composable
fun AuraAppShell(
    onStartChat: (seedCommand: String?) -> Unit,
    onRequestScreenCapture: () -> Unit,
    onOpenBrowser: () -> Unit,
    startDestination: String = AuraRoutes.HOME,
    navController: NavHostController = rememberNavController(),
) {
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    val analyticsContext = LocalContext.current
    LaunchedEffect(currentRoute) {
        val route = currentRoute ?: return@LaunchedEffect
        FirebaseAnalytics.getInstance(analyticsContext).logEvent(
            FirebaseAnalytics.Event.SCREEN_VIEW,
            Bundle().apply { putString(FirebaseAnalytics.Param.SCREEN_NAME, route) },
        )
        FirebaseCrashlytics.getInstance().log("nav: $route")
    }

    val gateViewModel: RemoteGateViewModel = hiltViewModel()
    val gateState by gateViewModel.gateState.collectAsState()
    val updateProgress by gateViewModel.updateProgress.collectAsState()

    when (val state = gateState) {
        is GateState.KillSwitchBlocked ->
            BlockScreen(title = "AURA is turned off", message = state.message, updateUrl = null)
        is GateState.VersionBlocked ->
            BlockScreen(
                title = "Update required",
                message = state.message,
                updateUrl = state.updateUrl,
                apkUrl = state.apkUrl,
                progress = updateProgress,
                onUpdate = gateViewModel::startUpdate,
                onCancel = gateViewModel::cancelUpdate,
            )
        else -> {
            // Allowed or UpdateAvailable: render the app; overlay a dismissible
            // update banner above the nav content when an update is available.
            var updateDismissed by remember { mutableStateOf(false) }
    val aura = LocalAura.current
    CompositionLocalProvider(LocalBack provides { navController.navigateUp() }) {
    Box(Modifier.fillMaxSize().background(aura.canvas)) {
        NavHost(
            navController = navController,
            startDestination = startDestination,
            modifier = Modifier.fillMaxSize(),
            enterTransition = { fadeIn(tween(Mono.MotionNormal)) },
            exitTransition = { fadeOut(tween(Mono.MotionFast)) },
            popEnterTransition = { fadeIn(tween(Mono.MotionNormal)) },
            popExitTransition = { fadeOut(tween(Mono.MotionFast)) },
        ) {
            // ── Top level ──────────────────────────────────────────────
            composable(AuraRoutes.HOME) {
                com.aura.aura_ui.agentcore.AgentChatScreen(
                    onNavigate = { route -> navController.navigate(route) },
                    onVoice = { onStartChat(null) },
                )
            }
            composable(AuraRoutes.HOME_DASHBOARD) {
                AuraHomeScreen(
                    onStartChat = onStartChat,
                    onOpenActivity = { navController.navigate(AuraRoutes.ACTIVITY) },
                    onOpenBrowser = onOpenBrowser,
                    onFixHealth = { navController.navigate(AuraRoutes.SETTINGS_PERMISSIONS) },
                )
            }
            composable(AuraRoutes.AGENT) {
                AgentHubScreen(onOpen = { route -> navController.navigate(route) })
            }
            composable(AuraRoutes.CHATS) {
                AllChatsPage(onOpen = { id ->
                    AgentCore.openThread.value = id
                    navController.popBackStack(AuraRoutes.HOME, inclusive = false)
                })
            }
            composable(AuraRoutes.RUN_LOGS) {
                RunLogsPage(onOpen = { navController.navigate(AuraRoutes.runLog(it)) }, onKeep = { navController.navigate(AuraRoutes.RUN_LOGS_KEEP) })
            }
            composable(AuraRoutes.RUN_LOG) { entry ->
                RunDetailPage(entry.arguments?.getString("id").orEmpty(), onDeleted = { navController.navigateUp() })
            }
            composable(AuraRoutes.RUN_LOGS_KEEP) { LogKeepPage() }
            composable(AuraRoutes.SCHEDULES) { SchedulesPage() }
            composable(AuraRoutes.AGENT_MEMORY) { MemoryPage() }
            composable(AuraRoutes.AGENT_SKILLS) { SkillsPage() }
            composable(AuraRoutes.AGENT_APP_MAPS) { AppMapsPage(onOpen = { navController.navigate(AuraRoutes.appMap(it)) }) }
            composable(AuraRoutes.AGENT_APP_MAP) { entry ->
                AppMapPage(entry.arguments?.getString("pkg").orEmpty(), onDeleted = { navController.navigateUp() })
            }
            composable(AuraRoutes.AGENT_CONNECTORS) { ConnectorsPage() }
            composable(AuraRoutes.ACTIVITY) {
                McpSessionLogScreen(
                    onNavigateBack = { navController.navigateUp() },
                    onOpenSession = { id -> navController.navigate(AuraRoutes.sessionDetail(id)) },
                    onOpenRetention = { navController.navigate(AuraRoutes.ACTIVITY_RETENTION) },
                )
            }
            composable(AuraRoutes.SETTINGS) {
                MonoSettingsScreen(onOpen = { route -> navController.navigate(route) }, debug = BuildConfig.DEBUG)
            }
            composable(AuraRoutes.SETTINGS_APPEARANCE) { AppearanceScreen() }
            composable(
                route = AuraRoutes.SETTINGS_API_KEYS,
                arguments = listOf(navArgument("provider") { type = NavType.StringType; nullable = true; defaultValue = null }),
            ) { entry ->
                ApiKeysScreen(AgentCore.get(LocalContext.current), preselect = entry.arguments?.getString("provider"))
            }
            // The eval cockpit spends real provider quota driving the agent through the whole task
            // suite, so it is not part of a release graph at all — not merely hidden in one.
            if (BuildConfig.DEBUG) {
                composable(AuraRoutes.EVAL_SUITE) {
                    EvalSuiteScreen(
                        onOpenTrace = { id -> navController.navigate(AuraRoutes.sessionDetail(id)) },
                    )
                }
            }

            // ── Agent sub-screens ─────────────────────────────────────
            composable(AuraRoutes.AGENT_BRAIN) {
                ProviderSettingsScreen(AgentCore.get(LocalContext.current), onOpenApiKeys = { id -> navController.navigate(AuraRoutes.apiKeys(id)) })
            }
            composable(AuraRoutes.AGENT_TOOLS) {
                ToolsScreen(onNavigateBack = { navController.navigateUp() })
            }
            composable(AuraRoutes.AGENT_HOOKS) {
                HooksScreen(onNavigateBack = { navController.navigateUp() })
            }
            composable(AuraRoutes.AGENT_COMPANION) {
                CompanionScreen(
                    onOpenVoiceSettings = { navController.navigate(AuraRoutes.AGENT_VOICE) },
                    onOpenApiKeys = { navController.navigate(AuraRoutes.apiKeys(com.aura.aura_ui.agent.llm.LlmEndpointCatalog.GEMINI_ID)) },
                )
            }
            composable(AuraRoutes.AGENT_LOCKED) {
                com.aura.aura_ui.presentation.screens.agent.LockedUseScreen()
            }
            composable(AuraRoutes.AGENT_VOICE) {
                VoiceSettingsScreen()
            }

            // ── Settings sub-screens ──────────────────────────────────
            composable(AuraRoutes.SETTINGS_PERMISSIONS) {
                PermissionsHealthScreen(onNavigateBack = { navController.navigateUp() })
            }
            composable(AuraRoutes.SETTINGS_PRIVACY) {
                PrivacyPolicyScreen(onNavigateBack = { navController.navigateUp() })
            }
            composable(AuraRoutes.SETTINGS_TERMS) {
                TermsScreen(onNavigateBack = { navController.navigateUp() })
            }
            composable(AuraRoutes.SETTINGS_LICENSES) {
                LicensesScreen(onNavigateBack = { navController.navigateUp() })
            }
            composable(AuraRoutes.SETTINGS_MCP_CENTER) {
                McpCenterScreen(
                    onNavigateBack = { navController.navigateUp() },
                    onOpenActivityLog = { navController.navigate(AuraRoutes.ACTIVITY) },
                    onOpenRetention = { navController.navigate(AuraRoutes.ACTIVITY_RETENTION) },
                    onOpenTrustedDevices = { navController.navigate(AuraRoutes.SETTINGS_TRUSTED_DEVICES) },
                    onOpenRestrictedApps = { navController.navigate(AuraRoutes.SETTINGS_RESTRICTED_APPS) },
                )
            }
            composable(AuraRoutes.SETTINGS_TRUSTED_DEVICES) {
                TrustedDevicesScreen(onNavigateBack = { navController.navigateUp() })
            }
            composable(AuraRoutes.SETTINGS_RESTRICTED_APPS) {
                RestrictedAppsScreen(onNavigateBack = { navController.navigateUp() })
            }

            // ── Activity sub-screens ──────────────────────────────────
            composable(
                route = AuraRoutes.ACTIVITY_SESSION,
                arguments = listOf(navArgument("sessionId") { type = NavType.StringType }),
            ) { entry ->
                McpSessionDetailScreen(
                    sessionId = entry.arguments?.getString("sessionId").orEmpty(),
                    onNavigateBack = { navController.navigateUp() },
                )
            }
            composable(AuraRoutes.ACTIVITY_RETENTION) {
                McpLogRetentionScreen(onNavigateBack = { navController.navigateUp() })
            }
        }
            if (state is GateState.UpdateAvailable && (state.updateUrl.isNotBlank() || state.apkUrl.isNotBlank()) && !updateDismissed) {
                UpdateDialog(
                    state,
                    progress = updateProgress,
                    onUpdate = gateViewModel::startUpdate,
                    onCancel = gateViewModel::cancelUpdate,
                    onDismiss = {
                        gateViewModel.cancelUpdate()
                        updateDismissed = true
                    },
                )
            }
    }
    }
        }
    }
}
