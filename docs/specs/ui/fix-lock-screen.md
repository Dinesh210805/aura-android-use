# Nothing of AURA shows over a locked phone except the unlock prompt

> **Status:** in progress. **Written:** 2026-12-30. **Branch:** fix/lock-screen.

> Since `docs/specs/voice/feature-locked-phone.md`, the wake word can also hold a short talk on the locked phone, in the same
> `UnlockPromptActivity`. It shows nothing of the user's. With that switched off, this spec describes what happens.

## Goal
Today the whole app can show over a locked phone. Anyone holding the phone can tap an AURA
notification and read the chats, the settings and the MCP pairing PIN without unlocking.

Root cause: in `AndroidManifest.xml`, `MainActivity` has `android:showWhenLocked="true"` and
`android:turnScreenOn="true"`. They are there for one screen only, the wake-word prompt "Unlock to
talk to AURA", but they apply to every page `MainActivity` shows.

The same sharing causes a second fault. `MainActivity.handleWakeWordUnlockRequest` replaces the page
that was open and then calls `finish()`, so a wake word on a locked phone closes the open chat.

The user wants: an AURA notification on a locked phone asks for the unlock before any AURA page
shows, and the wake word still shows its prompt over the lock screen.

## End product
The phone is locked, with a chat open in AURA behind the lock.
- Tapping an AURA notification about a chat brings up the phone's own PIN or fingerprint screen. After the
  unlock, that chat opens. Nothing of AURA was visible before.
- Saying "Hey AURA" lights the screen and shows "Unlock to talk to AURA" over the lock screen. After
  the unlock the overlay opens and listens, and the chat is still open in the app behind it.

## Decided with the user
- The prompt gets its own small activity instead of lock-screen flags switched on and off inside
  `MainActivity`. `MainActivity` then has no way to show over the lock.
- The fix is built on a branch from `main`. `openMcpCenter()` is simplified after the fix reaches
  `feat/live-call`, the only place it exists.

## Out of scope
- `ScreenWakeActivity`: it shows nothing and closes itself after half a second.
- The overlay service's own windows, and answering a question from its notification.
- The Approve button on the pairing notification (`McpApprovalNotifier`). It goes to a service, not
  to `MainActivity`, so this fix does not change it. It needs its own spec.

## The other ways into MainActivity
None needs its own guard: they all open `MainActivity`, which no longer shows over the lock. The
table is for `main`; the computer notice on `feat/live-call` is step 3.

| Way in | On a locked phone after the fix |
|---|---|
| Notification taps: `AgentCore.notify`, `Reminders`, `McpApprovalNotifier`, `McpHealthNotifier`, `LiveUpdateNotificationHelper`, `GateEnforcer.notifyBlocked`, and every notification of `AuraOverlayService` and `WakeWordListeningService` | Android asks for the unlock, then opens the page |
| Started by code: `NAVIGATE_TO_SETTINGS` (`AuraOverlayService`, `onSettingsClick`), `REQUEST_SCREEN_CAPTURE` (`CommandExecutor`), `NAVIGATE_TO_EVAL` (`EvalController`), `GateEnforcer.openBlockScreen` | The page waits behind the lock and is there after the unlock. `CommandExecutor` returns its "permission required" error at once, so nothing hangs |
| Android's accessibility settings (`settingsActivity` in `aura_accessibility_service.xml`) | Only reachable on an unlocked phone |
| The `aura://mcp/oauth` link | Handled as before; no page shows over the lock |

## Steps

