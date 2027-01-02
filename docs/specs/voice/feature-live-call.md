# Talk to AURA like a phone call

> **Status:** in progress. **Written:** 2026-12-30. **Branch:** feat/live-call (on feat/shared-screens).

## Goal
Today a voice conversation with AURA is a relay. Gemini Live only turns speech into text and reads
AURA's replies aloud (`LiveWire.RELAY_INSTRUCTION` forbids it to answer), every reply waits for
AgentCore, and the mic closes after each thing the person says and while AURA works.

The user wants it to feel like the voice call in Claude Code: you talk, it talks back at once, it
passes the work to the agent, and you keep talking while the work goes on. They also want control
over the microphone: always open, or push to talk, in settings and with buttons on screen, next to
the Pause button AURA already has.

It must be right for every Gemini key, free or paid. Nothing may assume a free-tier limit.

**The PC too.** On 2026-12-30, after approving the phone version, the user asked for the same call in
the desktop app: "both phone and desktop must have the same setup". This replaces the line in
`docs/specs/ui/arch-shared-screens.md` that left voice talk out of the PC.

## End product
The person taps the AURA button. The prompt box becomes a call bar:

```
 idle       [ ✕ ]  Ask anything ______________  [ AURA ]
 in a call  [ End ]  ~~~ ribbon + caption ~~~~  [ Mic  ]
```

> **AURA:** Good evening. What can I do for you?
> **Person:** How far is the moon? **AURA:** About 384,000 kilometres. *(Live answers itself)*
> **Person:** Set an alarm for 6. **AURA:** On it. *(AgentCore starts; the call bar slides away)*
> **Person:** Actually, make it 7. **AURA:** Okay, 7. *(the running task is changed)*
> **AURA:** Your alarm is set for 7.

While AURA drives the phone, the bottom of the screen shows two round buttons, not one:

```
            [ Pause ] [ Mic ]
```

**The mic button, the same in both places**

| Look | Meaning | A tap does |
|---|---|---|
| Mic, white ring | Open: AURA hears you | Mutes |
| Mic with a slash, dimmed | Muted | Opens it |
| Mic with a slash, caption "Muted while media plays" or "Muted while AURA works" | AURA muted itself | Opens it anyway, until the media or the work ends |
| Mic, no ring, caption "Hold to talk" (push to talk) | Closed | Hold: open while held. Tap: stays open until the next tap |

The tap in push to talk is there for people who cannot hold a button, including TalkBack users.

**End** is a red hang-up button. It ends the call and leaves the prompt box; a running task goes on.
Tapping the ribbon opens the keyboard and mutes the mic. **Pause** pauses the task and not the call,
so the person can still say "continue".

**On the PC** the composer has the same talk button, and in a call the same bar with End, ribbon and
Mic takes its place above the message box. Work and approval cards appear in the open chat, as they do
for typed messages. Holding Ctrl+Space is the mic button on the keyboard.

**Settings → Voice**, on both apps (on the phone, when Gemini Live is chosen):

```
Microphone in a call
  Always open              Talk any time, even while AURA works        ✓
  Open between tasks       Mutes itself while AURA uses the phone
  Push to talk             Hold the mic button to speak

What you say in a call, and AURA's answers, go to Google with your Gemini key.
On a free key, Google may use them to improve its products.
```

One choice of three, so there are no switches that contradict each other. The Gemini Live tab of the
voice page also gets a model choice: **Gemini 4 Live** (default) or **Gemini Live 1**.

## Design
**One call, two apps.** The PC and the phone already share the agent (`:agent-core`) and the screens
(`shared-ui/`). The call follows that split, so a fix reaches both:

```
:agent-core  voice/live/   LiveCall: connection, conversation, tools, news, mic rules, settings
shared-ui/                 CallBar, MicButton, the settings page
:app                       PhoneCallAudio + the overlay as CallHost
:desktop                   PcCallAudio (with echo cancelling) + the chat as CallHost
```

