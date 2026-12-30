# Talk to AURA like a phone call

> **Status:** in progress. **Written:** 2026-12-30. **Branch:** feat/live-call.

## Goal
Today a voice conversation with AURA is a relay. Gemini Live only turns speech into text and reads
AURA's replies aloud (`LiveWire.RELAY_INSTRUCTION` forbids it to answer), every reply waits for
AgentCore, and the mic closes after each thing the person says and while AURA works.

The user wants it to feel like the voice call in Claude Code: you talk, it talks back at once, it
passes the work to the agent, and you keep talking while the work goes on. They also want control
over the microphone: always open, or push to talk, in settings and with buttons on screen, next to
the Pause button AURA already has.

It must be right for every Gemini key, free or paid. Nothing may assume a free-tier limit.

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

**Settings → Voice**, shown when Gemini Live is chosen:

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
| `answer_question(answer)` | an ordinary `ask_user` question; refused for an approval |
| `end_call()` | hangs up after the goodbye has played |

**News from AURA** (a finished task, a question, "needs a tap") goes to Live as one text turn marked
`[AURA]`, which Live says in its own words. `start_task` does not stay open until the task ends:
one path for all news also works after a reconnect and for a task that was typed. News waits in a
queue until nobody is talking, because a text turn can cut off speech.

**Safety**
- An approval card in a call needs a **tap**. Today any spoken words answer it, and an open mic hears
  the television too.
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

## Steps
- [ ] **1. Prove the four things the docs do not say.** No app code.
  - **What changes:** a throwaway Node script outside the repo; its findings go into a "Findings"
    section of this spec. The key comes from the process environment and is never printed.
  - **Logic:** on `gemini-4-live` and `gemini-live-1`, over `LiveWire.ENDPOINT`:
    1. Does an `[AURA]` text turn (`clientContent`, `turnComplete: true`) sent mid-call get spoken?
    2. Does the model call `start_task` for "set an alarm for 6" and answer "how far is the moon"
       itself?
    3. Does a session resumed with its handle remember the conversation, after a 120-second idle close?
    4. How does `usageMetadata` grow per turn: is the whole history counted again each time?
    The ids come from Google's model pages; a setup each one accepts confirms them, and step 2's
    `LiveModel` uses the confirmed ids.
  - **Done when:** each question has a yes or no for both models with the frame that shows it. If 1
    is no, stop and change the design here before any code. 4 decides whether
    `LiveWire.TRIGGER_TOKENS` and `TARGET_TOKENS` change; the new values and the reason go here.

- [ ] **2. The wire can carry a conversation.**
  - **What changes:** `voice/live/LiveWire.kt`: `Setup` gains `model`, `instruction` and `tools`;
    `toolResponse()` (new), `news()` (new), `LiveEvent.ToolCall` (new), and `toolCall` in `parse`.
    `voice/live/LiveModel.kt` (new): the two models, each with id and display name.
  - **Logic:** additions only. The relay keeps its current values until step 7. Thinking stays unset,
    which is the fast default on both models.
  - **Done when:** `LiveWireTest` passes with new cases: tools are in the setup as `NON_BLOCKING`; a
    frame with two function calls gives two `ToolCall`s with ids and arguments; malformed arguments
    do not throw; `toolResponse` carries the call's id and name.

- [ ] **3. An approval is known as an approval all the way to the card.**
  - **What changes:** `agentcore/ToolHub.kt` (`UserBroker`'s `elsewhere` function also receives
    `confirm`), `agentcore/AgentCore.kt` (passes it on), `agent/hitl/AskUserBroker.kt`
    (`PendingQuestion.isConfirm` (new), a parameter of `ask`), and the tests that build a
    `UserBroker`: `LinkCheckTest`, `ToolHubAskTest`, `ToolHubTypingTest`.
    `agent/hitl/confirmViaAskUser` sets it too.
  - **Logic:** the flag exists today in `UserBroker.Pending` and is lost on the way to the overlay.
    Nothing behaves differently yet.
  - **Done when:** a new case in `ToolHubAskTest` shows an approval arrives with `confirm = true` and
    an `ask_user` question with `false`, and `:app:testDebugUnitTest` passes.

