# AURA helps on a locked phone

> **Status:** in progress. **Written:** 2027-01-02. **Branch:** feat/locked-phone.

The user saw the rules below in the chat and asked for the spec and the whole feature, calls
included, without an interview.

## Goal
"If the phone is locked, what can I do? Can we make calls, turn on the torch and the basic things
Google Assistant can do?" Today: nothing. "Hey AURA" on a locked phone only shows "Unlock to talk to
AURA" (`UnlockPromptActivity`).

The risk decides the design. The wake word listens for a phrase, not for the owner's voice, so anybody near
the phone can use whatever works without an unlock.

| Without an unlock | Only after the user turns it on | Always needs the unlock |
|---|---|---|
| Torch, media volume, play/pause/next, alarms, timers, time, battery, questions about the world | Calls, to people the user picked. Reading notifications aloud | Messages, opening apps, the screen, chats, memory, files, connected services, everything else |

## End product
The phone is locked on a table. "Hey AURA." The screen lights up and shows "Listening" over the lock
screen. "Turn on the torch." The torch is on, AURA says "The torch is on" and listens eight seconds more.
"Call Mom." AURA says "Calling Mom", stops listening, and the phone calls her. (Mom was picked before on the
page On-device agent → On the lock screen.)

"Message Ravi that I'm late." AURA says "Unlock to do that", shows those words and asks for the
fingerprint. After the unlock the overlay opens and AURA carries on with that request, with its usual
approval card. Nobody unlocks: after 30 seconds, or when the screen goes off, the request is forgotten.

## Out of scope
- Recognising the owner's voice. It needs a speaker model of its own; the choices above are safe without one.
- Gemini Live on the locked phone. A call reaches the full agent, its tasks and its memory.
- The AURA button, the assistant gesture and notifications. They keep asking for the unlock.
- Working with no internet. The model that understands the request is online.

## Steps
Run from `aura-android/`. B is `app/src/main/java/com/aura/aura_ui`, A is
`agent-core/src/main/kotlin/com/aura/aura_ui/agentcore`.

- [x] **1. An agent that holds only the locked tools.**
  - **What changes:** `A/LockedAgent.kt` (new): `LockedAgent`, `LockedTool`, `LockedStep`, `LockedReply`, `LockedNotices`
    (all new). `A/AgentEngine.kt`: `failureMessage` becomes a file-level `internal` function, so both agents say the same.
  - **Logic:** the full agent is not asked to hold back. A second, small loop never gets the other tools, so there is
    nothing to talk it into. It never touches `AgentEngine`, `ToolHub`, `MemoryStore`, skills or connectors.
    ```
    reply(words):
      up to 4 requests and 45 s:
        ask the FAST model (FALLBACK when it is down): the main one at its
            lightest thinking, because somebody is waiting for a spoken answer, with: short prompt, time and battery,
            the last 6 exchanges of this conversation, words, tools
        no tool call  -> Say(text)
        for each call: a name not in the list, or unreadable arguments -> an error, nothing runs
                       else run it; a tool may end the conversation turn with Call(contact) or Unlock
      a failed provider -> Say(failureMessage)
    ```
    `LockedTool.afterOutside` is false for calling, searching and reading notifications. Once a result holds
    text somebody else wrote (a web page, a notification; it is fenced with `Fence`), those three are gone for the
    rest of that reply. So a message cannot make AURA call somebody or send another message's text to a search.
    The 6 exchanges are only what was heard and what AURA said, never a tool's result; for a turn that read notifications, only
    that it did. An error AURA does not know is never quoted, because anybody can read the lock screen.
    Time and battery are in the prompt, so they need no tool. "Alarms" means setting one; changing or deleting needs the unlock.
    The model calls reuse `ResolvedModel`, `FallbackClient` and `ProviderOutage` (`A/ModelGateway.kt`).
    `LockedNotices.read` turns `LockedNotice`s into "app: title: text" lines. It leaves out the ones their app marked
    `VISIBILITY_SECRET`, and hides every number of 4 digits or more, also written "123 456" or "123-456", and every mix of capitals and digits
    such as "G7K2P": a login code must not be said to whoever is near, in any language.
  - **Done when:** `./gradlew :agent-core:test --tests "*LockedAgentTest*"` passes. It covers: an answer; a tool and then an
    answer; a tool that is not in the list runs nothing; unreadable arguments run nothing; after a notification was read, calling and searching are not
    offered and a call to them runs nothing; `Call` and `Unlock` end the turn with no further model request; the
    request limit; the time limit; a provider that is down; a tool's result is not in the next request's prompt; codes
    ("482913", "123 456", ten digits, "G7K2P") are hidden and a secret notification is left out.

