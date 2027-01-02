# One set of screens for the phone and the PC

> **Status:** in progress. **Written:** 2026-12-29. **Branch:** feat/shared-screens.

## Goal
The phone app and the desktop app run the same agent (`:agent-core`), but their screens are separate
code. The PC window was written by hand and lacks much of what the phone has. The user expects "both
must have everything each other have, only the phone control part must not be shown" on the PC, and
that a screen is built once.

## End product
On the PC, `aura` opens the phone's own chat, with the chat list always open on the left. Reply buttons,
find in chat, files, edit and regenerate, the model sheet and the `/` menu are all there. The agent page,
memory, skills, connectors, schedules, run logs, model, API keys and appearance pages are the phone's
pages. A row that only makes sense on a phone is not shown. The settings list itself is the PC's own.

On the phone nothing looks or behaves differently. A change to a shared screen shows up in both apps.

Decided with the user (2026-12-29): the chat list stays open on the PC; the PC gets read aloud and no
other voice feature (Windows has its own dictation, Win+H); the PC has no account.

## Out of scope
- **Phone-only pages stay in `:app`:** the overlay, voice, wake word, onboarding, permissions, restricted
  apps, MCP server, trusted devices, phone status, app maps, activity, eval, tools and hooks. The last two list the
  phone's tool server and the older loop. The settings list (`MonoSettingsScreen.kt`) stays too: 12 of its 19 rows
  are phone-only, and it signs in with Firebase. The PC has its own short list, built from the shared rows.
- **Any new look for the shared screens.** This moves them; it does not redesign them. Step 8 changes only the PC's own parts.
- **Voice talk and Google sign-in on the PC**, decided above.

## How it fits
```
aura-android/shared-ui/src/     the screens: one folder, compiled into both apps
   ├── :app       + AndroidPlatform, ViewModels, navigation, phone-only pages
   └── :desktop   + DesktopPlatform, the window
```
- **A folder, not a module.** Both apps add it with `srcDir`. A Kotlin Multiplatform module cannot use
  `:agent-core` from its common code, because that is a plain JVM module, and would move the phone to a newer Compose.
  Tried on 2026-12-29: one file using the drawer, bottom sheet, blur (haze 1.6.10), icons and clipboard compiled in both.
