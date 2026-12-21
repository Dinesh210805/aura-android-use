# An efficient, confident agent: fewer model calls, precise taps, a tidy browser

> **Status:** in progress. **Written:** 2026-11-25. **Branch:** main.

## Goal
Users say AURA is slow. The on-device test runner (`benchmark/agenttest`) shows the model is about
90% of a task's time on the user's Gemini model (low thinking, which cannot be turned off), and
some single calls take 60–157 s while returning about 40 tokens. The user wants the agent to work
like an efficient person who knows the phone:
- act confidently once the path is clear, without re-checking;
- when unsure how an app does something, look it up first (a web search for the app's help page)
  without opening the browser window;
- when nested elements give several som_ids for one target, pick the most precise one;
- when it already knows several steps on one screen (type `24×7`, then press `=`), run them in one
  call instead of one model call per tap, but only when sure, clearing leftover state first
  (press `AC` when the calculator shows an old value);
- never leave the browser open over the phone after it is done with it.
And the runner must show why a single model call takes a minute (a rate-limit retry, or a slow
answer).

## End product
"Open the calculator and work out 24 × 7": the agent opens Calculator, reads the screen once, and
sends one `do_steps` chain (`AC` if an old value shows, `2`, `4`, `×`, `7`, `=`), and the reply
says 168. When a task used the browser and then moves to another app, the browser shrinks to its
ball before the next action. `out/timing.md` lists, per case, each model request's HTTP status and
time, so a 429 retry is visible.

## Out of scope
- A new step-chaining tool: `do_steps` (`agentcore/DoSteps.kt`) already finds each target by label
  on a fresh screen, acts only on exactly one match, stops on none or several, checks `expect`,
  and sends every action through the gate. Only the prompt is missing.
- Changing the model, provider or thinking level.
- Shrinking the prompt (about 7–14k tokens per call): its own spec, after these numbers.

## Steps
- [x] **1. Baseline, and the model requests' HTTP status in the runner**
  - **What changes:** `benchmark/agenttest/cases/calc-24x7.json`, `browser-then-clock.json` (new);
    `benchmark/agenttest/agenttest.py` (`wait_for_result` collects requests; `result.json`
    `requests` (new); `timing.md` gets a `requests` column).
  - **Logic:** in debug builds `OpenAiCompatProvider` logs every model request's reply as
    `AuraAgentHttp: ← <code> in <ms>ms <error body>` at level W. The phone's log buffer rotates
    fast, so `wait_for_result` reads `logcat -d -v epoch -s AuraAgentHttp:W` on each 2 s poll and
    keeps each new line's code and ms. `result.json` `requests` lists them; `timing.md`'s
    `requests` column shows `<count> (<non-200 codes>)`, e.g. `5 (429×2)`.
  - **Done when:** `run all` on the build before step 2 writes `out/timing-before.md` (copied by
    hand from `timing.md`) with a `requests` column filled for every case.
  - **Evidence so far (2026-11-25, before the `requests` column):** `calc-24x7` 171.3 s, model
    calls `[157 s, 8 s]`; `browser-then-clock` 185.5 s, model calls
    `[67, 5, 3, 61, 10, 14, 4, 2, 3]`; `clock-timer-tab` 24.4 s; `email-self-cancel` 13.5 s.
  - **Evidence (2026-11-26):** `out/timing-before.md` has the `requests` column for all four
    cases: browser-then-clock 13 (503×3), calc-24x7 19 (503×3), clock-timer-tab 5,
    email-self-cancel 3.

- [x] **2. The prompt: work style, precise targets, chained steps**
  - **What changes:** `agentcore/ContextAssembler.kt`: `SystemPrompt` (`<working_style>` (new),
    right after `</routes>`) and `SCREEN_GUIDE` (two paragraphs);
    `app/src/test/.../agentcore/ContextAssemblerTest.kt` (two tests (new)).
  - **Logic:** only what the prompt does not say yet (`<routes>` already ranks deep links before
    the screen, and `web_search` then `web_extract` for questions about the world):
    - `<working_style>`: "Work like an efficient person who knows the phone. Once the path is
      clear, act on it without re-checking. When you are unsure how an app does something, look it
      up before trying: web_search for the app's help on it, then web_extract the help page. They
      run without opening the browser."
    - `SCREEN_GUIDE`, targets: "When nested elements cover your target, act on the smallest one
      that is the target itself and can be acted on: the button, not the card around it; the text
      field, not its row."
    - `SCREEN_GUIDE`, chains: "When you already know the next steps on this screen, run them in one
      do_steps call instead of one call each, for example type the text and then press the
      button. Use only labels you saw on the screen you just read, and at most six steps. If the
      screen holds something left over (an old value, old text in a field), clear it as the first
      step. If you are not sure of a step, do it on its own."
  - **Done when:**
    - `./gradlew :app:testDebugUnitTest --tests "*ContextAssemblerTest*"` passes, with the new
      tests `system prompt has the working style after the routes` and `screen guide says to pick
      the smallest nested element and to chain known steps`;
    - on the phone, `run calc-24x7` prints `done`, its reply contains `168`, and
      `out/calc-24x7/<ms>/steps.jsonl` has a `"tool": "do_steps"` record;
    - that run's `spans.jsonl` `system_instructions` contains `<working_style>`.
  - **Evidence (2026-11-26):** `ContextAssemblerTest` 22 tests, 0 failures, including both new
    ones. `run calc-24x7`: `done`, reply "24 × 7 = 168.", `steps.jsonl` has one `do_steps` with
    six steps (Clear 2 4 Multiply 7 Equals), and `<working_style>` is in `spans.jsonl`.

- [x] **3. The browser shrinks before the agent acts elsewhere**
  - **What changes:** `mcp/bridge/AppBrowserBridge.kt` (`shrinkIfShown()` (new, suspend),
    `SHRINK_WAIT_MS` (new)); `agentcore/ToolHub.kt` (`beforeScreenAction` (new constructor
    parameter), awaited in `HubTool.dispatch`); `agentcore/AgentCore.kt` (passes it);
    `agentcore/README.md` (the `afterTurn` paragraph).
  - **Logic:** `shrinkIfShown()` shrinks a full-size window the agent opened to its ball, on the
    main thread under the bridge's `mutex`. Unlike `tidyAfterRun` it never ends a sign-in
    hand-off: mid-task the user may be logging in while the agent waits. Browser tools can hold the
    mutex for a while, so it gives up after `SHRINK_WAIT_MS` (1 s); the end-of-turn
    `tidyAfterRun` still runs. In `dispatch`, before `source.call`, a phone tool that changes the
    screen (`spec.origin == PHONE`, risk not READ) whose name does not start with `browser_`
    awaits `beforeScreenAction()`. With no browser window up it returns at once.
  - **Done when:** `./gradlew :app:assembleDebug` builds; on the phone `run browser-then-clock`
    ends with the Clock app in front and no full-size browser window in its `final.png`.
  - **Evidence (2026-11-26):** `:app:assembleDebug` BUILD SUCCESSFUL. `browser-then-clock`'s
    `final.png` shows Clock's Alarm page with the browser shrunk to its ball.

- [ ] **3b. A tap settles in about half a second, not a second**
  - **What changes:** `mcp-server/.../server/ScreenSettle.kt` (`Config.sampleMs`,
    `Config.stableMs` (new); the wait loop); `ScreenSettleTest.kt` (a new test, and the cap test's
    script lengthened to outlast the cap at the new sampling step).
  - **Logic:** the runner showed every calculator tap waiting ~1.1 s (`settled: true`,
    `screen_changed: true`): something keeps sending accessibility events (a status-bar speed
    meter, the calculator's preview), so the 300 ms quiet window never completes, and the old
    loop only looked at the tree once per 300 ms window and needed two identical looks. Other
    tools (UI Automator's `waitForIdle`, mobile MCP servers' "poll every 200 ms, identical for
    250 ms") point the same way. Now the loop drains events in 150 ms steps: 300 ms with no
    events still settles at once (exit 2); while events keep coming, the tree is sampled every
    step and settles once unchanged for 250 ms (exit 3). The 1.5 s cap is unchanged.
  - **Done when:** `./gradlew :mcp-server:test` passes (all 587+, including
    `a steady ticker on a still screen settles in about half a second, not a second`); on the
    phone, `calc-24x7`'s taps show `settle` under 600 ms in `steps.jsonl`.
  - **Evidence (2026-11-26), not met:** `:mcp-server:test` passes, but on the phone the six taps
    settled in 1030–1444 ms. Likely cause: one tree read costs about 470 ms on this phone (a
    `read_screen` call's `action` time), and exit 3 needs two reads, so it lands near 1 s whatever
    `sampleMs` is. The unit test's fake bridge reads in 0 ms, so it could not show this. Next: make
    the tap result record the exit and the read count, confirm, then fix.

- [ ] **4. Measure after, and the docs**
  - **What changes:** `CHANGELOG.md` (Unreleased), `README.md` (roadmap).
  - **Logic:** `run all` on the build after step 3; compare with `timing-before.md`.
  - **Done when:** a before/after table per case (time, model calls, tool steps, requests) is in
    this step's evidence, and `calc-24x7` uses fewer model calls after than before.

## Left out on purpose
- **A code check that the agent "is sure" before chaining:** `do_steps` already stops on a
  missing, duplicated or unexpected label, which is the check that matters.
- **Picking som_ids in code:** the model sees the whole tree; one prompt line is enough until the
  runner shows mis-taps.
- **Turning off the `BODY[n]` request logging:** it floods logcat in debug builds only; release
  builds never log bodies.
