# `presentation/`: the app's UI

> **Keep this file current.** If you add, remove, rename or repurpose anything in this folder,
> update this README in the same commit. A stale map is worse than no map.
>
> **Last reviewed:** 2027-01-02.

Everything the user sees in the AURA **app** (Settings, onboarding, the MCP centre, traces, eval),
plus the **overlay UI** the assistant draws on top of other apps. All of it is Jetpack Compose.

Colours, typography and shapes come from `../ui/theme/` (`Mono`, `MonoScheme`, `Capsule`), not
from this folder. There is no `res/values/colors.xml`; the launcher icon is bitmap layers in
`res/mipmap-*`.

---

## Ways in

| Surface | Entry point | Hosted by |
|---|---|---|
| **The app** (normal Activity UI) | `navigation/AuraAppShell.kt` | `MainActivity.kt` → `AuraAppShell(...)` |
| **First run** | `screens/onboarding/OnboardingScreen.kt`: always Classic, light or dark with the system (`MainActivity` passes `styleOverride`), drawn with the chat's tokens (`AuraType` titles via `StepHeader`, accent main button); its step animations are `assets/onboarding/*.html`, in the same palette | `MainActivity.kt`, shown before the shell |
| **The overlay** (floating assistant over other apps) | `screens/VoiceAssistantOverlay.kt`, `overlay/*` | `overlay/AuraOverlayService.kt` (outside this folder) |
| **The locked phone** (wake word before the unlock) | `services/UnlockPromptActivity.kt` (outside this folder): a talk that needs no unlock (`services/LockedTalkView.kt`), or "Unlock to talk to AURA" | Its own activity, the only one allowed over the lock screen. Never give `MainActivity` `showWhenLocked`: every page would show without an unlock |

⚠️ **The overlay has no Activity window.** Composables used by the overlay can't assume
`LocalView` has a window, can't use Activity-scoped ViewModels, and can't use `hiltViewModel()`.
`AuraUITheme` already guards its status-bar code with `activity != null`; do the same.

---

## Map

```
presentation/
├── navigation/   the app's router
├── screens/      one file per screen (subfolders for multi-file screens)
├── components/   small reusable UI pieces
├── overlay/      overlay-only UI: status strip, pause pill, run report card, open cue
├── permissions/  the permission catalogue and its toggle rows
└── utils/        HapticUtils (vibration profiles)
```

### `navigation/`
| File | What it does |
|---|---|
| `AuraAppShell.kt` | The nav host. `object AuraRoutes` lists every route; the bottom bar has 4 tabs: **Home, Agent, Activity, Settings**. |
| `BlockScreen.kt` | Full-screen, non-dismissible block (kill switch, blocklist or minimum version), from `remote/RemoteGateManager`. Replaces the nav host when active; `remote/GateEnforcer` brings the user here from outside the app. Also `UpdateBanner`. |

