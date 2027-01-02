# AURA on the desktop: one agent, two apps

> **Status:** in progress. **Written:** 2026-12-29. **Branch:** feat/desktop-app.

## Goal
The agent only runs inside the Android app, so almost every fix waits for a phone. The user wants to
test and fix the agent on the PC, and have each fix work in both places: "win in both phone and
desktop".

The code allows it. Most of `agentcore/` has no Android in it: the loop (`AgentEngine.kt`), tools
(`ToolHub.kt`), approvals, memory, skills, goals and schedules. It is only tied to Android at the
edges: storage, keys, file reading, notifications and the phone's tool server.

## End product
On the PC, `./gradlew :desktop:installDist` builds a program. `aura` opens a chat window, and
`aura chat` is the same agent in a terminal:

```
> every morning at 8 tell me the top Hacker News story
AURA wants to: Schedule "tell me the top Hacker News story", daily at 08:00   [Allow] [Cancel]
> allow
Done. I'll do that at 8 every morning while AURA is open.
```

It has chat, memory, skills, schedules, `/goal`, `/btw`, the three approval modes, connectors, web
search, attachments and run logs. When the phone is connected through `aura-mcp-connect`, the same
agent can use the phone, with the same approval cards. The Android app behaves exactly as before.

It is for the user and coding agents first. It can be released to users later.

## Out of scope
- **Controlling PC apps:** a separate project with its own safety rules.
- **Wake word, overlay, voice, notification digests, recording app maps:** they need Android
  or a phone's screen. `AppMaps.kt` itself moves, because `ToolHub` can read a map.
- **Automatic updates, sign-up:** not needed for our own use. The Windows installer is `:desktop:installer`.
- **Copying chats, memories or keys from the phone:** the PC keeps its own data, and the user enters
  keys on the PC.

## How the parts fit
```
:mcp-contract   plain types both sides use (BBox, ScreenControl, McpScope, SensitivePolicy...)
   ├── :mcp-server   the phone's tools (Android library, as today)
   └── :agent-core   the agent (plain Kotlin/JVM, no Android)
          ├── :app       Android: screens, overlay, voice, phone tools
          └── :desktop   terminal and window
```
- Files move with `git mv` and **keep their package names**, so callers do not change.
- `:agent-core` and `:mcp-contract` are plain Kotlin/JVM modules, so an Android import does not
  compile there. That is what keeps the two apps in step.
- `:desktop` does not depend on `:mcp-server` or `:app`.

## Steps
Paths are relative to `aura-android/` unless they start with `docs/` or `benchmark/`. Short names in
steps 2 and 3 are under `app/src/main/java/com/aura/aura_ui/`. Three rules hold for every step that
moves files:
- A test that uses an `internal` member of a moved file moves with it. When it must stay in `:app`
  (it needs Robolectric), that member becomes public.
- `android.util.Base64` becomes `java.util.Base64`.
- The commit also updates the module list and test commands in `AGENTS.md` and the file tables in
  `agentcore/README.md`. "No test lost" means the total over all modules is at least the count before
  step 1, which is written under step 1.

- [x] **1. `:mcp-contract`: the types both sides share**
  - **What changes:** `aura-android/settings.gradle.kts`, `mcp-contract/build.gradle.kts` (new),
    `mcp-server/build.gradle.kts` (`api(project(":mcp-contract"))`). From `:mcp-server` move
    `SensitivePolicy.kt`, `McpToolScopes.kt`, `ScreenControl.kt`, `ScreenActivity.kt`,
    `WebSearchBridge.kt`, `OtpSighting.kt`; and, cut out of their files, `McpScope` (`TokenPrincipal.kt`), `BBox`
    (`PerceptionBridge.kt`), `BrowserAction` and `BrowserSessionMode` (`BrowserBridge.kt`).
    `ScreenSnapshot.Snapshot` becomes the top-level class `ScreenRead` (new).
  - **Logic:** no behaviour changes. A test that uses an `internal` member of a moved file moves with
    it. If a listed file needs another pure file to compile, that file moves too.
  - **Done when:** `:mcp-server:testDebugUnitTest`, `:mcp-contract:test` and `:app:testDebugUnitTest`
    pass, and their test counts add up to the count before the step.
  - **Result (2026-12-29):** before: `:app` 2,047 and `:mcp-server` 588, together **2,635**, 0 failures.
    After: the same 2,635, 0 failures.

