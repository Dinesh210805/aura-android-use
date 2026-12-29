# AndroidWorld benchmark

> **Last reviewed:** 2026-11-26.

Scores AURA on Google's [AndroidWorld](https://github.com/google-research/android_world)
benchmark, two ways: AURA's **on-device agent**, and AURA's **MCP server** driven by Claude
Code from the PC.

```
benchmark/
  README.md     this file
  suite/        the harness: the browser suite, the runner, the report and publisher
  agents/       command-line agent profiles (Claude Code + AURA MCP)
  results/      every run, one folder per task              (git-ignored working data)
  .runtime/     bench bridge home, emulator log, page preview (git-ignored)
```

Published runs are the copy that is committed: `aura-android-use-website/benchmarks/<run>/`,
with the videos on a GitHub Release (see *Publishing*).

## How it works

AndroidWorld grades a task by reading **device state** afterwards, through
`task.is_successful(env)`. It checks the row in the app's database, the file on disk, or
the setting that should have flipped. It never looks at how the agent got there.

So neither target is driven step by step like M3A. For each task:

1. AndroidWorld seeds the app data and pins the clock (`task.initialize_task`).
2. The goal goes to the agent: to AURA over the debug broadcast
   `com.aura.aura_ui.AGENT_SPIKE`, or to Claude Code on stdin.
3. The agent works until it finishes, or until it times out and is stopped.
4. AndroidWorld's validator gives the verdict. Nothing here edits or second-guesses it.

## How this differs from a stock AndroidWorld run

Publish these alongside any number. `report.py` prints them on the site, and the suite shows
them under "How this run is scored". Change together: `TARGETS` in `suite.py`.

**MCP target (Claude Code + AURA's MCP server): the stock suite.**

| | |
|---|---|
| Tasks | All **116**, including the 25 information-retrieval tasks. Claude's final message is its typed answer (`env.interaction_cache`). |
| Clock | AndroidWorld's own **2023-10-15**. The phone makes no model calls here, so it does not need today's TLS. AURA's `web_search` and browser tools cannot reach the internet on that clock; no AndroidWorld task needs them. |
| Budget | AndroidWorld's step budget, **10 × complexity**, counted as actions on the phone (tap, type, swipe, open…). Looking (`read_screen`, `get_screenshot`, the profile's `step_budget_free` list) is free, as a stock agent's screenshot is, and so are Claude Code's own tools. The 20-minute wall clock only guards against a hung run. |
| Seed | **30**, one instance per task: upstream `run.py`'s default. |