### Routes → screens
| Route | Screen |
|---|---|
| `home` | `agentcore/PhoneChat.kt` (outside this folder): the chat with the agent. The bottom bar is hidden here; the chat's drawer links to the other screens |
| `home/dashboard` | `screens/home/AuraHomeScreen.kt` (+ `AppPromptMarquee.kt`, the scrolling example prompts): the status dashboard, opened from the chat's drawer |
| `agent` | `screens/agent/PhoneAgentHub.kt`: the shared `AgentHubScreen.kt` (`shared-ui/`), the hub linking to everything below, with the notification digest row |
| `agent/brain` | `ProviderSettingsScreen.kt` (`shared-ui/`): LLM provider, model and keys |
| `agent/tools` | `screens/agent/ToolsScreen.kt`: MCP tool list, read/write/agent tags |
| `agent/hooks` | `screens/agent/HooksScreen.kt`: the tool-call hook chain |
| `agent/skills` | `SkillsPage` in `AgentPages.kt` (`shared-ui/`) |
| `agent/app_maps` | `AppMapsPage` in `agentcore/AppMapPages.kt`: the apps AURA has a map of |
| `agent/app_maps/{pkg}` | `AppMapPage` in `agentcore/AppMapPages.kt`: one app's screens, controls and leads; delete |
| `agent/memory` | `MemoryPage` in `AgentPages.kt` (`shared-ui/`): edit, pin and forget memories |
| `agent/connectors` | `ConnectorsPage` in `ConnectorsUi.kt` (`shared-ui/`) |
| `agent/locked` | `screens/agent/LockedUseScreen.kt`: what AURA does before the unlock, and whom it may call |
| `agent/companion` | `CompanionScreen.kt` + `CompanionViewModel.kt`: voice mode, the microphone in a call, and Gemini key |
| `agent/voice` | `VoiceSettingsScreen.kt`: the Live model, TTS voice and previews (`res/raw/voice_preview_*`) |
| `chats`, `run_logs`, `run_logs_keep`, `schedules` | `AllChatsPage`, `RunLogsPage`, `LogKeepPage`, `SchedulesPage` in `ChatList.kt` and `AgentPages.kt` (`shared-ui/`) |
| `run_log/{id}` | `RunDetailPage` in `RunDetail.kt` (`shared-ui/`): one run |
| `activity` | `McpSessionLogScreen.kt`: past sessions, newest first |
| `activity/session/{sessionId}` | `McpSessionDetailScreen.kt`; agent runs render through `AgentTraceScreen.kt` |
| `activity/retention` | `McpLogRetentionScreen.kt` |
| `settings` | `screens/settings/MonoSettingsScreen.kt` |
| `settings/permissions` | `screens/settings/PermissionsHealthScreen.kt` |
| `settings/mcp_center` | `McpCenterScreen.kt`: the phone-as-MCP-server controls |
| `settings/trusted_devices` | `TrustedDevicesScreen.kt`: computers allowed to drive the phone, and the optional tool groups (`Toolset`) each one gets |
| `settings/restricted_apps` | `RestrictedAppsScreen.kt`: apps AURA must stay out of |
| `settings/api_keys` | `ApiKeysScreen.kt` (`shared-ui/`): every provider key, and the one for the `web_search` tool |
| `settings/appearance` | `AppearanceScreen.kt` (`shared-ui/`): the app's look |
| `settings/privacy`, `/terms`, `/licenses` | `LegalScreens.kt`; text in `LegalCopy.kt` (both `shared-ui/`) |
| `eval` (debug builds) | `screens/eval/EvalSuiteScreen.kt` + `EvalRunPicker.kt` + `EvalTaskSheet.kt` |

`screens/trace/` holds the shared trace rendering: `TraceAtoms` (UI pieces), `TraceFormatting`
(payload → readable text, in `shared-ui/`) and `TraceVisibility` (whether the trace opens on the full log or the
story view). Every build records, shows and exports the same full log.

### Overlay UI
| File | What it does |
|---|---|
| `screens/VoiceAssistantOverlay.kt` | The floating prompt box: close, text field (Enter sends), AURA button; while listening, the white voice ribbon. Above it, while a run thinks or calls tools, the tool bubbles (`ToolBubbles` in `shared-ui/`, fed by `ConversationViewModel.toolBubbles`), which replace the thinking strip. In a conversation on the phone's own voices the AURA button ends it and leaves the text field; a short tip over it ("Tap to type" / "Tap to talk") shows when the box opens. Resume and Cancel sit on top of it while a run is paused. During a Gemini Live call the call bar (`CallBar` in `shared-ui/`: hang up, ribbon with the last words, mic) takes its place; tapping the ribbon types, and the AURA button goes back to talking. |
| `overlay/QuestionCardOverlay.kt` | The question card at the top when AURA's agent or an MCP client calls `ask_user`: choices, Type (opens the prompt box), Speak, Skip. Answers go to `AskUserBroker.shared`; voice conversations also ask it aloud. |
| `overlay/AgentStatusOverlay.kt` | The strip at the top (`services/AgentStatusRegistry`): a small centered "Thinking…" pill while the model thinks and the box is hidden (with the box up the bubbles show it), nothing while a task drives the phone, and a rounded glass card for what the person said and what AURA is saying |
| `overlay/PausePillOverlay.kt` | Pause/stop controls, and during a call the mic button beside Pause (the same rules and words as in the call bar), shown while a run drives the phone (`ControlLockStore.screenDriven`), or while a call that takes the screen (`ToolFace.takesScreen`) is minimised; not while a run only thinks. A paused on-device run's Resume and Cancel move onto the prompt box (`PausedRunControls` in `screens/VoiceAssistantOverlay.kt`) and this window hides, so the two never overlap. It also hides while AURA's keyboard is up, which carries the same buttons (`../ime/`); both draw them with `overlay/ControlButtons.kt`. The browser window reads its geometry. |
| `overlay/RunReportOverlay.kt` | The report card when a run ends (done, partial, failed, stopped, or a remote client went quiet) or the user presses Pause on a remote run. Draws the `end_session` `report` markdown via `overlay/ReportMarkdown.kt`, else AURA's reply, else the last steps. State comes from `services/RemoteRun.kt`, which also puts remote runs on the status strip and run controls. On-device runs reach it through `agent/OnDeviceReport.kt`: from `AuraAgent.runSpike`, and from the overlay when a task it ran drove the phone, failed, or ended with an answer nobody heard (`OnDeviceReport.forTurn`, steps in the cursor's words from `services/StepPill`). AURA's own reports are drawn on the prompt box in `VoiceAssistantOverlay` (this window is for remote runs). Tasks the chat handed off get a chat card instead, and benchmark runs none. The next task closes it. |