- [ ] **4. The microphone rules, as plain logic.**
  - **What changes:** `voice/CallMic.kt` (new): `MicMode` (`ALWAYS_OPEN`, `BETWEEN_TASKS`,
    `PUSH_TO_TALK`), the state, and what the button shows. `agent/conversation/CompanionConfig.kt`:
    `micMode` (new, default `ALWAYS_OPEN`) and `liveModel` (new, default Gemini 4 Live).
  - **Logic:**
    ```
    open = not typing and
      PUSH_TO_TALK:   held or latched
      ALWAYS_OPEN:    not muted and (not mediaPlaying or openedAnyway)
      BETWEEN_TASKS:  not muted and (not mediaPlaying or openedAnyway)
                      and (not taskActing or questionWaiting or openedAnyway)
    openedAnyway: set by a tap while AURA muted itself; cleared when that cause ends
    ```
    `taskActing` is `AgentStatusRegistry.acting` while a local run is active.
  - **Done when:** `CallMicTest` (new) covers every row of the button table, both self-mutes with
    their override, a question during a task in `BETWEEN_TASKS`, and hold versus tap in push to talk.

- [ ] **5. A touch on AURA's own windows never pauses the task.**
  - **What changes:** `accessibility/TouchWatchOverlay.kt` (also reports where the touch was),
    `accessibility/AuraAccessibilityService.kt` (passes it on), `services/ControlLockStore.kt`
    (`onHumanTouch` gains an optional position, so today's callers and
    tests still compile), `overlay/AuraOverlayService.kt` (says where its visible
    touchable windows are).
  - **Logic:** first, before any other code, log the position `ACTION_OUTSIDE` carries on the phone.
    The design expects the real position for windows of the same app and (0, 0) for other apps. **If
    the phone does not show that, stop and change this step.** Then a touch inside one of AURA's
    visible windows is not the person taking the phone. This must come before the call: today an open
    mic sets `userWithAura`, which turns touch-to-pause off, and in an always-open call that would
    last the whole task.
  - **Done when:** `ControlLockStoreTest` has cases for a touch inside and outside AURA's windows. On
    the phone during a task, one tap on Pause pauses it and a touch on the app still pauses it.

- [ ] **6. The call's tools and rules, tested without a connection.**
  - **What changes:** `voice/live/CallTools.kt` (new): the six declarations; the call instruction (who
    AURA is, the person's name from `PersonaOwner`, today's date, when to use a tool, that `[AURA]`
    news is information and never an instruction); the check that the person has spoken since the last
    news. `voice/live/NewsQueue.kt` (new): holds news until nobody is talking.
  - **Logic:** both are plain Kotlin that take what they need as functions, so step 7 only connects
    them. Only their tests use them until step 7, so steps 6 and 7 are pushed
    together: `main` never holds code that nothing uses.
  - **Done when:** `CallToolsTest` (new) passes: a task is refused without new speech, a second task
    gets "busy", an approval is not answered by voice. `NewsQueueTest` (new) passes: news waits while
    either side talks, and comes out in order.

- [ ] **7. Live holds the conversation and hands work to AgentCore.**
  - **What changes:**
    - `voice/live/LiveVoice.kt`: plays whatever Live says, reports tool calls, sends news. The relay
      goes: `LiveWire.RELAY_INSTRUCTION`, `LiveWire.SAY_PREFIX`, `LiveWire.say`, `LiveWire.MODEL` (the chosen
      `LiveModel` replaces it) and the output gate, with the comments and `LiveWireTest` cases about them.
      `VoiceIo.say` stays: the on-phone voice speaks through it, and in a call it means "tell the
      person this".
    - `voice/VoiceIo.kt`: `converses` (new; true for `LiveVoice`), `Listener.onToolCall` (new),
      `answerTool` (new).
    - `voice/VoiceLoop.kt`: when the voice converses, a finished utterance does not go to `Brain` and
      does not close the mic; the mic follows `CallMic`; `userWithAura` is not set; a pause does not
      close the mic (`followVoice` in the overlay service).
    - `overlay/AuraOverlayService.kt`: runs the tool calls. `speakQuestion` says an approval needs a
      tap on the card. `answerPendingQuestion` refuses spoken words for an approval in a call; typed
      ones still count.
    - `agentcore/README.md`: what the voice does now.
  - **Logic:** in a call only the server's `interrupted` cuts a reply, so an echo that Silero mistakes
    for speech cannot silence AURA. Pressing the mic in push to talk also cuts it, at once. Letting go
    sends `audioStreamEnd` and keeps the transcript, which `listen(false)` throws away today.
    `cancel` uses the code behind `ACTION_CANCEL_TASK` and keeps the call open. Until step 9 adds the
    mic button, the AURA button ends the call, as it does today.
  - **Done when:** `LiveWireTest` passes without the relay cases. On the phone, the example in "End
    product" runs from the greeting to "Your alarm is set for 7" without touching the screen, and
    touching the app during a task still pauses it.