- [x] **2. What the user allows, and the phone's side of each tool.**
  - **What changes:** `B/agentcore/LockedUse.kt` (new): `LockedUse` (the saved choices, prefs file `agentcore_locked`) and
    `LockedContact(name, number)` (in `LockedAgent.kt`). `B/agentcore/LockedTools.kt` (new): `lockedTools(...)`.
    `B/agentcore/Torch.kt` (new): `setTorch` and `torchTool`. `B/agentcore/AgentCore.kt`: `lockedAgent()` (new), and `torchTool` joins `native`,
    so the torch also works on an unlocked phone: it would be odd if AURA could do less there.
    `SystemControlsHelper.toggleFlashlight` is not reused: it belongs to the accessibility service and only flips a state it guesses.
    `AndroidManifest.xml`: `CALL_PHONE`, and `android.hardware.telephony` with `required="false"`.
  - **Logic:** `LockedUse`: `on` (default true), `calls` and `notifications` (default false), `contacts`.

    | tool | what it runs |
    |---|---|
    | `torch(on)` | `CameraManager.setTorchMode` on the first camera that has a flash |
    | `volume(percent` or `change)` | `AudioManager`, `STREAM_MUSIC` only |
    | `media(command)` | the phone server's `media_control`, with the command only. A pause with no task behind it is cleared first (`releaseIdlePause`) |
    | `set_alarm`, `set_timer` | `system_intent` with the action fixed in code. No other action can be named |
    | `web_search(query)` | `web_search` when the user saved a search key, else `WebResearch` in the hidden browser |
    | `call(name)` | offered only with `calls` on, `CALL_PHONE` granted and a contact saved. The name must be one of the saved ones; the number never goes to the model |
    | `read_notifications()` | offered only with `notifications` on and notification access granted. Built from Android's own `StatusBarNotification`s (`AuraNotificationListenerService.snapshots`), which carry the visibility, into `LockedNotice(app, title, text, secret)` (new, in `LockedAgent.kt`). The MCP tool and its `NotificationSnapshot` are not used or changed. Left out: packages `SensitivePolicy.screen` blocks, ongoing ones, AURA's own |
    | `needs_unlock()` | everything else: ends the turn with `Unlock` |

    Android's clock shows over the lock for a moment while it saves an alarm (seen on an Android 13 emulator with a PIN). Another maker's
    clock may not, and a missed alarm does harm, so the alarm is read back for up to five seconds (`AlarmManager.nextAlarmClock`). Not
    there: the tool ends with `Unlock`. An earlier alarm hides it: the result says the clock was asked. A timer cannot be read
    back, so its result says the same. Nothing changes in `system_intent` or for MCP clients.
  - **Done when:** `./gradlew :app:testDebugUnitTest --tests "*LockedToolsTest*"` passes: the exact tool list with everything off and with
    everything on; `system_intent` only ever gets `set_alarm` or `set_timer`; a name that was not picked calls nobody; an alarm that
    cannot be read back asks for the unlock; choices survive a restart; damaged saved contacts count as none.

- [x] **3. Talking on the locked phone.**
  - **What changes:** `B/voice/VoiceLoop.kt`: `host` may be null, which means the phone's own voices only;
    `start` takes `windowMs` (new): how long the first listening lasts; the ears and mouth come from a parameter `voices` (new), so a test can play them.
    `B/voice/LockedTalk.kt` (new): one conversation on the locked phone.
  - **Logic:** `VoiceLoop` already has the microphone windows, the spoken reply and talking over it. `LockedTalk` gives it a brain:
    ```
    heard(words) -> LockedAgent.reply(words), then
      Say(text)     -> say it, listen 8 s, end when nobody speaks
      Call(contact) -> say "Calling X"; when that is said, close the microphone and the voice, then call.
                       Talking over it, or Cancel on the screen, stops the call
      Unlock        -> say "Unlock to do that" and hand the user's own words to the screen
    ```
    The words handed on are what was heard, never text the model wrote. Each exchange is also saved as a voice chat, so the owner sees
    after the unlock what was asked. The call goes through `TelecomManager.placeCall`.
  - **Done when:** `./gradlew :app:testDebugUnitTest --tests "*LockedTalkTest*"` passes: with Gemini Live switched on and a key saved
    no Live call opens; the reply is spoken and silence ends the talk; the call is placed once, and only after the voice is closed; talking over "Calling X"
    places none; `Unlock` hands on the heard words; the exchange is in the chat list.