### `components/`
`AuraKit`, `MonoComponents`, `MonoList`, `CapsuleComponents`, `AuraScreenScaffold`, `AuraSwitch`, `AiDisclaimer` and all of
`ui/theme/` but `AuraAssets.kt` are in [`shared-ui/`](../../../../../../../../shared-ui/README.md), which the desktop app draws with too.

| File | What it is |
|---|---|
| `AuraKit.kt` | The building blocks of every page: page frame, grouped tables, rows, switches, buttons. `MonoList.kt` and `AuraScreenScaffold.kt` delegate to it. |
| `MonoComponents.kt` | Primary/secondary pill buttons and other Mono basics. Use these before writing new ones. |
| `MonoList.kt` | The grouped-list scheme used by every settings-style screen |
| `CapsuleComponents.kt` | The dark gradient "Capsule" card |
| `AuraScreenScaffold.kt` | Standard screen frame: title and content padding. Back navigation comes from `AuraAppShell`'s contextual bar, not a top arrow. |
| `AuraSwitch.kt`, `PermissionToggleRow.kt`, `PermissionIcons.kt` | Toggles and permission rows |
| `AuraLogoMark.kt` (animated AGSL shader), `AuraLogoBubble.kt` | The AURA logo |
| `AuraSplash.kt` | The launch animation: light draws the mark, the glass fills, the word AURA lands. `MainActivity` adds it over its window on a launcher start only (`shouldPlayLaunchSplash`); the system splash before it is blank black (`Theme.Aura.Splash`). |
| `AiDisclaimer.kt` | The "AI can make mistakes" line |

### `permissions/`
`PermissionRegistry.kt` is the single catalogue of every permission AURA asks for (runtime vs.
special). `PermissionSystemLauncher.kt` opens the right system settings page, and
`PermissionToggleModel.kt` maps state to toggle UI. Turning a granted runtime permission off opens
AURA's App info page, because Android gives apps no way to revoke their own grant immediately.
**Adding a permission means editing the registry and `AndroidManifest.xml` together.**

---

## Design rules (the "Mono" language)
- **Canvas:** warm off-white, hairline outlines, near-black text. **Ink:** black cards, pills and
  primary buttons.
- **Blood red (`0xFFA31621`) is for attention only:** live/recording, destructive actions, broken
  permissions, the active-run dot. Never decorative.
- One radius language, from `Mono`: `ShapeCard` 24dp, `ShapeCardSmall` 16dp, `ShapeChip` 12dp,
  `ShapePill`. (`Capsule` has its own `ShapeCard` at 22dp, for Capsule cards only.)
- Every overlay window (prompt box, strip, question card, report card) follows the user's light or
  dark mode in the Classic style, never the sky: `overlayIsDark` / `overlayColors` /
  `rememberOverlayDark` in `ui/theme/` (`AuraTheme.kt`, `AuraAssets.kt`). A theme change applies when a window is next shown.

## How to add a screen
1. Create `screens/<area>/<Name>Screen.kt` (a ViewModel next to it only if it owns state).
2. Add a route constant to `AuraRoutes` and a `composable(...)` entry in `AuraAppShell.kt`.
3. Link to it from the right hub (`AgentHubScreen` or `MonoSettingsScreen`).
4. Build it with `AuraScreenScaffold` + `MonoList` / `MonoComponents` so it matches the rest.
5. Add a row to the **Routes → screens** table above.

## History
- 2026-09-26: removed the pre-redesign UI (23 files, ~6,800 lines): the old `HomeScreen`,
  `FloatingAssistantBubble`, `WelcomeScreen`, `McpActivityLogScreen`, `AssistantViewModel`, the
  whole old `presentation/ui/` theme, `presentation/state/`, and 11 old components. If you find
  a reference to any of them, it's stale.