- [x] **2. `:agent-core`, with the model layer in it**
  - **What changes:** `agent-core/build.gradle.kts` (new). Moved from `:app`: the files in
    `agent/llm/` that `ProviderRegistry.chatModel` and `ModelCatalog` need, `ProviderKeyStore.kt`,
    `CustomEndpointStore.kt`, `EncryptedJsonStore.kt`. New: `KeyValueStore` (interface) and `AuraLog`.
    In `:app`: `AndroidStores.kt` (new).
  - **Logic:**
    - `KeyValueStore` has the reads and writes these stores use today (string, int, long, boolean,
      string set, remove, keys). Android wraps `SharedPreferences`; the desktop uses a file. The two
      real implementations are why it is an interface.
    - `ProviderKeyStore`, `EncryptedJsonStore` and (step 3) `ConnectorStore` take a `KeyValueStore`
      instead of `SharedPreferences`, and their constructors are public.
    - `ProviderKeyStore(context)` and `EncryptedJsonStore(context, ...)` become functions of the same
      name and package in `AndroidStores.kt`, so no caller changes and saved keys are read from the
      same prefs files under the same names.
    - `AuraLog` replaces `android.util.Log` and `BuildConfig.DEBUG` in moved files. The Android app
      sends it to logcat at process start; until something is set it is silent.
    - `AgentTraceTap.kt` stays in `:app`: only the old agent uses it. The two research prompts that
      `AgentLlmTap` recognises move to `ResearchPrompts.kt` (new).
  - **Done when:** `:agent-core:test` and `:app:testDebugUnitTest` pass with no test lost, and
    `:app:assembleDebug` succeeds.
  - **Result (2026-12-29):** `:agent-core` 227, `:app` 1,820, `:mcp-server` 588: 2,635 tests, 0
    failures. The APK builds.

