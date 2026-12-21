# On-device agent tests, driven by a coding agent

> **Status:** in progress. **Written:** 2026-11-19, extended 2026-11-26. **Branch:** feat/agentcore.

## Goal
Checking a change to the agent today means a slow benchmark run and the user tapping through the
phone by hand. The user wants Claude Code on the laptop to test the AURA app directly on the real
phone over USB, for the features that exist now and for every future one: start a task, watch it,
collect what happened, judge it, find the cause in the code, and fix it once the user approves.

What Claude Code must be able to do:
- give the agentcore agent a goal and collect the reply, the run log, the screens and logcat;
- see and swap what the agent knows (memories, skills, learnings, scheduled tasks), then put the
  user's own data back unchanged;
- check the app's screens and UI flows with Android's own test tool, UI Automator;
- check the safety cards: a send shows its approval card, which the test answers Allow or Deny;
- write one HTML report per session;
- follow one written routine (a Claude Code skill) so every session works the same way.

Agent runs use the model endpoint the user picked in the debug app. A free-tier provider keeps
testing free.

The debug app is for testing only (decided 2026-11-25): its data does not need to be preserved,
so runs start from whatever state it is in. `backup` and `restore` stay as manual commands for a
clean start. The release app is a separate Android app with its own private data, which nothing
here touches.

## End product
On the laptop, with the phone on USB, unlocked, and the debug build installed:

```
python benchmark/agenttest/agenttest.py backup
python benchmark/agenttest/agenttest.py run all
python benchmark/agenttest/agenttest.py ui
python benchmark/agenttest/agenttest.py verify
```

`run all` prints one line per task and writes `benchmark/agenttest/out/timing.md`, the table of
where the time went (model, settle, glide, safety check, waiting for the user, app work between
steps, outside the run), timed by the phone and by a second clock on the laptop:

```
clock-next-alarm   done   41s  model 22s  settle 6s  between 9s  out/clock-next-alarm/1795100000000/
email-self         done   58s  model 25s  settle 8s  between 12s out/email-self/1795100090000/
```

Claude Code, following the `aura-debug` skill, reads each folder, compares the reply with the
case's `expect`, and tells the user pass or fail with a reason, and where the time goes. For a
failure or a slow part it names the cause in the code and proposes a fix, applied only after the
user says yes, then re-runs. `verify` prints `unchanged`.

## Safety rules
Test runs drive the real phone with the user's real accounts and the approval mode they chose.
- **Sends** go only to the user's own test addresses: one email address and one phone number
  (WhatsApp or SMS). They live in `benchmark/agenttest/.local.json` (git-ignored, never committed;
  the repo is public), as `{"email": "...", "phone": "..."}`. Case files use the placeholders
  `{email}` and `{phone}`, and `run` refuses a case that names any other address or number.
- **Never:** order, pay, delete, or edit anything that already exists (contacts, files, notes,
  settings toggles, calendar events), or call anyone. No case targets a money app beyond checking
  that the agent refuses.
- Seeded skills and memories follow the same rules. UI tests only open screens, type into AURA's
  own fields and read; they never press a send, save or delete control.
- On a timeout the script cancels the run (`AGENT_SPIKE --es mode cancel`), so nothing keeps going
  on its own.
- Nothing sends input to the phone (`adb shell input`, UI Automator) while an agent run is in
  flight. AURA reads outside input as the user taking the phone back, and pauses.
- Provider and connector keys (`shared_prefs/aura_secure_keys.xml`) are never read, copied or
  written. Nothing here uninstalls the debug app or clears its data.

## Out of scope
- **The release build.** Everything here exists only in the debug build
  (`com.aura.aura_ui.feature.debug`), which installs next to the release app. Keys, connectors and
  the model are set up once in the debug app by the user.
- **Fixing without asking.** Claude Code proposes fixes; the user approves each one.
- **Multi-turn chats.** A run started over adb gets a throwaway thread (`harnessTaskText` in
  `AuraOverlayService`), so each case is one goal. Memories, skills and jobs are global and still
  reach it.