- [x] **4. The view over the lock screen, and carrying on after the unlock.**
  - **What changes:** `B/services/UnlockPromptActivity.kt`: a talk mode (`EXTRA_TALK`, new) with the view `LockedTalkView` (new, in `B/services/LockedTalkView.kt`).
    `B/services/WakeWordListeningService.kt`: `showOverlayAndStartSTT` picks the mode. `B/overlay/AuraOverlayService.kt`: `showAndListen` takes
    `request` (new). KDoc of `UnlockPromptActivity` and `LockScreenManifestTest`.
  - **Logic:** it stays the one activity allowed over the lock screen.
    ```
    wake word on a locked phone:
      talk mode when LockedUse.on, a model is set up, AURA is not blocked remotely,
                no task is running and no question is waiting; else today's prompt, unchanged
    talk mode: no unlock is asked for at the start; the screen stays on; the wake word is OFF while it talks
      Unlock -> ask for the unlock and show the request; when the phone is unlocked within 30 s,
                AuraOverlayService.showAndListen(request = words) runs it as a normal task and shows the answer on its card
      screen off, Close, 30 s, or the talk ended -> forget everything, close, wake word listens again
      a talk ends after 5 minutes at the latest, so a television cannot keep the screen on
      the user unlocks in the middle -> close; the overlay opens and listens
    ```
    The wake word goes back to PASSIVE in `onDestroy`, which every way out passes through.
    A running task or a waiting question keeps the unlock first: the words would be taken as the answer. It is checked again after the unlock.
    Words spoken by somebody else can run when the owner unlocks within those 30 s. That is no more than the same person can do on
    an unlocked phone today: the words are on the screen, and sending, buying and deleting still go through `Approvals`.
  - **Done when:** `./gradlew :app:testDebugUnitTest --tests "*UnlockPromptActivityTest*" --tests "*LockScreenManifestTest*"` passes (the first is new): the plain prompt asks for the
    unlock at once and talk mode does not; an unlock request that times out or meets a dark screen starts no service; one that is unlocked starts
    `AuraOverlayService` with the words; the wake word is back on after each ending.

- [x] **5. The settings page.**
  - **What changes:** `B/presentation/screens/agent/LockedUseScreen.kt` (new); `AuraRoutes.AGENT_LOCKED` (new); `AuraAppShell.kt`;
    a row in `PhoneAgentHub.kt`; `PhonePicturesTest`.
  - **Logic:** three switches and the list of people. "Calls" asks for `CALL_PHONE` and stays off when it is refused.
    "Add a person" opens Android's own contact picker for one phone number, which needs no Contacts permission. "Read notifications aloud" opens the notification access page when
    that is missing. The page says that anybody near the phone can use what is switched on. `PermissionRegistry` gets no entry: its list of missing permissions
    goes into every prompt, and most people never want this one.
  - **Done when:** `./gradlew :app:testDebugUnitTest --tests "*PhonePicturesTest*"` passes with the picture `locked`, and the picture shows the page.

- [x] **6. Documents.**
  - **What changes:** READMEs of `agentcore/`, `presentation/` and `agent-core/`; the root `README.md` line about the locked phone; `CHANGELOG.md`; a note in
    `docs/specs/ui/fix-lock-screen.md` that talk mode now also shows; the privacy text in `shared-ui/src/com/aura/aura_ui/presentation/screens/legal/LegalCopy.kt`.
  - **Done when:** `python shared-ui/check_docs.py` passes, and
    `./gradlew :app:testDebugUnitTest :agent-core:test :mcp-server:test :mcp-contract:test :desktop:test :app:assembleDebug` ends in `BUILD SUCCESSFUL`.

- [ ] **7. Proof on a locked phone with a PIN.** The user's phone, with their yes first.
  - **What changes:** nothing in code. Seen so far on an Android 13 emulator with a PIN: the "Listening" view shows over the lock, and a
    dark screen closes it and gives the wake word back. Speech, the model, the torch, calls and the unlock were not tried there.
  - **Done when:** seen on the device: torch on and off; an alarm and a timer appear in the clock app although the phone stayed locked; a picked person is called and the call screen
    shows over the lock without giving access to the contacts; a person who was not picked is not; "message …" asks for the unlock and carries on after it; letting the screen go dark first drops it.

## Left out on purpose
- **A locked flag in `AgentEngine`:** memory, chats, skills, connectors and about ten built-in tools would each need to remember it. One miss opens the phone.
- **A call action in `system_intent`:** every MCP client on a computer would get it too.
- **Calling anybody in the contacts:** a misheard name calls a stranger, and a passer-by could call anyone.
- **Matching spoken commands without a model:** a second, English-only way to understand people.
- **A tap after the unlock before the request runs:** the unlock is that yes, and the words are shown with it.
- **Reading only notifications marked public:** apps mark almost every message private, so the switch would do nothing. It is off until the user wants it.
- **A limit on requests per hour:** the switch turns locked use off, and a wake word is needed for each talk.
- **A card to confirm a call:** the user picked the person, and "Calling Mom" can be stopped by voice or by Cancel.