`LiveCall` reaches its app through two interfaces, each with two real implementations: `CallAudio`
(open and close the mic, play, cut) and `CallHost` (start, change, control and describe the task,
answer a question).

**Echo.** The phone cancels AURA's own voice in hardware. A PC does not, so AURA would hear itself
through the speakers and interrupt itself. `PcCallAudio` runs WebRTC's canceller (`webrtc-java`,
Apache-2.0, a 10 MB native library per system). Where that library does not load, the mic is not sent
while AURA speaks; talking over AURA then needs the mic button.

**Two brains, one boundary.** Live holds the conversation. It answers small talk and general
knowledge itself. Anything that needs the phone, an app, personal data, current facts or an action
goes to AgentCore through a tool. Live never touches the phone, and never sees a screenshot or the
screen's text; it gets the reply AgentCore wrote for the person.

**Live's tools**, all `NON_BLOCKING`, all answered at once with a short result:

| Tool | What it runs |
|---|---|
| `start_task(request)` | `runOnDeviceAgent(request, source = "voice")`; "busy" if a run is active |
| `change_task(change)` | `AgentCore.steerRunning` |
| `task_status()` | task name, paused or not, and the line the status strip shows |
| `control_task(action)` | `pause`, `resume` or `cancel` |
| `answer_question(answer)` | the card on the screen: the exact button the person chose, or what they want changed. A yes to buying or deleting is refused |
| `ask_agent(question)` | a quick read-only question to the agent, beside a running task; the answer comes as `[AURA]` news (`docs/specs/agent/feature-knows-its-powers.md`) |
| `end_call()` | hangs up after the goodbye has played |

**News from AURA** (a finished task, a question, "needs a tap") goes to Live as one text turn marked
`[AURA]`, which Live says in its own words. `start_task` does not stay open until the task ends:
one path for all news also works after a reconnect and for a task that was typed. News waits in a
queue until nobody is talking, because a text turn can cut off speech.