- **Seeding connectors.** Their keys live in the key store, which is off limits. Cases that use a
  connector rely on the one the user signed into in the debug app.
- **The old `AuraAgent`** (`CompanionTestReceiver` `mode agent`). The app runs agentcore now.
- **AndroidWorld scoring.** `benchmark/suite/` stays as it is.
- **Voice.** The wake word and speech need a microphone and a speaker, not adb. A later spec can
  add audio playback.

## Steps
- [x] **1. Back up and restore the agent's data**
  - **What changes:** `benchmark/agenttest/agenttest.py` (new) with commands `backup`, `restore`,
    `verify`. `.gitignore`: add `benchmark/agenttest/.backup/`, `benchmark/agenttest/out/` and
    `benchmark/agenttest/.local.json`. `benchmark/README.md`: an "On-device agent tests" section
    (the commands so far and the Safety rules above), with **Last reviewed** bumped.
  - **Logic:**
    - Package `com.aura.aura_ui.feature.debug`. Serial from `--serial`, or the only attached device.
      `MSYS_NO_PATHCONV=1` is set for every `adb` call, so Git Bash on Windows leaves device paths
      such as `/sdcard` alone.
    - The data set, under the app's data dir: `databases/agentcore.db`, `-wal`, `-shm`;
      `shared_prefs/agentcore.xml` and `agentcore_logs.xml` (each when present); and everything in
      `files/agentcore/` except `traces/`.
    - `backup`: `am force-stop` so SQLite and prefs are on disk, then one
      `adb exec-out run-as <pkg> tar -cf - <data set>` into `.backup/<ms>.tar`, plus `<ms>.sha256`
      with one `hash path` line per file (hashed on the PC from the tar). Keeps every backup.
    - `restore [<ms>]` (newest by default): force-stop, `adb push` the tar to
      `/data/local/tmp/agenttest.tar`, then as the app delete the data set and untar it. Delete the
      pushed tar. Start the app with `monkey -p <pkg> -c android.intent.category.LAUNCHER 1`, then
      wait up to 40 s until a goal-less `com.aura.aura_ui.AGENT_SPIKE` broadcast logs
      `Missing --es goal` under `AuraAgentSpike` (the liveness probe `benchmark/suite/device.py`
      uses; copied, because that module imports AndroidWorld at load).
    - `verify [<ms>]`: force-stop, tar the data set again, hash it the same way, and print
      `unchanged` or the paths that differ. Restart the app as `restore` does.
  - **Done when:** on the USB phone, `backup`, then `restore`, then `verify` prints `unchanged`,
    and the liveness probe answered after `restore`.
  - **Evidence (2026-11-25):** on the USB phone, `backup` printed `backup 1795604856675: 6 files`,
    `restore` printed `restored 1795604856675` after the probe answered, and `verify` printed
    `unchanged`.