**On-device target (AURA's own agent): three deviations.**

| Deviation | Why |
|---|---|
| The **information-retrieval** family (25 of 116 tasks) is excluded, so the score is out of 91. | Those tasks are graded on a typed answer; AURA's on-device agent has no channel to give one. Their seed data also uses literal 2023 dates that the clock shift cannot move. |
| The device clock is shifted from 2023-10-15 to **2026-10-15**. | AURA calls a cloud model from the device. TLS on a phone that thinks it is 2023 rejects today's certificates. Every date in the scored tasks derives from `device_constants.DT`, so each task stays internally consistent. Weekdays change. |
| **No budget.** Each task runs until the agent answers, fails or hits its own 60-minute limit (`TurnLimits.maxWallClockMs`); the suite's 3,600 s limit only stops a hung phone. | AURA's loop runs on the phone, so its steps cannot be counted from the PC. Speed is read from the run logs and `efficiency.md` instead of cut off. |

## One-time setup

Everything below is git-ignored. Nothing in this folder needs an API key: AURA's provider
key is entered inside the app on the emulator and never leaves it, and Claude Code uses its
own sign-in.

1. **Emulator.** In Android Studio, create an AVD with hardware **Pixel 6**, system image
   **API 33 "Tiramisu", Google APIs, x86_64**, and the name **`AndroidWorldAvd`**. Use the
   Google APIs image, not the Play Store one: AndroidWorld needs `adb root`.
2. **Tools.** Install Python 3.11 and `ffmpeg`. Python 3.12 does not work, because
   AndroidWorld pins matplotlib 3.6.1, which has no 3.12 wheels. `ffmpeg` records the
   page video and joins phone recordings longer than 180 s.
3. **AndroidWorld.** Clone it into the repo root at the pinned commit, then build a venv.
   On Windows, run these commands from Git Bash.
   ```
   git clone https://github.com/google-research/android_world android_world
   git -C android_world checkout 2dfc5ca3dc590efe9c72ce768f2b04182f2f75c7
   python3.11 -m venv androidworld-venv
   androidworld-venv/Scripts/python -m pip install -r android_world/requirements.txt   # bin/ on macOS/Linux
   androidworld-venv/Scripts/python -m pip install -e android_world
   ```
   Do not edit anything in `android_world/` or the venv. The one Windows fix that is
   needed is applied at runtime by `aura_androidworld._fix_apk_install_on_windows`.
4. **Emulator settings.** Keep rendering on the GPU and audio off. Software rendering burns
   CPU the agent and the recorder need, and a starved run times out and looks like an agent
   failure. The suite boots with **`-gpu angle_indirect`** (ANGLE over Direct3D,
   `device.EMULATOR_GPU`): with `-gpu host`, the emulator here started failing
   `glReadPixels` (error 0x506 in `emulator.log`) and every screenshot came back plain white,
   which blinds the agent, the recorder and the live view at once. If screenshots turn white,
   look for that error and restart the emulator. Use the Windows High performance power plan,
   stay plugged in, and run `gradlew --stop` first. The suite starts the emulator for you,
   with its window, which is where you use the phone by hand:
   `emulator -avd AndroidWorldAvd -no-snapshot -grpc 8554 -no-audio -gpu angle_indirect`. The
   page only mirrors its screen. Add `-no-window` yourself to save a little CPU when you never
   need to touch the phone. Don't resize the window from a script: it can go blank until the
   emulator restarts.
5. **Install the benchmark apps.** This runs once per fresh AVD and takes several minutes:
   ```
   androidworld-venv/Scripts/python benchmark/suite/aura_androidworld.py --perform_emulator_setup
   ```
   If it stops on `Failed to download and install APK for osmand`, `adb install` hit its
   timeout on the 350 MB OsmAnd APK. Install that file by hand from
   `%TEMP%/android_world/app_data/` with `adb install -r`, then run the command again: it
   skips apps that are already installed. Read its `Failed to automatically setup app X`
   warnings: such an app still opens on its first-run or permission screen, and every task in
   it starts behind that screen. Run the command again (it redoes the setup steps), and open
   the app by hand to check. To start over, boot the AVD once with
   `-wipe-data`, then do steps 5 and 6 again; setup pairs the bench bridge again by itself
   once you delete `benchmark/.runtime/bridge-home/`.
6. **Install AURA.** It must be a debug build, because the debug receiver it is driven
   through only exists in debug builds:
   ```
   cd aura-android && ./gradlew :app:installDebug
   ```
   Open AURA on the emulator, finish onboarding and turn on its accessibility service. For
   the on-device target, also pick a provider, model and key in Settings → Agent Brain.
7. **For the MCP target:** Node 18+, `npm install -g aura-mcp-connect@latest`, and the
   `claude` CLI signed in. Pairing is automatic (see below).

**Use an emulator with no personal accounts or data.** Recordings, `live.log` and
`agent.log` contain everything on the screen and everything the agent read. A synced Google
account puts its contacts, mail and photos into every one of them.

Check the code with `external_agent.py --selfcheck`, `referee.py --selfcheck`,
`report.py --demo` and `publish.py` (all in `suite/`). None of them needs the emulator.

## Running: the suite

```
androidworld-venv/Scripts/python benchmark/suite/suite.py      # opens http://localhost:8777
```

1. **Pick a target:** *MCP server* (Claude Code drives the phone through AURA's MCP tools) or
   *On-device agent* (AURA's own agent).
2. **Setup runs by itself** (`device.up`) and shows each step: boot the emulator, check AURA,
   start the phone's MCP server, reach it, pair the bench bridge, connect, build AndroidWorld's
   env. A step it cannot fix says what to do, with a Retry button.
3. **Task list:** every task of the target with its exact goal (AndroidWorld derives each
   task's parameters from the seed and the task name, so the goal is known before it runs),
   its last result, time, phone actions and cost. Run one, a selection, all, the failed ones
   again, or resume the ones not run yet. More than 3 tasks asks first, with a time and cost
   estimate from past runs. Each finished task has its video and logs one click away.
   *Preview page* builds the run's public pages locally; *Publish to website* publishes them.
4. **While running:** the run's task list on the left; in the middle a time bar, *Stop after
   this task* / *Stop now*, and three tabs: **Steps** (AURA's own step log: every tool call
   with its input, result and the screen, tap marked), the agent's activity (Claude's tool
   calls, results and words, or AURA's log) and AURA's app log (logcat). A stopped task is
   recorded as stopped, never as a FAIL.

The **phone panel** on the right of every screen is the emulator's display, live: the suite
reads it from the emulator's gRPC port (`streamScreenshot`, about 12 frames a second, only
when the screen changes) and serves it as `/screen.mjpg`. It reads the emulator, not the
phone, so it costs the phone nothing. It is view-only.

**Recording** (per run): *This page* (default on Windows with ffmpeg) films the browser
window titled "AURA Bench", so the video is the task list, the agent's activity and the phone
together, and nothing else on your screen. The window is kept on top while a task runs. Keep
the suite in its own browser window (other tabs in front change the title). It encodes with
Intel Quick Sync when the driver allows, else x264. *Phone only* uses the emulator's own
`screenrecord`. *Off* records nothing.

| Target | Results | Agent |
|---|---|---|
| MCP server | `benchmark/results/claude-code-aura-mcp/<model>/<Task>/` | `agents/claude-code-aura-mcp.json` |
| On-device agent | `benchmark/results/aura-on-device/<Task>/` | `AuraAgent` over the debug broadcast |

Each task folder holds `meta.json` (the verdict, what the agent reported, AURA's version),
`run.mp4`, `live.log` (written as the run goes, so it can be opened mid-task), `app.log`,
the agent's raw output, `session/` and AndroidWorld's own `checkpoint/`.

`session/<id>/` is **AURA's own step log**, the record its in-app session viewer shows:
`metadata.json` (every tool call with its arguments, result, timing and tap coordinates) and
`screenshots/<index>.<ext>`. The phone writes it to `files/mcp_logs/` for every MCP
connection and agent run; the suite copies the sessions that started during the task off the
phone every 4 s (`device.pull_sessions`, one `run-as tar` over adb, so AURA must be a debug
build).

On the on-device target that log stays empty for the new agent (`agentcore/`), which keeps its
own run log in `files/agentcore/traces/`. The suite counts the lines of each of its JSONL files
before a task and copies the lines added during it to `<Task>/agentcore/` (`device.pull_traces`,
also one `run-as tar`). Line counts, not times, split tasks: AndroidWorld resets the clock to the
same date at every task. After each task `efficiency.py` rewrites
`benchmark/results/aura-on-device/efficiency.md`: per task the verdict, seconds, actions, model
calls, input tokens, distinct screens, revisits, history-tool calls (`screens`, `screen`,
`screen_diff`), the share of actions carrying a `seen` note, and the longest streak of the same
failing call, then a totals row with the pass rate and medians. Run it by hand with
`python benchmark/suite/efficiency.py` (or `--self-test`).

### How the MCP target reaches the emulator

The bench runs its **own** bridge: `aura-mcp daemon` on port **4817** with its home in
`benchmark/.runtime/bridge-home/`, so your everyday bridge on 4816 and its pairing with a real
phone are never touched. The emulator sits behind its own NAT, so `device.py` forwards the
phone's signalling ports (`47821`–`47825`) with `adb forward` and pairs with
`--host=127.0.0.1:<port>`; WebRTC then connects on its own. The first pairing reads the PIN
from AURA's MCP tab and taps Approve only when the code on the phone equals the bridge's.
AURA's MCP server is started with the debug broadcast `--es mode mcp_start`, because its
service is not exported to the shell.

`benchmark/.runtime/bridge-home/.aura/webrtc.json` is the bench's pairing token. It never leaves
this machine; delete it to pair again.

### Publishing

*Publish to website* (`suite/publish.py`) puts the current target's run on the website, at
`/benchmarks/<run>/`, where `<run>` is `claude-code-aura-mcp-<model>` or `aura-on-device`.
Publishing the same run again replaces its pages.

1. Every video is uploaded to a new GitHub Release `bench-<run>-<stamp>`, created with
   `--latest=false`: the website's download links use `releases/latest`, which must stay the
   newest APK. Videos never enter git; the pages play them from the release.
2. The pages are built in a temporary worktree of `origin/main`, never in your checkout:
   index, one page per task (full goal, verdict, video, AURA's step log with screens, the
   logs), `run.json`, and `benchmarks/index.html` listing every published run. Screenshots
   are shrunk to 540 px JPEG, which keeps a full run to a few MB. Your home folder is
   replaced with `~` in published logs.
3. They are committed on `bench/publish-<run>-<stamp>`, pushed, and a pull request to main
   is opened. Nothing is live until you merge it; Vercel deploys main.

Needs `gh` signed in with push access. The page shows each stage and the PR link.

### Other entry points

| Entry point | Use it for |
|---|---|
| `external_agent.py --profile NAME [--tasks=A,B]` | The suite's runner without a page: headless batch runs of any profile. |
| `aura_androidworld.py [--tasks=A,B]` | On-device batch runs with AndroidWorld's stock runner and checkpoints in `./runs/`. |
| `referee.py` (port 8778) + Settings → Eval → AndroidWorld on the phone | Starting on-device runs from the phone's cockpit. The phone reaches the PC at `10.0.2.2:8778`. Do not run tasks from it and the suite at the same time. |
| `device.py up [ondevice]` | Just the setup steps, in a terminal. |

## The rules, for every target

AndroidWorld's own runner (`suite_utils.run`) seeds the task, asks the validator and tears
down; `external_agent.run_one` only adds the camera and `meta.json`.

- The agent gets the **goal only**: not the task name, seed or validator. A command-line
  agent runs in an empty temp directory outside the repo.
- The overlay of touch coordinates is hidden at the start of every task
  (`env.hide_automation_ui()`), as stock M3A, T3A and SeeAct do.
- **`done` = exit 0 before the deadline** for command-line agents. A timeout or non-zero exit
  scores 0 even if the validator would pass, as in stock `suite_utils`. `meta.json` keeps the
  raw `validator_success` beside the gated `success`.
- `AW_MAX_STEPS` carries the stock budget `int(10 * complexity)`. A profile with
  `step_budget_free` has it enforced by the harness: every phone action outside that list is a
  step, and the action after the last one stops the run, which scores 0 (`out_of_steps` in
  `meta.json`), as a stock agent out of steps does. The wall clock (`timeout_s`, or the
  suite's limit) is only a safety net.
- An answer written to `AW_ANSWER_FILE`, or Claude's final message, lands in
  `env.interaction_cache`, where stock agents' `answer` action puts it.

### Writing a profile

`agents/<name>.json`: `command` (argv list), `stdin` (`"goal"` sends the goal on stdin, which
avoids shell quoting), `defaults` and `--set KEY=VALUE` for `{placeholders}`, `env`,
`timeout_s`, `models` (the suite's model menu), and `parser` (`claude-stream` reads
`claude -p --output-format stream-json --verbose`: live events, cost, turns, tokens and MCP
tool calls). Without a parser, each stdout line is shown live as-is, and the agent can write
`AW_USAGE_FILE`: `{"turns","tool_calls","input_tokens","output_tokens","cost_usd"}`. The
contract is in `external_agent.py`'s docstring. Literal braces in a command need doubling
(`{{`, `}}`).

`claude-code-aura-mcp` is **stock Claude Code, set up the way a user would**: AURA added as
an MCP server (`--strict-mcp-config`, the bench bridge only) and AURA's own `aura-phone` skill,
the file `aura-mcp-connect` ships, placed in the run's folder as `.claude/skills/aura-phone/`.
Claude Code keeps its default system prompt and tools, with two kinds taken away
(`--disallowedTools`): shell access (`Bash`, `PowerShell`, `Monitor`), because this PC has `adb`
to the emulator and a shell would let it skip AURA; and tools that act outside the run
(scheduling, remote triggers, notifications, publishing). `--setting-sources project` leaves
out your own settings, hooks, plugins and CLAUDE.md, which other users do not have. Its one
fixed instruction (`{framing}`) says the requests are about the phone, as every stock
AndroidWorld agent is told it operates a phone. Each run's `meta.json` records the tools and
permission mode Claude Code itself reported (`agent.usage.tools_available`,
`permission_mode`).

**Models are full IDs** (`claude-sonnet-5-5`, `claude-opus-5-5`, `claude-haiku-5-5`), never
aliases that move to a newer model. Results are kept per model
(`benchmark/results/claude-code-aura-mcp/<model>/`): switching the model in the suite switches the
task list, the pass rate and the report to that model's runs.

**Cost** is Claude Code's own `total_cost_usd`: the tokens used, cache writes and reads
included, priced at Anthropic's API list prices, including its small background calls. On a
Pro or Max subscription it is what the run would cost on the API, not what you are billed.

### Limits to know about

- **The harness cannot confine an agent to its tools.** The host has `adb`. Confinement lives in
  the profile; check `tools_available` in `meta.json` before trusting a number.
- **MCP and on-device numbers differ in one rule.** `AuraAgent` reports `done=True` even after a
  timeout, so an on-device run that times out can still score. A command-line agent cannot.
- **Steps are counted from the agent's own stream**, live, so the budget can stop it. The
  phone's session log records the same calls, with screens, for reading afterwards.
- **Claude Code takes about 15 s to start** on every task. It does not use steps.

## Gotchas the code handles

Each of these looks like an agent failure if it breaks:

- **AndroidWorld switches AURA's accessibility service off.** Building the env overwrites
  `enabled_accessibility_services` with only its own forwarder, and so does
  `refresh_env`. `restore_aura_a11y` adds AURA back before every task.
- **IPv6.** AndroidWorld's `svc wifi enable` gives the emulator an IPv6 address with no
  route, so model calls fail. IPv6 is disabled before every task.
- **AURA not listening.** After an install or reboot, the debug receiver is not registered
  until AURA has run once. Setup opens AURA itself and checks again.
- **The bridge losing the phone.** Before each MCP task the suite checks the bench bridge
  still reaches the phone and reconnects; if it cannot, the run stops rather than filing the
  rest as FAILs.
- **Timeouts and stops.** The agent's whole process tree is killed (Claude Code spawns
  children), and an on-device run is cancelled with `--es mode cancel`. Otherwise it keeps
  tapping during the next task's setup.
- **Goal quoting.** Goals go on stdin, or are shell-quoted for the broadcast, because
  AndroidWorld goals contain apostrophes and quotes.

## On-device agent tests (`agenttest/`)

Quick checks of the debug build on a real phone over USB, without AndroidWorld: a coding agent
gives the agentcore agent a goal, swaps in test data, and puts the user's own data back after.
Spec: `docs/specs/benchmark/feature-device-agent-tests.md`.

```
python benchmark/agenttest/agenttest.py backup        # save the agent's data
python benchmark/agenttest/agenttest.py restore [ms]  # put it back (newest by default)
python benchmark/agenttest/agenttest.py verify [ms]   # prints "unchanged" or what differs
python benchmark/agenttest/agenttest.py run <case>... | all   # cases/, cards answered by each case's "answers"; --mode ask|auto|bypass
python benchmark/agenttest/agenttest.py watch <case | "goal">  # stream a run live; cards wait for `answer`
python benchmark/agenttest/agenttest.py answer "<option>"     # answer the card `watch` printed
python benchmark/agenttest/agenttest.py effects               # measure the press checker on effects.json, 3 runs
python benchmark/agenttest/agenttest.py effects --desktop     # the same on this PC, no phone (build :desktop:installDist first)
```

- `run` writes `out/<case>/<ms>/` (`steps.jsonl`, `spans.jsonl`, `final.png`, `result.json` with the
  reply, the cards and their answers, and where the time went) and `out/timing.md`, one row per case.
- `watch` prints a line per run-log record as it lands (`STEP`, `SEEN`, `NOTE`), saves a screenshot
  per screen (`SHOT <path>`), prints each card once (`CARD <question> || <options>`) and ends with
  `END <status> <reply>`. It never answers a card. Claude Code runs it under its Monitor tool, reads
  the shots, and answers with `answer`.
- Cases: `alarm-set`, `apple-music-play`, `browser-then-clock`, `calc-24x7`,
  `chatgpt-poem-word-joyboy`, `clock-timer-tab`, `email-self-cancel`, `keep-checklist`,
  `maps-drive-time`, `sms-self`, `whatsapp-location-self`, `youtube-play-first`. A card a case's
  `answers` does not name gets its last option (no).

- The data set is `databases/agentcore.db` (with `-wal`, `-shm`), `shared_prefs/agentcore.xml`
  and `agentcore_logs.xml`, and `files/agentcore/` except `traces/` (the run log).
- Backups go to `agenttest/.backup/` (git-ignored); every backup is kept.
- Only the debug build (`com.aura.aura_ui.feature.debug`). Its keys, connectors and model are set
  up once by hand in that app, and never read or copied.

**Safety rules.** Sends go only to the test email and phone number in `agenttest/.local.json`
(git-ignored: `{"email": "...", "phone": "..."}`). Never order, pay, delete, edit existing
things, or call. Nothing sends input to the phone while an agent run is in flight. Nothing
uninstalls the debug app or clears its data.

## Files

All in `suite/`.

| File | What it is |
|---|---|
| `suite.py`, `suite.html` | The browser suite: target, setup, task list, live run view with AURA's step log, the agent's activity and AURA's app log. |
| `device.py` | The machine: emulator, adb, AURA's MCP server, the bench bridge and its pairing, the live display (`PhoneScreen`), AURA's app log (`AppLog`), step log (`pull_sessions`) and agentcore run log (`pull_traces`), the phone recorder. |
| `desktop.py` | Page recording: finds the suite's browser window and films it with ffmpeg. |
| `external_agent.py`, `../agents/` | The runner (`run_one`) and the command-line agent contract. |
| `aura_androidworld.py` | The on-device adapter (`AuraAgent`) and the shared pieces: `RESULTS`, `RUNTIME`, `SEED`, `scored_tasks`, `restore_aura_a11y`, `shift_device_year`, `find_adb`. |
| `referee.py` | Host side of the on-device cockpit: `/prepare` seeds a task, `/score` grades it. Binds to loopback only. |
| `gen_androidworld_tasks.py` | Regenerates `app/src/main/assets/eval/androidworld.json`, which is the cockpit's task list and `report.py`'s denominator. Run it after bumping the pinned commit. |
| `efficiency.py` | `efficiency.md` for the on-device target, from each task's `meta.json` and `agentcore/` run log. |
| `report.py`, `theme.py` | Build a run's pages (index, task pages, step log) from a results folder, in the website's look; `theme.py` is shared with the suite page. |
| `publish.py` | The Publish button: videos to a release, pages by pull request. |

To bump AndroidWorld: check out the new commit, reinstall it into the venv, run
`gen_androidworld_tasks.py`, then update the commit hash above and in the setup steps.