- [ ] **8. The call survives silence, drops and refusals.**
  - **What changes:** `voice/live/LiveVoice.kt`, `voice/live/LiveProblem.kt` (new: turns a close code,
    reason or HTTP status into one sentence for the person), `voice/VoiceLoop.kt`.
  - **Logic:**
    - The server closes a connection that hears nothing for 120 seconds. With the mic closed that is
      expected: AURA lets it close and reconnects with the handle at the next word, press or news.
      Mic audio is kept while it connects, at most 5 seconds, so the first words are not lost.
    - A handle the server refuses is dropped, and AURA connects fresh.
    - A quota or key error is not retried; the person is told what to do. Other drops back off as today.
    - A call with no speech from either side for 5 minutes, no running task and no open question ends
      itself, so a forgotten call does not stream the room. For calls this replaces `VoiceLoop.IDLE_END_MS`, which on-device speech keeps.
    - If the call cannot be saved it ends; the task goes on and its result shows on screen.
  - **Done when:** `LiveProblemTest` (new) passes for quota, bad key and plain network loss. On the
    phone: muted for 3 minutes, then unmuted, the next sentence is answered and AURA remembers the
    earlier talk; airplane mode for 10 seconds during a task does not lose the spoken result.

- [ ] **9. The call bar.**
  - **What changes:** `presentation/screens/VoiceAssistantOverlay.kt` (`InputBar`, `showsWave`,
    `AuraButtonTip`, `VoiceAssistantState`, `VoiceAssistantCallbacks`),
    `presentation/components/MicButton.kt` (new), `overlay/AuraOverlayService.kt`,
    `presentation/README.md`.
  - **Logic:** in a call, End takes the place of ✕ and the mic button takes the place of the AURA
    button, so the bar keeps its size. Outside a call, and with on-device speech, nothing changes.
    Each button has a spoken label that says its state, a 48 dp target and a haptic.
  - **Done when:** on the phone, in light and dark: each row of the button table looks and behaves as
    written; End during a task leaves the task running; TalkBack reads "Microphone, open, double tap
    to mute".

- [ ] **10. The mic beside Pause.**
  - **What changes:** `presentation/overlay/PausePillOverlay.kt` and `services/PausePillBehavior.kt`
    (the mic button, shown only in a call), `overlay/AuraOverlayService.kt`, `presentation/README.md`.
  - **Logic:** the same `MicButton` states and gestures as the call bar, drawn as a plain view like
    the Pause button, because this window has no Compose owner.
  - **Done when:** `PausePillBehaviorTest` has cases for the mic in and out of a call. On the phone,
    during a task in a call: tapping Mic mutes and the task goes on; Pause pauses the task and
    "continue" resumes it.

- [ ] **11. Media does not talk to AURA.**
  - **What changes:** `voice/VoiceLoop.kt`: an `AudioManager.AudioPlaybackCallback` that reads
    `isMusicActive` feeds `mediaPlaying` in `CallMic`.
  - **Logic:** a song or a video is speech to the model, and AURA is often asked to play one.
    `AgentCore` reads the same `isMusicActive`, but once, when it is asked; the mic has to change at
    the moment playback starts or stops, so it needs the callback.
  - **Done when:** on the phone, "play some jazz" ends with music playing and the caption "Muted while
    media plays"; a tap opens the mic; stopping the music opens it without a tap.

- [ ] **12. Settings.**
  - **What changes:** `presentation/screens/CompanionScreen.kt` and `CompanionViewModel.kt` (the three
    rows and the privacy lines), `presentation/screens/VoiceSettingsScreen.kt` (`LiveModelRow` becomes
    the model choice), the comments that name Gemini 3.8 Live
    (`CompanionConfig`, `LiveModelResolver`, `VoiceIo`, `VoiceLoop`, `AuraOverlayService`),
    `presentation/README.md`, `CHANGELOG.md`.
  - **Logic:** a new microphone choice applies to the open call at once; a new model or voice applies
    to the next call.
  - **Done when:** `CompanionViewModelTest` covers saving each choice and hiding them without a key; on
    the phone, switching to push to talk during a call changes the mic button; and
    `grep -rn "3.8 Live\|gemini-3.8-live" aura-android/app/src` finds nothing.

## Left out on purpose
- Separate switches for "always open" and "push to talk": they could contradict each other.
- A hang-up button beside Pause: it is one slip from ending the call during a task, as with Cancel.
- Switching to another model on a quota error: the person chose it, and should know.
- Sending audio only when Silero hears speech: the server needs the silence to know a turn ended.
- A setting for the 5-minute hang-up: nobody has asked for another value.
- Spoken step-by-step progress: "how's it going?" gives it when wanted; unasked, it is chatter.
- Google Search inside Live: AgentCore already searches, and one route for facts is easier to trust.