**Safety**
- **Cards and voice are one thing** (the user's decision after the first test on their phone). Live is given each
  card as it is on the screen: its text and its buttons. The spoken answer presses the button. A card that is
  answered on the screen stops Live reading it out, and Live is told without speaking (`turnComplete: false`).
- A spoken yes counts only after Live was given the card and the person spoke after that. A yes to a card that
  **buys or deletes** needs a tap, because an open mic hears the television too; so does a step AURA could not
  check whose words look like one. That last test knows English words only. A spoken no always works.
- `start_task`, `change_task` and `answer_question` are refused unless the person has spoken since the
  last `[AURA]` news. Otherwise text in a web page that AURA read aloud could make Live start work.
  Limit: it does not check that the words match the request; AgentCore's approvals still guard every
  send, purchase and delete.
- "Stop" and "pause" also work without the model: the transcript goes through `VoiceControl.parse`,
  and PAUSE or STOP pauses the running task immediately.

**Model.** The two models use the same connection, tools and prices. Gemini 4 Live is the default
because it has no per-minute or per-day request limit on any tier, while Live 1, which is newer, has
both (`aistudio.google.com/docs/rate-limits`, read 2026-12-30; the free-tier numbers match the
user's own dashboard). That is a reason for every key, not a free-tier workaround. The privacy lines
in Settings come from the "Used to improve our products" row of `aistudio.google.com/docs/pricing`:
yes on the free tier, no on paid. When Google refuses for quota, AURA says so and names the setting. It never
switches the model by itself.

## Out of scope
- **On-device speech (Moonshine + Piper).** It has no model that can hold a conversation, so it keeps
  today's turn-by-turn behaviour, and the microphone choice does not show for it.
- **Gemini Live Duplex 1.** It takes no text during a call, so AURA could not tell it a task is done.
- **Sending the screen or camera to Live.** AgentCore already sees the screen, behind its own rules.
- **Saving small talk.** Tasks are saved as today; the rest is only a caption.

## Findings (step 1, 2026-12-30)
Recorded speech, played in real time to both models over `BidiGenerateContent`:

| | `gemini-4-live` | `gemini-live-1` |
|---|---|---|
| Speaks an `[AURA]` text turn sent mid-call | yes | yes |
| Calls `start_task` / `change_task` for the alarm, answers the moon question itself | yes | yes |
| Closes after 120 s of nothing, with code 1008 "Session closed due to client inactivity." | yes | yes |
| Resumed with its handle, still knows "my favourite colour is green" | yes | yes |
| First sound after the person stops | 0.25 to 0.7 s | 0.3 to 4.3 s |
| `promptTokenCount` over 8 turns: the whole history is counted each turn | 1,792 to 3,818 | 391 to 1,532 |

So the history is trimmed at 16,000 tokens down to 8,000, instead of at 25,000: it is paid for on every
turn, and 8,000 is still dozens of turns. A pause of 0.7 s inside a sentence was taken as its end once,
so the wait is 0.8 s, the longest Google recommends.

What a tool did is sent only when the model's turn has ended. `gemini-4-live` often calls the tool first and
speaks after; told "Started" at once it acknowledged twice, or, with `scheduling: SILENT`, not at all (4 of 4).
`SILENT` works beside `response`, not inside it.

The whole call on the PC (step 5), recorded speech and the real agent: greeting 0.5 s after connecting, a daily
task approved by click and confirmed aloud, a web lookup told aloud, push to talk, "please hang up". Talking over a
story cut it off after 0.37 s in 4 of 5 tries; in the fifth the story had already ended. **Unexplained:** in one
earlier run the cut took about 12 s. The cause was not found, and it did not come back in the 5 tries after it.

The PC's own microphone and speakers (laptop, no headphones), 12 s of recorded speech: AURA's voice reached the
microphone at -36 dB, and what was sent after echo cancelling was at -70 to -75 dB, the level of the quiet room.
`cut()` is silent in the room about 0.35 s later. A person talking over AURA through real speakers was not tried.

## Steps
Paths are relative to `aura-android/`. `C/` is `agent-core/src/main/kotlin/com/aura/aura_ui/`, `P/` is
`app/src/main/java/com/aura/aura_ui/`, `S/` is `shared-ui/src/com/aura/aura_ui/`, `D/` is
`desktop/src/main/kotlin/com/aura/desktop/`. READMEs change in the commit that makes them wrong.

- [x] **1. Prove what the docs do not say.** No app code.
  - **What changes:** a throwaway Node script outside the repo. The key comes from the process
    environment and is never printed.
  - **Logic:** on both models: is an `[AURA]` text turn sent mid-call spoken; does the model call a tool
    for phone work and answer general questions itself; does a resumed session remember the talk after a
    120-second idle close; does `usageMetadata` count the whole history each turn.
  - **Done when:** the answers are in "Findings".

- [x] **2. An approval is known as an approval all the way to the card.**
  - **What changes:** `C/agentcore/ToolHub.kt` (`UserBroker`'s `elsewhere` also receives `confirm`),
    `P/agentcore/AgentCore.kt`, `P/agent/hitl/AskUserBroker.kt` (`PendingQuestion.isConfirm` (new)),
    `P/agent/hitl/confirmViaAskUser`, and the tests that build a `UserBroker`.
  - **Done when:** a new case in `ToolHubAskTest` shows an approval arrives with `confirm = true` and an
    `ask_user` question with `false`.

- [x] **3. The call, without a device.**
  - **What changes:** in `C/voice/live/`: `CallWire.kt` (the wire format; `P/voice/live/LiveWire.kt` goes in step 7),
    `CallMic.kt`, `CallTools.kt`, `LiveProblem.kt`, `CallSettings.kt`, `LiveCall.kt` (all new).
    `VoiceControl.kt` moves to `:agent-core`.
  - **Logic:**
    ```
    mic open = not typing and
      PUSH_TO_TALK:   held or latched
      ALWAYS_OPEN:    not muted and (not mediaPlaying or openedAnyway)
      BETWEEN_TASKS:  as above, and (not taskActing or questionWaiting or openedAnyway)
    openedAnyway: set by a tap while AURA muted itself; cleared when that cause ends
    ```
    - Only the server's `interrupted` cuts a reply, so an echo cannot silence AURA. Pressing the mic in
      push to talk also cuts it, at once. Closing the mic sends `audioStreamEnd`.
    - The server closes a connection that hears nothing for 120 seconds. With the mic closed AURA lets
      it, and reconnects with the handle at the next word, press or news. Mic audio is kept while it
      connects, at most 5 seconds. A handle the server refuses is dropped, and AURA connects fresh.
    - A quota or key error is not retried; the person is told what to do. Other drops back off.
    - 5 minutes with no speech from either side, no running task and no open question ends the call.
  - **Done when:** `:agent-core:test` passes `CallWireTest`, `CallMicTest`, `LiveProblemTest` and
    `LiveCallTest` (new), which runs the real `LiveCall` against a local WebSocket server that plays
    Google's part: `a task is started and its result is spoken`, `news waits until nobody talks`, `a task
    is refused when the person has not spoken`, `a card is answered by voice with its own button`, `stop pauses
    without the model`, `a closed mic lets the link go and a press brings it back`, `a refused handle
    connects fresh`, `a quota error ends the call with the reason`, `a forgotten call hangs up`.

- [x] **4. The bar, the mic button and the settings page, once for both apps.**
  - **What changes:** `S/presentation/components/CallBar.kt` (new; the ribbon moves here from
    `VoiceAssistantOverlay.kt`), `S/presentation/screens/settings/CallSettingsSections.kt` (new).
  - **Logic:** each button says its state aloud for TalkBack, is at least 44 dp, and holds as well as taps.
  - **Done when:** `:desktop:test` passes `CallBarTest` (new): every row of the button table, hold and tap
    in push to talk; its pictures in light and dark show no cut-off text.

- [x] **5. The call on the PC.**
  - **What changes:** `D/PcCallAudio.kt`, `D/EchoCanceller.kt`, `D/PcCalls.kt` (new), `D/ui/Window.kt`, `D/ui/Settings.kt`,
    `D/DesktopCore.kt`, `S/agentcore/ChatState.kt` (says when a chat's work ended, and with what),
    `S/agentcore/ChatUi.kt` (a slot for the bar), `desktop/build.gradle.kts`, `THIRD_PARTY_NOTICES.md`.
  - **Logic:** the agent on the PC cannot be paused, so "pause" is refused and "stop" ends the task.
  - **Done when:** `:desktop:test` passes `PcCallsTest` and `EchoTest` (new; a delayed copy of what
    AURA plays is at least 20 dB quieter after cancelling, and speech over it is kept). A live run with
    recorded speech, the real model and the real agent goes from the greeting to a spoken result.

- [x] **6. A touch on AURA's own controls never pauses the task (phone).**
  - **What changes:** `P/accessibility/TouchWatchOverlay.kt`, `P/accessibility/AuraAccessibilityService.kt`,
    `P/services/ControlLockStore.kt` (`onHumanTouch` gains an optional position), `P/overlay/AuraOverlayService.kt`.
  - **Logic:** today an open mic sets `userWithAura`, which turns touch-to-pause off; in an always-open
    call that would last the whole task. A call no longer sets it. A touch on one of AURA's controls (the run
    buttons, the prompt box, the report card) is not the person taking the phone; one on a page in AURA's
    own browser window is. This relies on Android giving a touch's position for
    windows of the same app and (0, 0) for others; the phone check must confirm it.
  - **Done when:** `ControlLockStoreTest` has cases for a touch on and beside AURA's controls.

- [ ] **7. The call on the phone.**
  - **What changes:** `P/voice/live/PhoneCallAudio.kt` (new) replaces `LiveVoice.kt`; `P/voice/VoiceLoop.kt`,
    `P/overlay/AuraOverlayService.kt`, `P/presentation/screens/VoiceAssistantOverlay.kt`,
    `P/presentation/overlay/PausePillOverlay.kt` (the mic beside
    Pause), `P/presentation/screens/CompanionScreen.kt`, `VoiceSettingsScreen.kt`, `CompanionConfig.kt`.
  - **Logic:** "stop" and "pause" pause the task, as today. While music or a video plays the mic mutes
    itself, because a song is speech to the model and AURA is often asked to play one. It opens again after
    2 seconds without sound, so gaps in a song do not open it.
  - **Done when:** `:app:testDebugUnitTest` passes with no test lost, `:app:assembleDebug` succeeds, and
    `grep -rn "gemini-3.8-live" app/src agent-core/src` finds nothing. **On the phone:** the example in
    "End product" runs without touching the screen; tapping Mic during a task does not pause it and
    touching the app does; "play some jazz" mutes the mic until the music stops; muted for 3 minutes and
    then unmuted, AURA remembers the talk.
  - **Checked on an emulator (Android 13, real Gemini key), 2026-12-30:** the greeting is heard to its end;
    a typed task's result is told in the call; tapping Mic during a task mutes it and the task goes on;
    touching the app pauses the task, Resume and Cancel stay on screen, the call stays open, and Resume
    carries the task to its end; "continue" after a cancelled task takes it up again; a player's 66 stops and starts closed the mic
    once and opened it once; End gives the microphone back.
  - **Fixed on the way (`AgentEngine`, `AuraOverlayService`):** a touch in the middle of a step used to end the
    task, because the model read the refused call and gave up; now the model is not asked until the person
    lets go. A step already on its way hid the Resume button. "Continue" with nothing paused was swallowed.
    A new request in a call could answer a waiting approval, so it is refused until that is answered.
  - **Still open, needs a real phone:** talking to it over its own loudspeaker (echo), the spoken example
    from start to end, and remembering the talk after 3 minutes muted (shown on the PC and in step 1).
  - **Known:** Android hides every app's overlay over its own Settings pages, so Pause and Mic are not there.

- [ ] **8. Cards and voice in step.**
  - **What changes:** `C/agentcore/Approvals.kt` (`ApprovalCard.needsTap`), `ToolHub.kt` (`UserBroker.Pending.needsTap`),
    `Memory.kt`, `C/voice/live/LiveCall.kt`, `CallTools.kt`, `CallWire.kt` (`note`), `D/PcCalls.kt`,
    `P/agent/hitl/AskUserBroker.kt`, `P/voice/VoiceLoop.kt`, `P/overlay/AuraOverlayService.kt`.
  - **Logic:** see "Safety". Live is also told, without speaking, when a task starts, is paused or goes on, so it
    never says the agent is working while the person has paused it. `task_status` names the waiting card.
  - **Done when:** `LiveCallTest`, `ApprovalsTest`, `PcCallsTest` and `VoiceLoopCallTest` pass with: a spoken yes
    presses "Send"; a spoken yes to "Buy" does nothing and a spoken no closes it; a yes before the card was told
    does nothing; a tap stops the reading and is told silently. **On the phone:** a card is allowed by voice.

## Left out on purpose
- Separate switches for "always open" and "push to talk": they could contradict each other.
- A hang-up button beside Pause: it is one slip from ending the call during a task, as with Cancel.
- Switching to another model on a quota error: the person chose it, and should know.
- Sending audio only when Silero hears speech: the server needs the silence to know a turn ended.
- A setting for the 5-minute hang-up: nobody has asked for another value.
- Spoken step-by-step progress: "how's it going?" gives it when wanted; unasked, it is chatter.
- Google Search inside Live: AgentCore already searches, and one route for facts is easier to trust.
- Muting for media on the PC: the canceller removes only AURA's own voice, and Java cannot see what
  other programs play. The mic button is there; Windows' media sessions would be the way to add it.