- An Android import in `shared-ui/` does not compile in `:desktop`. That keeps the folder clean.
- Files move with `git mv` and keep their package names, so callers do not change.
- Shared screens reach their app through two things only:
  - `AppCore` (new, in `:agent-core`): the stores and settings a screen reads. `AgentCore` and
    `DesktopCore` both implement it.
  - `Platform` (new, in `shared-ui/`), given by each app's `platform()`: open a link or a file, save or share a file, pick
    files, load a picture at a size, a short notice ("Copied"), read aloud, and slots an app may fill with its own
    content (dictation, a contact's buttons, a screen that screenshots cannot capture). An ability an app does not have is null, and its button is not shown.
    File sizes and "5 minutes ago" come from the app, so the phone keeps Android's own words.

## Steps
Paths are relative to `aura-android/`. `P/` is `app/src/main/java/com/aura/aura_ui/`. Rules for every step:
- The phone looks the same: `PhonePicturesTest` (step 1) draws each moved page before and after the step, and
  `shared-ui/compare_pages.py <before> <after>` (new) prints `0 of N pages differ`. A page is added to the test **before** it moves.
- No test is lost: the total stays at or above 2,674, with 0 failures.
- The desktop pictures (`desktop/build/window/`, light and dark) are looked at: no cut-off text.
- `AGENTS.md` and the folder READMEs are updated in the same commit.

- [x] **1. The folder, the look and the building blocks**
  - **What changes:** `shared-ui/README.md` and `shared-ui/compare_pages.py` (new); `srcDir` in `app/build.gradle.kts` and
    `desktop/build.gradle.kts`, which also gets haze and the extended icons. `PhonePicturesTest` (new, `:app`).
    Moved from `P/`: `ui/theme/AuraTheme.kt`, `Capsule.kt`, `AuraWarm.kt`, and from `presentation/components/`
    `AuraKit.kt`, `MonoList.kt`, `MonoComponents.kt`, `AuraSwitch.kt`, `CapsuleComponents.kt`, `AuraScreenScaffold.kt`.
  - **Logic:** first the test, with the pages as they are, run twice: the two sets must be identical, or the test
    proves nothing. Then the move. What needs Android leaves the moved files:
    - `overlayIsDark(context)` and the status-bar code in `Theme.kt` stay in `P/ui/theme/`.
    - `AppearanceStore` reads a `KeyValueStore`; the phone passes `SharedPreferences.asStore()` over its prefs file
      `aura_appearance`, so nobody's theme changes.
    - Fonts and the AURA mark: `AuraAssets.kt` (new) in each app, with the same names. The PC reads the phone's own files.
    - The film grain is drawn from the same numbers into a Compose bitmap, without `android.graphics`.
    - The desktop's `ui/Theme.kt` is deleted here, so there is never a second look. Its other `ui/` files import the
      shared names, which are the same (`LocalAura`, `AuraType`, `AuraShape`), until step 3 deletes them.
  - **Done when:** the pictures of the agent page and appearance are identical before and after. `:desktop:test` passes
    `SharedLookTest` (new): `a section with rows and a switch is drawn, light and dark`.
    `:app:testDebugUnitTest --tests "*AuraThemeTest" --tests "*MonoTokensTest"` passes.
  - **Result (2026-12-29):** all pages steps 3 to 5 move are drawn already, 21 in light and dark. Two runs: `0 of 42 pages
    differ`. The move: `0 of 38 pages differ` (4 were added after it, before their own pages move). `SharedLookTest`
    passes and its pictures were looked at. 2,696 tests, 0 failures.
  - **Also changed:** Robolectric 4.11.1 to 4.16, because the old one cannot draw on Windows. Tests that named no Android version
    had been running on 4.4; they now run on 14, with an in-memory key vault (`FakeKeystore`, new) where they store keys.

- [x] **2. `AppCore`: what a screen may ask of its app**
  - **What changes:** `AppCore.kt` (new, `:agent-core`); `P/agentcore/AgentCore.kt` and
    `desktop/src/main/kotlin/com/aura/desktop/DesktopCore.kt` implement it.
  - **Logic:** it lists only what the screens of steps 3 to 5 use: threads, engine, broker, memory, skills,
    learning, jobs, telemetry, connectors, sign-in, keys, endpoints, approval mode, talk style, the two "never" lists, the
    briefing, log keeping, the web-search key, and the interrupted task. `DesktopCore` gains the ones it lacks. It now runs the idle
    review (`Learning`) too, which was left out only because the PC had no page to approve what it learns.
  - **Done when:** `:desktop:test` passes four new tests in `DesktopCoreTest`: `a denied person is never messaged`, `the talk style reaches the
    prompt`, `a task the program died in is offered again`, `old logs are deleted after the days the user chose`.
  - **Result (2026-12-29):** the four pass. The two "never" lists, talk style and approval mode are one class for both apps,
    `AgentChoices` (new, in `AppCore.kt`). 2,701 tests, 0 failures; `0 of 42 pages differ`.
  - **Also changed:** a mark for a running task is one file per chat on the PC, because two open AURAs share the folder; one
    that another open AURA is still running is not offered (`a task another open AURA is running is not offered`). The desktop's tests no
    longer reach a real bridge on this PC. With no bridge running, a message no longer waits for Windows to refuse the port twice.

- [x] **3. The chat**
  - **What changes:** `Platform.kt` (new); `P/platform/AndroidPlatform.kt` (new);
    `desktop/.../DesktopPlatform.kt` (new). Moved from `P/agentcore/`: `ChatUi.kt`, `ChatCards.kt`, `ChatDrawer.kt`,
    `ChatList.kt`, `ChatFind.kt`, `ChatAttachments.kt`, `ModelSheet.kt`, `CodeBlocks.kt`. The desktop's
    `ui/Chat.kt`, `Desk.kt` and `Sidebar.kt` are deleted; `Parts.kt` goes with the old Settings page in step 5.
  - **Logic:** the logic of `ChatViewModel` becomes `ChatState` (new), a plain class over `AppCore` and a
    coroutine scope. The phone keeps `ChatViewModel` as a holder, so rotation and notification taps
    work as before, and gives it what only it has: hand-over to the overlay and the account. The app says whether the
    chat list is a drawer (the phone, tablets included, as today) or a fixed left column (the PC), and whether Enter sends.
  - **Done when:** `WindowTest`, rewritten on `ChatState`, passes its 6 tests, plus three new ones: `editing the last message replaces it`, `find goes
    to the match`, `the model sheet changes the model`. The phone's pictures of an empty chat, a chat with steps, cards and code, and the
    drawer are identical.
  - **Result (2026-12-29):** `WindowTest` passes its 9. `0 of 44 pages differ`, with a new picture of files, attachments and a waiting
    card. 2,705 tests, 0 failures.
  - **Differs from the plan:** each app supplies a function `platform()` instead of a `LocalPlatform`, as it does for the look, so a page
    cannot be drawn without one. File sizes and "5 minutes ago" come from the app too: the phone keeps Android's own words. `AuraRoutes` and
    the rule that hides missing pages (`LocalHasRoute`) came here from step 5, because the list beside the chat needs them. The
    phone's part of the screen is `PhoneChat.kt` (new).
  - **Changes on the phone:** while a card waits, the status line says "Waiting for you" and no longer that the step was done. Opening an
    attachment uses the user's default app and no longer asks for one each time.

- [x] **4. The agent's pages**
  - **What changes:** moved from `P/agentcore/`: `AgentPages.kt`, `RunDetail.kt`, `RunLogUi.kt`, `ScreenPictureView.kt`,
    `ConnectorsUi.kt`, and `TraceFormatting.kt` from `P/presentation/screens/trace/`. `McpEnvelopeText.kt` moves to `:agent-core`.
    `AppMapPages.kt` stays, and so does `MemoryImport.kt`: it reads the old agent's memories, which only a phone has.
  - **Logic:** `AgentPagesViewModel` becomes `PagesState` (new) in the same way; the app-map part stays on the phone.
    Export shares a file on the phone and saves it with a dialog on the PC. Connector sign-in goes through
    the app: a link back into the app on the phone, `SignInRedirect` (in `DesktopConnectors.kt`) on the PC. Composio's logos load through `Platform`.
  - **Done when:** `:desktop:test` passes `PagesTest` (new): `a drafted skill can be kept`, `a memory is edited and pinned`, `a run opens
    with its steps`, `a schedule is added and cancelled`, `deleting logs removes them`. The phone's pictures of each moved page are identical.
  - **Result (2026-12-29):** `PagesTest` passes its 5, twelve runs in a row. `0 of 44 pages differ`. 2,710 tests, 0 failures. The desktop's pictures
    were looked at. The Connectors picture shows logos from the web: with a slow network it can differ by those alone; draw it again.
  - **Changes on the phone:** adding a server without a key, when that server refuses, now opens its sign-in page instead of only
    saying that it failed. The phone's part of the pages is `PhonePages.kt` (new).

- [x] **5. Settings**
  - **What changes:** moved: `AgentHubScreen.kt`, `ProviderSettingsScreen.kt`, `ApiKeysScreen.kt`,
    `AppearanceScreen.kt`, `LegalScreens.kt`, `LegalCopy.kt`. The desktop's `ui/Settings.kt` becomes its list of rows and loses its pages.
  - **Logic:** `LocalHasRoute` (step 3) says which routes the app has. A row to any other is not drawn; that
    is the one rule that hides phone-only parts. The PC adds one row of its own, "Phone": connected or not, and how to
    connect. The key editor's screenshot protection stays on the phone through `Platform`. Keys on a PC that cannot
    store them safely keep today's message.
  - **Done when:** `:desktop:test` passes `SettingsTest` (new): `no phone-only row is shown`, `every row opens a page`, `a saved key makes AURA
    ready`, `Bypass needs a second click`, `the theme is kept after a restart`. The phone's pictures of the moved pages are identical.
  - **Result (2026-12-29):** `SettingsTest` passes its 5, `0 of 44 pages differ`, 2,716 tests with step 6, 0 failures. The desktop pictures were looked at.
  - **Differs from the plan:** the notification digest row is the phone's own (`PhoneAgentHub.kt`, new). On the PC the privacy policy and
    terms are the phone app's words, and Settings says so. A key saved on the PC selects its provider when none works yet.
  - **Tried in the real window (2026-12-29),** built from this branch, on an empty data folder and with no phone: a drafted skill was kept, a
    question was answered by Gemini, its run log was saved through the system's dialog, and the light theme was there after a restart.
    Found and fixed there: the Model page offered the first model in the list, not the one in use, so Save would have changed it.
  - **Changes on the phone:** the agent page and the Model page show the model in use before one was ever saved. The list of providers to add a key for scrolls on a short screen, and the theme tiles stop growing at 360 dp (tablets).

- [x] **6. Read aloud on the PC**
  - **What changes:** `desktop/.../WindowsVoice.kt` (new).
  - **Logic:** Windows' own voice, through its built-in speech service (`SAPI.SpVoice`), run by PowerShell. The text goes in on
    standard input, never on a command line, so a reply cannot run as a command. A file to write the sound to instead of
    the speakers (`SAPI.SpFileStream`) is a parameter, which is how it is tested. Not on Windows: null, so no button.
  - **Done when:** `:desktop:test` passes `WindowsVoiceTest` (new): `a reply with quotes and $() is spoken as text` (written to a sound file, which is
    not empty, with no other effect) and `stop ends it`.
  - **Result (2026-12-29):** both pass. Closing the window stops the voice too. Not yet heard through the speakers by a person.

- [ ] **7. The phone check and the docs**
  - **What changes:** `shared-ui/README.md`, `P/presentation/README.md`, `P/agentcore/README.md`, `desktop/README.md`,
    `CHANGELOG.md`.
  - **Done when:** `python shared-ui/check_docs.py` (new), over the changed docs' links and `.kt` names, prints `0 missing`. **With the phone connected** (told to the user first): send a message,
    answer a card, open each moved page, rotate, change the theme, and tap a notification that opens a chat. Each works.
  - **So far (2026-12-29):** the docs are done, `0 missing`. The phone check waits for a connected phone.

- [ ] **8. The phone in the PC's chat, and better things to ask**
  - **Asked by the user (2026-12-29):** "in pc version if phone is connected show a connected and device name and details in chat screen",
    and the preset prompts on the new chat page "can be improved".
  - **What changes:** `McpResources.kt` and `DeviceStatus` (`:mcp-server`), `AppDeviceBridge.kt` (`:app`); `BridgePhoneSource.kt`,
    `ui/PhoneChip.kt` (new), `ui/Ideas.kt` (new), `ui/Window.kt`, `ui/Settings.kt` (`:desktop`); `ChatUi.kt` (shared), `PhoneChat.kt`.
  - **Logic:**
    - The phone's `aura://device/status` also says its name ("OnePlus Nord 4"), Android version, battery and charging. A phone app without
      these still shows its model code and an Android version worked out from the API level.
    - The PC reads that resource, not the tool `get_device_status`: a tool call counts as driving the phone and shows there.
    - `BridgePhoneSource.info` holds the connected phone, or null. While the window is open it asks the bridge's `/health` every 5 seconds,
      which never wakes the phone, and reads the details on connecting and then once a minute.
    - The chat's top bar shows a chip on the left: a green dot and the phone's name, or "No phone". A click opens the details: Android,
      battery, whether AURA can tap, or how to connect. The Settings row shows the same state.
    - The new chat page has two short lists with icons: "On this PC" and, beside it, "On your <phone>". With no phone the second list
      says how to get it. A pick still only fills the message box.
    - `ChatPage` gets a slot in its top bar (`leading`), and `ideas` draws its own card. The phone passes the same card as before.
  - **Done when:** `:desktop:test` passes `PhoneInChatTest` (new): `a connected phone is named in the chat`, `without a phone the chat says so`,
    `the chip follows the phone coming and going`, `an idea fills the message box`; `BridgePhoneSourceTest` passes `an older phone app is named by its model`;
    `:mcp-server` passes `DeviceStatusResourceTest` (new); `compare_pages.py` prints `0 of 44 pages differ`; and the real window names the connected phone.

## Left out on purpose
- **Kotlin Multiplatform:** see "How it fits".
- **Running the desktop window's own screens beside the shared ones:** two sets is the problem being fixed.
- **A flag that says "this is the PC":** screens ask whether an ability or a page exists, so a new app needs no new checks.
- **Moving the phone-only pages:** nothing on the PC would show them.