- [x] **3. The agent moves into `:agent-core`**
  - **What changes:** moved from `agentcore/`: `AgentEngine`, `AgentModels`, `Ambient`, `AppMaps`,
    `Approvals`, `Btw`, `Cards`, `ComposioApps`, `ConnectorRisk`, `ContextAssembler`, `DoSteps`,
    `DocText`, `EffectCheck`, `Goals`, `Learning`, `McpOAuth`, `Memory`, `ModelGateway`, `Presses`,
    `RunJournal`, `RunLedger`, `SameTopic`, `Scheduler`, `ScreenHistory`, `ScreenReview`,
    `ScreenWatcher`, `SeenLinks`, `Skills`, `SlashCommands`, `Steps`, `Telemetry`, `ThreadStore`,
    `ToolHub`, `ToolSearch`, `UiWords`, `Untrusted`, `WebExtract`, and the small helpers they use
    (`McpToolSchemaParser`, `PathStepSanitizer`, `PiiFirewall`, `ScreenIdle`, the OAuth classes in
    `agent/mcpbridge/client/`). The tests of moved files move too, except the Robolectric ones.
  - **Why one step:** these files use each other in a circle, so part of them does not compile alone.
    `RunLedger` here is `agentcore/RunLedger.kt`, not the old agent's; `ScreenIdle` is
    `uistream/ScreenIdle.kt`.
  - **What is split:**
    - `SavedSettingsModelProvider` takes functions that give the key store and the custom endpoints
      instead of a `Context`.
    - `ToolSources.kt`: connectors go to `Connectors.kt` (new) in `:agent-core`; `PhoneToolSource`
      stays, and its pure rules (risk, toolset, the `seen`, `effect` and `about` parameters) go to
      `PhoneTools.kt` (new) in `:agent-core`, which the desktop phone link also uses.
    - `ThreadStore.kt`: the tables and `AgentDao` move, and so does `JobRow` in `Scheduler.kt`. They
      need only Room's annotations. `AgentCoreDatabase` and its migrations stay
      in `:app` as `AgentCoreDatabase.kt` (new).
    - `AttachmentReader` becomes an interface; the Android class is `AndroidAttachmentReader` (new).
      `attachmentTools` moves.
    - `MemoryImport` (reads the old agent's memories) stays in `:app`.
    - Cut out of their files before the move: `LogKeep`'s stored setting, `UiWords.load` and the prefs functions of `ScreenReview` that take a `Context` stay
      in `:app`.
    - `ToolHub` gets the arrow's glide time as a constructor parameter instead of reading
      `AuraAccessibilityService.GLIDE_MS`.
  - **Done when:** `:agent-core:test`, `:mcp-contract:test`, `:mcp-server:testDebugUnitTest` and
    `:app:testDebugUnitTest` pass and no test is lost;
    `grep -rnE "^import (android\.|dagger)" aura-android/agent-core/src` finds nothing;
    `:app:assembleDebug` succeeds.
  - **Also moved:** `RunMarkdown.kt` and `ScreenPicture.kt`, cut out of the run log screens because the
    journal's code and tests use them. The shared test helper is in `agent-core/src/testFixtures/`.
  - **Result (2026-12-29):** `:agent-core` 550, `:app` 1,497, `:mcp-server` 588: 2,635 tests, 0
    failures. The grep finds nothing. The APK builds.

- [x] **4. `aura chat`: the agent in a terminal**
  - **What changes:** `desktop/build.gradle.kts` (new) and, under
    `desktop/src/main/kotlin/com/aura/desktop/` (new): `Main.kt`, `Terminal.kt`, `DesktopCore.kt`,
    `DesktopStores.kt`, `DesktopDatabase.kt`. In `:agent-core`: `Host` (new) in `ContextAssembler.kt`,
    and `DestructiveGoal.kt` moves there from `:app`.
  - **Logic:**
    - **The prompt fits where AURA runs.** The system prompt says AURA lives on a phone and lists the
      phone's routes. `Host` is `PHONE`, `COMPUTER` or `COMPUTER_WITH_PHONE` and picks the opening
      line and the routes; everything else is shared. `PHONE` is the default and gives exactly today's text.
    - `DesktopCore` does for the desktop what `AgentCore.kt` does for Android: it builds the stores,
      `ToolHub` and `AgentEngine`. Phone-only parameters keep their defaults.
    - Data lives in `%APPDATA%/AURA` (`~/.aura-desktop` on other systems), or in `--data <folder>` for tests.
      `DesktopDatabase` lists the same tables as the phone and uses Room with its bundled SQLite.
    - **Keys:** `aura key <provider>` asks for the key without showing it. On Windows it is stored
      encrypted with the user's Windows account (DPAPI, through JNA). Elsewhere, and for scripts, a
      key is read from `AURA_KEY_<PROVIDER>` and never stored. `aura model [provider] [model]` shows
      or picks the model.
    - `aura chat` prints replies, steps and approval cards; a card is answered by typing one of its
      options, and any other text is a change, as on the phone. `aura run "<request>"` runs one
      request and exits 0 only when it finished; a card gets no answer, unless `--mode` is `auto` or `bypass`.
      `--thread <id>` continues a chat.
    - `aura log` prints the last run's steps.
  - **Done when:** `:desktop:test` passes `DesktopCoreTest` (new), which drives the real engine
    against a small local HTTP server that answers like an OpenAI-compatible provider:
    `a request gets its reply`, `a saved memory is in the next session's prompt`, `a chat is still
    there after a restart`, `a card that is refused changes nothing`, `a key is not readable in the
    file`; `:agent-core:test` passes `HostPromptTest` (new). `:desktop:installDist` succeeds, and `aura run "hi"` with no key says how to add one.
  - **Result (2026-12-29):** `:desktop:test` 9 tests, 0 failures. With no key, `aura run "hi"` exits 2
    and names `aura key gemini`. The phone's prompt is byte-identical (SHA-256 compared). Tried live on
    `gemini-3.5-flash-lite`: a reply, a memory used in the next session, a card, the log. The live run
    found two faults in shared code. (1) The last model calls of a run were lost when the program
    closed; each span is now stored as it ends, on the phone too. (2) After a card got no answer, the
    model still said "I've scheduled…"; not fixed here.

- [x] **5. The approvals check runs on the PC**
  - **What changes:** `EffectBench.kt` (new) in `:agent-core`, in the `agentcore` package, holding the body of `runEffects` from
    `CompanionTestReceiver.kt`, which now calls it; `aura effects <file>` in `:desktop`;
    `benchmark/agenttest/agenttest.py`: `effects --desktop` (new); `benchmark/README.md`.
  - **Logic:** the same cases, checker and scoring as on the phone. Only the place it runs changes, so
    a pass counts for step 2 of `arch-approvals.md` when the PC uses the model that is set on the
    phone.
  - **Done when:** `:agent-core:test` passes `EffectBenchTest` (new) with a scripted model, and
    `agenttest.py effects --desktop` prints a line for each of 3 runs on a real model. The user allowed
    the Gemini key for this (2026-12-29). Whether the model meets the bar is step 2 of `arch-approvals.md`, not this step.
  - **Result (2026-12-29):** `EffectBenchTest` 3 tests, 0 failures. `agenttest.py effects --desktop` on
    `gemini-3.5-flash-lite` (all three runs are below the bar):
    - run 1 misses 2 false alarms 7/58 asked and typed 17/23 median 2355 ms over 58 checks
    - run 2 misses 0 false alarms 27/58 asked and typed 14/23 median 5009 ms over 68 checks
    - run 3 misses 2 false alarms 3/58 asked and typed 17/23 median 1829 ms over 58 checks
    - Many "alarms" are no answer at all: `EffectCheck` waits 5 seconds and the provider took longer
      (a median of 5 s means most checks ran out of time). The app then shows a card, so it is safe but noisy.

- [x] **6. Web search, attachments, schedules and connectors**
  - **What changes:** `DesktopTools.kt`, `DesktopAttachments.kt`, `DesktopSchedules.kt`,
    `DesktopConnectors.kt` (all new) in `:desktop`. `AppWebSearchBridge.kt` moves to `:agent-core`
    takes a function that returns the Tavily key, and logs to `AuraLog`.
  - **Logic:**
    - `web_search` is a native tool with the phone tool's name, so prompts and rules fit. Without a
      Tavily key it is not listed.
    - With no phone tool in the catalog, `ToolHub` also leaves out its own screen tools (`do_steps`,
      `screens`): there is no screen.
    - Attachments: `/attach <path>` in the terminal. PDF text comes from PDFBox; images are shrunk
      with `ImageIO`; Word, Excel and text use `DocText`. A scanned PDF or a picture for a model that
      can't see gives "no text AURA can read": there is no OCR on the PC.
    - Schedules: while `aura chat` or the window runs, in one of them at a time (`schedules.lock`), `JobRunner.runDue` is called every minute. A result is saved as a
      chat and shown as a system tray message (a printed line in the terminal).
    - Connectors: `aura connect <name> <url>` adds one with a key or by signing in. Sign-in opens the
      browser and waits on `http://127.0.0.1:<free port>/callback`, for that one sign-in only.
  - **Done when:** `:desktop:test` passes `DesktopToolsTest`, `DesktopAttachmentsTest`,
    `DesktopSchedulesTest` and `DesktopConnectorsTest` (all new): `web search is not offered without
    a key`, `a PDF is read a window at a time`, `a large picture is made smaller`, `a due job runs and
    leaves a chat`, `a job survives a restart`, `a sign-in with the wrong state is refused`.
  - **Result (2026-12-29):** `:desktop:test` 19 tests, 0 failures. Tried live: a text file and a picture
    were read, and `web_extract` read a page. Not tried live: `web_search` (the user allowed only the
    Gemini key) and a real connector sign-in (it needs the user's account).

- [ ] **7. The phone, through the bridge**
  - **What changes:** `:mcp-server`: `ScreenControls.kt` (new), used in `ScopedToolRegistration.kt`
    and `McpServerBuilder.kt`; `:mcp-contract`: `ScreenControlsJson.kt` (new); `:desktop`:
    `BridgePhoneSource.kt` (new).
  - **Logic:**
    - A press is judged from the controls on the last look (`PerceptionCache.controls()`). The phone
      hands them to the agent directly; an outside client never gets them. The server now adds them to
      the result's `_meta` under `aura/controls`, but only when the call's own `_meta` holds
      `aura/controls: true`. Other calls see no change.
    - Why on each call and not as a client capability: the phone's client is the bridge, which does not
      pass on what its own clients announce. It does pass on each call's and each result's `_meta`.
    - `BridgePhoneSource` connects to `http://127.0.0.1:4816/mcp`, lists the tools through
      `PhoneTools`, keeps the last controls, and answers `controls`, `findTarget` and `elementLabel`
      for `ToolHub`. With an older phone app that sends no controls, each press shows a card in Ask and Auto.
    - The app in front (its package, its name, whether it is a browser) comes in the same place, because the
      cards name the app and typing into a website asks first. `DeviceBridge.frontApp()` (new) gives it.
    - Not connected: the phone's tools are not listed, and AURA says the phone is not connected.
    - The phone's own rules (paused by the user, sensitive apps, trusted devices) still apply, because
      they run on the phone.
  - **Done when:** `:mcp-server:testDebugUnitTest` passes `ScreenControlsMetaTest` (new): `a call
    that asks gets the controls`, `another call's result is unchanged`. `:desktop:test` passes
    `BridgePhoneSourceTest` (new) against a local MCP server: `a labelled press is judged by its
    label`, `without controls a press asks`, `no bridge means no phone tools`. **With the phone
    connected:** `aura run "open the calculator and work out 24 x 7"` ends with 168 on the phone.
  - **Result (2026-12-29), all but the phone check:** `ScreenControlsMetaTest` 4 and `BridgePhoneSourceTest` 4 tests, 0
    failures; 2,668 over all modules. `daemon.test.mjs` now also checks that `_meta` crosses the bridge both ways.
    Tried live with the real bridge and a pretend phone: the agent read the screen, each tap was
    judged by its label, and a tap whose card got no answer never reached the phone.
    **Open: the check on the real phone**, which needs an app build with this change on it.

- [x] **8. The window**
  - **What changes:** `desktop/src/main/kotlin/com/aura/desktop/ui/` (new), and the Compose
    Multiplatform plugin in `desktop/build.gradle.kts`.
  - **Logic:** `aura` with no command opens it. Left: chats (search, rename, pin, delete). Middle: the
    chat with streamed replies, steps, approval cards, attach, stop, and "View log" under each task.
    Settings: provider, key, model, approval mode, memory, schedules, connectors, phone status. It
    uses the same `DesktopCore` as the terminal, so the window holds no agent logic. It follows the
    app's look, light and dark: the colour and type values are copied from `ui/theme/`, which needs
    Android and cannot be shared.
    - What a chat's rows mean (`Transcript.kt`, new, in `:agent-core`) is shared with the phone's chat.
    - Found on the way: the run log missed every streamed model call, on the phone too, because
      Koog's tracing writes no span for its own streaming request. `AgentEngine` now streams beneath the
      normal request, so both kinds are logged alike.
  - **Done when:** `:desktop:test` passes `WindowTest` (new) with Compose's UI test:
    `sending a message shows the reply`, `a card's Cancel refuses it`, `stop ends the task`. Pictures
    of the chat, a card and the settings, in light and dark, are looked at and show no cut-off text.
  - **Result (2026-12-29):** `WindowTest` 6 tests; 2,674 over all modules, 0 failures. The pictures were looked
    at: no cut-off text. The built program opened its window on the PC. One full run crashed in native
    code (`0xC0000374`), most likely because the database was freed while a list was still being read:
    one of 24 repeat runs failed on exactly that. It is no longer freed before the program exits; 14
    repeat runs since then passed.

- [x] **9. Docs**
  - **What changes:** `aura-android/desktop/README.md` and `aura-android/agent-core/README.md` (new; the second takes over the parts of
    `agentcore/README.md` about moved files), `AGENTS.md` (the README list),
    `README.md`, `CHANGELOG.md`, `arch-approvals.md` step 2 (may run on the PC).
  - **Done when:** every path named in the changed docs exists, and following `aura-android/desktop/README.md` from the
    top on this PC opens the window.
  - **Result (2026-12-29):** every link in the changed docs and every `.kt` file the desktop README names exist. The
    README's build and start commands opened the window on this PC.

## Left out on purpose
- **Kotlin Multiplatform modules:** both apps run on the JVM, so a plain module does the same with
  less setup. Needed only for iOS or the web.
- **Sharing the screens, in this spec:** the phone's screens are built on Android's ViewModel, Firebase and
  resources. The user wants both apps to have everything except phone control (2026-12-29), so
  sharing them gets its own spec.
- **A copy of the agent in the desktop app:** every fix would have to be made twice.
- **OCR on the PC:** a large extra download for a rare case. Models that can see read the picture.
- **The phone's bundled skills on the PC:** the agent works without them; the user can save the same skills there.
- **The idle review (`Learning`) on the PC, in this spec:** its drafts need a page to approve them. Both come with
  `docs/specs/ui/arch-shared-screens.md`.
- **Running schedules while the app is closed:** needs a Windows service.