- [x] **1. The prompt moves to its own activity, and MainActivity loses the attributes.** One commit, so the
  prompt is never broken in between.
  - **What changes:**
    - `services/UnlockPromptActivity.kt` (new): takes `UNLOCK_PROMPT_MS`, `requestUnlock` and
      `showUnlockPromptUI` from `MainActivity`, with the same text and look.
      The `SDK_INT < O` check in `requestUnlock` is dropped: `minSdk` is 26, so it never runs.
    - `AndroidManifest.xml`: remove both attributes from `MainActivity`. Add `UnlockPromptActivity`
      with `exported="false"`, `showWhenLocked="true"`, `turnScreenOn="true"`,
      `excludeFromRecents="true"`, `launchMode="singleTask"`, `taskAffinity=""` and
      `theme="@style/Theme.Aura_Transparent"`.
    - `MainActivity.kt`: delete `handleWakeWordUnlockRequest`, the moved code, both
      `UNLOCK_AND_SHOW_OVERLAY` branches (`onCreate`, `onNewIntent`) and imports left unused.
    - `WakeWordListeningService.launchUnlockActivity`: starts `UnlockPromptActivity`, with no extra.
      Update the KDoc of `UNLOCK_WAIT_MS`, `requestUnlockAndShowOverlay` and `launchUnlockActivity`
      where they name `MainActivity`.
    - `presentation/README.md`: add the prompt to the entry-point table, hosted by
      `services/UnlockPromptActivity.kt`; check the page against the code and bump **Last reviewed**.
    - `LockScreenManifestTest` (new, in `app/src/test`): reads `src/main/AndroidManifest.xml`.
  - **Logic:**
    ```
    onCreate:    on API 26 only, set FLAG_SHOW_WHEN_LOCKED and FLAG_TURN_SCREEN_ON
                 (the manifest attributes need API 27); show the prompt; ask()
    onNewIntent: ask()        # a second wake word reuses the prompt already on screen
    ask():       requestDismissKeyguard; cancel the old timer; start a new one that
                 finishes the activity when the phone is unlocked or after 30 s
    ```
    `FLAG_DISMISS_KEYGUARD` is not carried over: `requestDismissKeyguard` does its job on API 26 too.
    The empty `taskAffinity` gives the prompt its own task, so closing it does not touch or bring
    forward the app's task. Opening the overlay after the unlock stays with
    `WakeWordListeningService.awaitUnlockThenListen`.
  - **Done when:** (the build needs the git-ignored `app/google-services.json` and
    `local.properties`, copied from the main checkout) from `aura-android/`,
    `./gradlew :app:testDebugUnitTest --tests "*LockScreenManifestTest"` passes, having failed
    before the manifest change. It checks that `UnlockPromptActivity` is the only activity in the
    manifest with `showWhenLocked` or `turnScreenOn`, and that it is not exported. Then
    `./gradlew :app:testDebugUnitTest :app:assembleDebug` ends in `BUILD SUCCESSFUL`, and
    `grep -rn UNLOCK_AND_SHOW_OVERLAY app/src` finds nothing.

- [ ] **2. Proof on the locked phone.**
  - **What changes:** nothing in code. The debug build goes on the phone, with the user's yes first.
    The phone has a PIN, and `adb shell dumpsys trust` shows `deviceLocked=1` before each check.
    Notifications are tapped by hand, because `am start` skips Android's own unlock request.
  - **Done when:** all of these are seen on the device:
    1. With a build of `main`, before the fix, tapping an AURA notification shows an AURA page over the lock.
    2. With the fix, the same tap asks for the unlock first and then opens the page. Checked with a
       chat open in the app, and again with AURA swiped away from recents.
    3. `adb shell am start -n com.aura.aura_ui.feature.debug/com.aura.aura_ui.MainActivity` shows no
       AURA page over the lock.
    4. "Hey AURA" shows the prompt over the lock screen, with the screen on and with it off. After
       the unlock the overlay listens, and the chat that was open is still open.
    5. With the prompt showing, tapping an AURA notification asks for the unlock, and the page it
       opens stays open.

- [ ] **3. `openMcpCenter()` loses its guard, on `feat/live-call`.**
  - **What changes:** needs step 1 merged into `feat/live-call` first. Then delete `openMcpCenter()` in
    `MainActivity.kt`. Its two callers call
    `showAppShell(startDestination = AuraRoutes.SETTINGS_MCP_CENTER)` directly.
  - **Logic:** the guard turned off the manifest attribute, which is gone, and asked for the unlock,
    which Android now does when the notification is tapped.
  - **Done when:** on the locked phone, Open on the computer notice (`ComputerNoticeNotifier`) asks
    for the unlock and then shows the MCP Center, and `grep -rn openMcpCenter app/src` finds nothing.

## Left out on purpose
- **Lock-screen flags switched at runtime in `MainActivity`:** one missed clear shows the whole app
  over the lock again, and the prompt would still close the open page.
- **A keyguard check in each notification or page:** many guards for one cause, and the next new
  notification would miss it.