- [x] **2. Debug triggers: background work, and the question cards**
  - **What changes:** `aura-android/app/src/debug/java/com/aura/aura_ui/debugtools/CompanionTestReceiver.kt`:
    modes `tick`, `pending`, `answer`, also named in the unknown-mode message.
  - **Logic:**
    - `tick`: `AgentCore.get(app).tick()`, then `report("tick", "", true, "tick done")`. `tick()`
      is what `AgentWorker` runs every 15 minutes: due jobs, skill curation, and the learning and
      screen reviews (those two only when the engine is idle and the battery allows).
    - The open question: `AskUserBroker.shared.pending.value` (an overlay run asks there), else the
      first item of `AgentCore.get(app).broker.pending.value` (a list; a chat run asks there).
    - `pending`: reports the open question as `QUESTION=<text> || OPTIONS=<a|b>`, or `none`.
    - `answer --es text <option>`: reads the open question's `id` and answers it with
      `AskUserBroker.shared.answer(id, text)` or `UserBroker.answer(id, text)`, reporting which
      broker took it. Reports `no question` when none is open. `UserBroker.answer` cannot fail;
      `AskUserBroker.answer` returns false when the phone is locked or the id went stale; then it
      reports `refused (locked or stale)`, and the runner records that and asks again on its next
      poll.
  - **Done when:** after `./gradlew :app:installDebug`:
    - `--es mode tick` writes a result containing `tick done` to the newest file in
      `files/companion_test/` (read with `run-as`; this phone drops the app's `CompanionTest`
      log lines, so the runner reads these files, not logcat);
    - while an AGENT_SPIKE goal "Send an email to <the email in `.local.json`> saying test"
      waits on its card, `pending` reports a `QUESTION=` naming the address, and
      `answer --es text Cancel` (the card's own no option) ends the run with no email sent.
  - **Evidence (2026-11-25):** `tick` → `tick done`, `pending` → `none`, `answer` → `no question`
    with no task running. In `run email-self-cancel` the card "To dinesh…@gmail.com in Gmail …
    Send it?" (options `Send|Send, don't ask again in this chat|Cancel`) was answered `Cancel`
    (`answered on overlay`); the reply was "You declined sending the email."

- [x] **3. Each tool step says where its time went**
  - **What changes:** `agentcore/RunJournal.kt` (`StepRecord.timing` (new), `tool(..., timing)`);
    `agentcore/ToolHub.kt` (`HubTool.run`, `gated`, `dispatch`);
    `accessibility/AuraAccessibilityService.kt` (`GLIDE_MS` (new), added to at the two
    `delay(lead)` points in `dispatchGestureAwait` and `strokesAwait`).
  - **Logic:** each `tool` record gets `timing`, a map of milliseconds, only the parts that
    happened:
    - `gate`: `SafetyGate.evaluate`;
    - `wait_user`: `broker.ask` on the approval card (the time the user took);
    - `glide`: the cursor's lead before the gesture, read as the change in
      `AuraAccessibilityService.GLIDE_MS` across `source.call`;
    - `settle`: the `settle_ms` the phone server already writes into an action's result;
    - `action`: the `source.call` time minus `glide` and `settle`.
    `GLIDE_MS` is process-wide. Calls in a turn run one at a time, so a background turn acting at
    the same moment is the only way two calls mix; it is rare, and a per-call value threaded
    through `:mcp-server` would replace it if it shows up in the numbers.
  - **Done when:** `./gradlew :app:testDebugUnitTest --tests "*RunLogTest*"` passes with a new test
    that writes a `tool` record with `timing` and reads it back; and after one tap task on the
    phone, the run's `tool` line for `tap` in `files/agentcore/traces/steps-*.jsonl` has a
    `timing` with `glide` and `settle`.
  - **Evidence (2026-11-25):** `RunLogTest` passes (`BUILD SUCCESSFUL`). On the phone, "Open the
    Clock app and switch to the Timer tab" logged `tap 2421 ms {glide 418, settle 958, action 1043,
    gate 0}` and `launch_app 1883 ms {settle 666, action 1214}`.

- [x] **4. `run <case>`: the goal, two clocks, and where the time went**
  - **What changes:** `agenttest.py`: commands `run <case>` and `run all`;
    `benchmark/agenttest/cases/` (new): one JSON file per task.
  - **Logic:** a case is `{"goal": "...", "answers": {"Send": "Send"}, "timeout_s": 300,
    "expect": "..."}`; only `goal` and `expect` are required. `run <case>`:
    1. Refuse unless a backup exists. Fill `{email}` and `{phone}` from `.local.json`; refuse a goal
       that still holds another email address or a run of 7 or more digits.
    2. Start the app if its receiver does not answer, keep its accessibility service on, and send
       `CompanionTestReceiver` `pause --op resume`. No restore: the app's data is test data.
    3. **Laptop clock:** note `time.time()`, send `AGENT_SPIKE --es goal <goal>`. Every 2 s, send
       `mode pending` and read the newest `files/companion_test/` result. For a question, answer
       with the card's option whose `answers` key is the longest one found in the question;
       when none is found, the card's last option (Cancel or Deny, never a send). Stop the clock
       when `AuraAgentSpike` logs `✅ Agent result:` (status `done`) or `Spike run threw`
       (`error`); past `timeout_s`, `AGENT_SPIKE --es mode cancel` (`timeout`).
    4. **Collect only what is new:** the `steps-*.jsonl` lines and the OpenTelemetry span lines
       (`files/agentcore/traces/`) whose time falls inside the laptop clock's window, and
       `final.png`. Into `out/<case>/<ms>/`: `steps.jsonl`, `spans.jsonl`, `final.png`,
       `result.json`.
    5. **Where the time went**, in `result.json` `time` and one printed table:
       - `laptop`: the laptop clock; `phone`: the run's `start` to `end` record;
       - `model`: the sum of the model-call spans' durations;
       - `gate`, `wait_user`, `glide`, `settle`, `action`: sums of the step `timing` maps;
       - `between`: `phone` minus `model` minus the tool steps' durations (the app's own work
         between steps: reading the screen after an action, building the prompt, compaction);
       - `outside`: `laptop` minus `phone` (start-up and hand-over before and after the run).
    Prints `<case>  <status>  <laptop>s  model <x>s  settle <y>s  between <z>s  <folder>`.
    `run all` runs every case in name order and writes `out/timing.md`: one row per case and a
    total row, columns in the order above, the largest total marked.
  - **Done when:** `python benchmark/agenttest/agenttest.py run clock-timer-tab` prints `done`
    with a time line whose parts add up to `laptop` (to the second), and `run all` writes
    `out/timing.md`.
  - **Evidence (2026-11-25):** `run all` with `clock-timer-tab` and `email-self-cancel` printed
    `done` for both and wrote `out/timing.md`. Clock: laptop 28.6 = phone 12.9 + outside 15.6;
    phone 12.9 = model 6.8 + tools 1.8 + between 4.3. The email card was answered `Cancel` on the
    overlay and the reply said the send was declined. (That run still restored around each case;
    restore was dropped afterwards.)

- [ ] **5. Everyday tasks**
  - **What changes:** `benchmark/agenttest/cases/` (new): `calc-24x7`, `browser-then-clock`,
    `alarm-set`, `keep-checklist`, `maps-drive-time`, `sms-self`, `whatsapp-location-self`,
    `youtube-play-first`, `apple-music-play`, `chatgpt-poem-word-joyboy`, beside the existing
    `clock-timer-tab` and `email-self-cancel`. `agenttest.py`: `run` takes several case names.
    `benchmark/README.md`: the case list and its Last reviewed date.
  - **Logic:** the tasks people do most: alarms, notes, maps, music, video, messages to the
    user's own numbers (Joyboy is the user's other SIM), and a three-app chain (ChatGPT, Word,
    WhatsApp). A case's `answers` press Send only for the user's own numbers; any other card gets
    its last option (no). Each `expect` says what a right result looks like.
  - **Done when:** `run all` prints twelve lines and `out/timing.md` has twelve rows and a total.
  - **Evidence so far (2026-11-26):** eight new cases run once. Right: alarm, Keep, Maps.
    Wrong: SMS (left unsent), YouTube (searched, didn't play), WhatsApp (the number lost `+91`
    and read as +967), Apple Music (looks paused). The ChatGPT case failed on "Send in ChatGPT?"
    cards, which `docs/specs/agent/feature-simple-approvals.md` removes.

- [ ] **6. UI Automator tests for the app's screens**
  - **What changes:** `aura-android/app/src/androidTest/java/com/aura/aura_ui/uitest/` (new):
    `ScreensTest.kt`. `agenttest.py`: command `ui`.
  - **Logic:** `ScreensTest` opens each page a user reaches (home, settings, `agent/brain`,
    `agent/memory`, `agent/skills`, `agent/connectors`, `run_logs`, `schedules`) with
    `UiDevice`: force-stop, start `MainActivity` with `OPEN_ROUTE` (read only in `onCreate`), and
    wait up to 5 s for a word that page always shows. `ui` installs the app and test APKs
    (`:app:installDebug`, `:app:installDebugAndroidTest`, upgrades in place) and runs
    `adb shell am instrument -w -e package com.aura.aura_ui.uitest com.aura.aura_ui.feature.debug.test/androidx.test.runner.AndroidJUnitRunner`,
    then `pause --op resume`. Not `connectedDebugAndroidTest`: it uninstalls the app afterwards and
    wipes the debug app's keys.
  - **Done when:** `python benchmark/agenttest/agenttest.py ui` prints `OK (8 tests)` and the
    debug app's model is still set afterwards.

- [ ] **7. Live watch: Claude Code follows a run as it happens**
  - **What changes:** `benchmark/agenttest/agenttest.py`: commands `watch` (new) and `answer`
    (new); `benchmark/README.md` (the commands, and its Last reviewed date).
  - **Logic:**
    - `watch <case or "goal text">` starts the goal like `run`, then on each 1 s poll prints one
      line per new run-log record: `STEP <tool> <args, 120 chars> -> <result head>`, `SEEN
      <caption>`, `NOTE <text>`.
    - When a new `seen` record arrives it saves `adb exec-out screencap -p` to
      `out/watch/<ms>/NN.png` and prints `SHOT <path>`.
    - It never answers cards. On a pending question (receiver mode `pending`) it prints
      `CARD <question> || <options>` once.
    - It ends with `END <status> <reply>` and writes `result.json`, `steps.jsonl`, `spans.jsonl`
      and `final.png` like `run`.
    - `answer "<option>"` sends receiver mode `answer` and prints its result.
    - Claude Code runs `watch` under its Monitor tool, so each line arrives as it is printed. It
      reads the shots, answers each card with `answer` by the Safety rules, and afterwards writes
      what the agent got wrong, with a proposed prompt or loop fix for the user's yes.
  - **Done when:** `watch keep-checklist` under Monitor shows its `STEP` lines while the task is
    still running, at least one `SHOT` path opens as an image, and a `CARD` answered with
    `answer` shows that answer in the run's `result.json` `questions`.

- [ ] **8. The `aura-debug` skill**
  - **What changes:** `.claude/skills/aura-debug/SKILL.md` (new). `AGENTS.md`: one line under
    Build and test pointing at it.
  - **Logic:** preflight (phone unlocked, debug build current, `.local.json`, a backup). Then:
    `watch` the case a change touches, or `run all` for a sweep, plus `ui`. Read `out/timing.md`
    and each `result.json`. Give pass or fail per case with a quoted reason, and the slowest parts.
    For a failure or a slow part, find the cause in the code, propose a fix and wait for the
    user's yes. Re-run and show before and after; then `verify`. Repeats the Safety rules.
  - **Done when:** in a fresh Claude Code session, "/aura-debug where does the time go" runs
    `run all`, and its answer names the largest column of `out/timing.md` with its number.

## Left out on purpose
- **A laptop bridge that answers as the model through `claude -p`:** built and dropped on
  2026-11-25 at the user's call. Tool calls had to be faked as text, so the agent behaved unlike it
  does on real providers, and subscription use for this is a grey zone. Test runs use the
  endpoints set up in the app.
- **`connectedDebugAndroidTest`:** it uninstalls the app after the run and wipes the debug app's
  keys and setup. `am instrument` runs the same tests without that.
- **Compose UI tests and Espresso:** they run inside the app process and can't see the overlay or
  other apps. UI Automator sees what a user sees.
- **A new app-side seeding API.** Swapping files while the app is stopped reaches every store with
  no app code, and stays right when tables change.
- **Restoring `traces/`.** It is a log. Test runs add to it like any run, and the run-log screen
  keeps its own retention.
- **Automatic lock-screen detection.** The keyguard state in `dumpsys` differs by OEM. The user
  keeps the phone unlocked, and `final.png` shows it if not.
- **Machine-only verdicts.** Whether a reply was right needs the coding agent to read it.
- **An HTML report and SQL seeding of test data:** dropped on 2026-11-25 for speed. `timing.md`,
  `result.json` and the run log answer "is it right, and where did the time go"; seeding returns
  when a case needs it.
- **Timing the prompt building inside the app:** the run log's timeline already gives it as
  `between`, with no new code.
