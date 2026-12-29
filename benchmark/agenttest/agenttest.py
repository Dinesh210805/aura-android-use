"""On-device tests of the AURA debug build, driven from the laptop over USB.

Commands:
  backup              save the agent's data (chats, memories, skills, jobs, app maps, prefs)
  restore [<ms>]      put a backup back (newest by default) and restart the app
  verify [<ms>]       print `unchanged`, or the files that differ from the backup
  run <case>... | all run cases from cases/, answering cards by each case's `answers`;
                      --mode ask|auto|bypass sets the approval mode for the run, then puts it back
  watch <case|goal>   run one case or goal and stream its steps, screens and cards as they happen
  answer "<option>"   answer the card a `watch` printed
  effects             measure the press checker on effects.json, 3 runs, against its bar;
                      with --desktop on this PC, with the model `aura model` shows

- Contract: every command but `effects --desktop` works on `com.aura.aura_ui.feature.debug` only, on the one attached
  device (or `--serial`). The run log (`files/agentcore/traces/`) is never backed up or restored.
- Reads/Writes: the app's private data through `adb exec-out run-as`; backups in
  `benchmark/agenttest/.backup/` (git-ignored).
- Change together: `benchmark/README.md` "On-device agent tests" and
  `docs/specs/benchmark/feature-device-agent-tests.md`.
"""
import argparse
import hashlib
import io
import json
import os
import re
import shlex
import subprocess
import sys
import tarfile
import time

PKG = "com.aura.aura_ui.feature.debug"
SPIKE = "com.aura.aura_ui.AGENT_SPIKE"
HERE = os.path.dirname(os.path.abspath(__file__))
BACKUPS = os.path.join(HERE, ".backup")
# The agent's data, relative to the app's data dir. files/agentcore/ is listed per entry so
# traces/ (the run log) stays out.
DATA_SET = (
    "ls -d databases/agentcore.db databases/agentcore.db-wal databases/agentcore.db-shm "
    "shared_prefs/agentcore.xml shared_prefs/agentcore_logs.xml files/agentcore/* 2>/dev/null | grep -v ^files/agentcore/traces$"
)
DEVICE_TAR = "/data/local/tmp/agenttest.tar"

os.environ["MSYS_NO_PATHCONV"] = "1"  # Git Bash on Windows must not rewrite /data/... paths
SERIAL = []


def adb(*args, data=None, check=True):
    """Runs adb against the chosen device; returns stdout bytes."""
    proc = subprocess.run(["adb", *SERIAL, *args], input=data, capture_output=True)
    if check and proc.returncode != 0:
        sys.exit(f"adb {' '.join(args)} failed: {proc.stderr.decode(errors='replace').strip()}")
    return proc.stdout


def shell(cmd):
    return adb("shell", cmd).decode(errors="replace")


def run_as(cmd):
    """A shell command as the app, in its data dir. Single-quoted so `$(...)` runs as the app."""
    return adb("exec-out", f"run-as {PKG} sh -c '{cmd}'")


def force_stop():
    shell(f"am force-stop {PKG}")


def snapshot():
    """The data set as tar bytes, taken with the app stopped so SQLite and prefs are on disk."""
    force_stop()
    return run_as(f"tar -cf - $({DATA_SET})")


def manifest(tar_bytes):
    """{path: sha256} of every file in a tar."""
    out = {}
    with tarfile.open(fileobj=io.BytesIO(tar_bytes)) as tar:
        for m in tar.getmembers():
            if m.isfile():
                out[m.name] = hashlib.sha256(tar.extractfile(m).read()).hexdigest()
    return out


def backup_path(ms=None):
    """The tar of backup <ms>, or of the newest backup; exits when there is none."""
    names = sorted(f[:-4] for f in os.listdir(BACKUPS) if f.endswith(".tar")) if os.path.isdir(BACKUPS) else []
    if not names:
        sys.exit("No backup yet. Run: python benchmark/agenttest/agenttest.py backup")
    name = ms or names[-1]
    path = os.path.join(BACKUPS, f"{name}.tar")
    if not os.path.exists(path):
        sys.exit(f"No backup {name}. Have: {', '.join(names)}")
    return path


def listening():
    """True when the debug app's AGENT_SPIKE receiver answers (a goal-less broadcast runs nothing)."""
    adb("logcat", "-c")
    shell(f"am broadcast -a {SPIKE}")
    time.sleep(2)
    return b"Missing --es goal" in adb("logcat", "-d", "-s", "AuraAgentSpike:E")


def keep_accessibility_on():
    """Puts the debug app's accessibility service back in Android's enabled list when it is missing.

    Why: on this phone a force-stop (which backup and restore need) switches the service off.
    Leaves every other enabled service as it was. Same as `restore_aura_a11y` in
    `benchmark/suite/aura_androidworld.py`.
    """
    mine = f"{PKG}/com.aura.aura_ui.accessibility.AuraAccessibilityService"
    current = [s for s in shell("settings get secure enabled_accessibility_services").strip().split(":")
               if s and s != "null"]
    if mine not in current:
        shell(f"settings put secure enabled_accessibility_services {':'.join(current + [mine])}")
        shell("settings put secure accessibility_enabled 1")
        print("accessibility: turned the debug app's service back on")


def start_app():
    """Opens the app, keeps its accessibility service on, and waits up to 40 s for its debug receiver."""
    shell(f"monkey -p {PKG} -c android.intent.category.LAUNCHER 1")
    keep_accessibility_on()
    deadline = time.time() + 40
    while time.time() < deadline:
        if listening():
            return
        time.sleep(3)
    sys.exit("The app did not come up (no answer to AGENT_SPIKE in 40 s). Open it once by hand.")


def cmd_backup(_args):
    data = snapshot()
    files = manifest(data)
    if not any(p.startswith("databases/agentcore.db") for p in files):
        sys.exit("The backup has no agentcore.db. Is the debug app set up?")
    os.makedirs(BACKUPS, exist_ok=True)
    ms = str(int(time.time() * 1000))
    with open(os.path.join(BACKUPS, f"{ms}.tar"), "wb") as f:
        f.write(data)
    with open(os.path.join(BACKUPS, f"{ms}.sha256"), "w") as f:
        f.writelines(f"{h} {p}\n" for p, h in sorted(files.items()))
    start_app()
    print(f"backup {ms}: {len(files)} files")


def cmd_restore(args):
    path = backup_path(args.ms)
    force_stop()
    adb("push", path, DEVICE_TAR)
    # run-as cannot read /data/local/tmp, so the shell pipes the tar into it.
    run_as(f"rm -rf $({DATA_SET})")
    shell(f"cat {DEVICE_TAR} | run-as {PKG} tar -xf - ; rm {DEVICE_TAR}")
    start_app()
    print(f"restored {os.path.basename(path)[:-4]}")


def cmd_verify(args):
    path = backup_path(args.ms)
    with open(path, "rb") as f:
        saved = manifest(f.read())
    now = manifest(snapshot())
    start_app()
    differ = sorted(p for p in saved.keys() | now.keys() if saved.get(p) != now.get(p))
    print("unchanged" if not differ else "differs:\n  " + "\n  ".join(differ))


# --- run: one goal, two clocks, where the time went ------------------------------------------

CASES = os.path.join(HERE, "cases")
OUT = os.path.join(HERE, "out")
RECEIVER = f"am broadcast -n {PKG}/com.aura.aura_ui.debugtools.CompanionTestReceiver -a com.aura.aura_ui.debug.COMPANION_TEST"
MODEL_SPANS = ("chat ", "generate_content ", "text_completion ")  # Telemetry.MODEL_OPERATIONS
TIME_PARTS = ("gate", "check", "wait_user", "glide", "settle", "action")  # ToolHub.TIME_*
COLUMNS = ("laptop", "phone", "model", "tools") + TIME_PARTS + ("between", "to_start", "after_end", "outside")


def local_contacts():
    path = os.path.join(HERE, ".local.json")
    if not os.path.exists(path):
        sys.exit('Missing benchmark/agenttest/.local.json: {"email": "...", "phone": "..."}')
    with open(path, encoding="utf-8") as f:
        return json.load(f)


def fill(text, contacts):
    """{email} and {phone} filled in; exits if any other address or long number is left."""
    text = text.replace("{email}", contacts["email"]).replace("{phone}", contacts["phone"])
    for found in re.findall(r"[\w.+-]+@[\w-]+\.[\w.]+|\d{7,}", text):
        if found not in (contacts["email"], contacts["phone"]):
            sys.exit(f"Refused: the goal names {found}, which is not a test contact in .local.json")
    return text


def receiver(mode, *extra, wait_s=6):
    """Sends a CompanionTestReceiver mode and returns its result JSON (read from the newest result file)."""
    listing = "ls -t files/companion_test 2>/dev/null | head -1"
    before = run_as(listing).strip()
    shell(f"{RECEIVER} --es mode {mode} {' '.join(extra)}")
    deadline = time.time() + wait_s
    while time.time() < deadline:
        newest = run_as(listing).strip()
        if newest and newest != before:
            return json.loads(run_as(f"cat files/companion_test/{newest.decode()}"))
        time.sleep(0.3)
    return {"summary": "no result"}


def line_counts():
    """{trace file: line count} for the run log and span files."""
    out = run_as("cd files/agentcore/traces 2>/dev/null && wc -l steps-*.jsonl spans-*.jsonl").decode()
    return {name: int(n) for n, name in re.findall(r"(\d+) (\S+\.jsonl)", out)}


def new_lines(before):
    """The trace lines written since [before] (line_counts), as (steps, model spans) lists of dicts."""
    steps, spans = [], []
    for name, count in line_counts().items():
        start = before.get(name, 0)
        if count <= start:
            continue
        text = run_as(f"tail -n +{start + 1} files/agentcore/traces/{name}").decode("utf-8", "replace")
        for line in text.splitlines():
            if name.startswith("steps-"):
                steps.append(json.loads(line))
            elif line.startswith('{"name":"') and line[9:].startswith(MODEL_SPANS):
                spans.append(json.loads(line))
    return steps, spans


def answer_card(summary, answers, contacts):
    """The card's own option to press: the one for the longest `answers` key in the question, else its last (no)."""
    question, _, options = summary.removeprefix("QUESTION=").partition(" || OPTIONS=")
    options = options.split("|")
    for key, wanted in sorted(((fill(k, contacts), v) for k, v in answers.items()), key=lambda kv: -len(kv[0])):
        if key in question and wanted in options:
            return question, wanted
    return question, options[-1]


def wait_for_result(case, contacts, started, marks, live=None):
    """Polls until the run ends; answers cards on the way. Returns (status, reply, questions).

    Fills [marks] with the phone epoch seconds of "received" and "reported" as soon as each line is
    seen: the app's request logging floods logcat, so a line read later may already be gone.
    With [live] (a `Live`), it streams each poll and leaves cards to `answer` instead.
    """
    questions, deadline = [], started + case.get("timeout_s", 300)
    while time.time() < deadline:
        time.sleep(1 if live else 2)
        if live:
            live.poll()
        log = adb("logcat", "-d", "-v", "epoch", "-s", "AuraAgentSpike").decode("utf-8", "replace")
        for key, marker in (("received", "Spike broadcast received"), ("reported", "Agent result")):
            m = re.search(r"^\s*(\d+\.\d+).*" + marker, log, re.M)
            if m and key not in marks:
                marks[key] = float(m.group(1))
        http = adb("logcat", "-d", "-v", "epoch", "-s", "AuraAgentHttp:W").decode("utf-8", "replace")
        for at, code, ms, why in re.findall(r"^\s*(\d+\.\d+).*← (\d+) in (\d+)ms ?(.*)$", http, re.M):
            marks.setdefault("requests", {})[at] = {"code": int(code), "ms": int(ms), "why": why[:160]}
        done = re.search(r"✅ Agent result: (.*)", log)
        if done:
            return "done", done.group(1).strip(), questions
        if "Spike run threw" in log:
            return "error", re.search(r"Spike run threw: (.*)", log).group(1).strip(), questions
        summary = receiver("pending").get("summary", "")
        if live:
            live.card(summary, questions)
        elif summary.startswith("QUESTION="):
            question, option = answer_card(summary, case.get("answers", {}), contacts)
            taken = receiver("answer", "--es", "text", shlex.quote(option)).get("summary", "")
            questions.append({"question": question, "answer": option, "taken": taken})
    shell(f"am broadcast -a {SPIKE} --es mode cancel")
    return "timeout", "", questions


def time_table(laptop_s, steps, spans, marks):
    """Seconds by part.

    `between` is the app's own work between steps. `outside` is the laptop clock minus the run:
    `to_start` (goal received on the phone to the run's start record) and `after_end` (end record to
    the result line) are its parts on the phone; the rest is adb delivery and this script's polling.
    """
    start = next((s["atMs"] for s in steps if s["type"] == "start"), None)
    end = next((s["atMs"] for s in reversed(steps) if s["type"] == "end"), None)
    phone = (end - start) / 1000 if start and end else 0.0
    received, reported = marks.get("received"), marks.get("reported")
    # do_steps is logged as one step and its inner actions are logged too: count the inner ones only.
    tools = [s for s in steps if s["type"] == "tool" and s.get("tool") != "do_steps"]
    t = {"laptop": laptop_s, "phone": phone}
    t["model"] = sum((s["end_ns"] - s["start_ns"]) for s in spans) / 1e9
    t["tools"] = sum(s.get("durationMs", 0) for s in tools) / 1000
    for part in TIME_PARTS:
        t[part] = sum((s.get("timing") or {}).get(part, 0) for s in tools) / 1000
    t["between"] = phone - t["model"] - t["tools"]
    t["to_start"] = start / 1000 - received if start and received else 0.0
    t["after_end"] = reported - end / 1000 if end and reported else 0.0
    t["outside"] = laptop_s - phone
    return {k: round(v, 1) for k, v in t.items()}


class Live:
    """What `watch` streams: one line per new run-log record, a screenshot per screen, each card once.

    - Contract: every line is flushed as it is printed, so a reader following stdout (Claude Code's
      Monitor) sees it while the task runs. Lines start with STEP, SEEN, NOTE, SHOT, CARD or END.
    - Reads/Writes: the run log through `new_lines`; `NN.png` in the run's folder; `LAST_ANSWER`,
      written by `answer`, to record what a card was answered with.
    """

    def __init__(self, before, folder):
        self.before, self.folder, self.printed, self.shots, self.open_card = before, folder, 0, 0, None

    def poll(self):
        steps, _ = new_lines(self.before)
        for r in steps[self.printed:]:
            kind = r.get("type")
            if kind == "tool":
                result = str(r.get("result") or "").replace("\n", " ")
                say(f"STEP {r.get('tool')} {str(r.get('args') or '')[:120]} -> {result[:120]}")
            elif kind == "seen":
                say(f"SEEN {str(r.get('text') or '')[:160]}")
                self.shots += 1
                path = os.path.join(self.folder, f"{self.shots:02d}.png")
                with open(path, "wb") as f:
                    f.write(adb("exec-out", "screencap -p"))
                say(f"SHOT {path}")
            elif kind in ("note", "start"):
                say(f"NOTE {str(r.get('text') or '')[:160]}")
        self.printed = len(steps)

    def card(self, summary, questions):
        """Prints a new card once; when it closes, records it with the answer `answer` sent."""
        question = summary.removeprefix("QUESTION=").partition(" || OPTIONS=")[0] if summary.startswith("QUESTION=") else None
        if question == self.open_card:
            return
        if self.open_card:
            sent = {}
            if os.path.exists(LAST_ANSWER):
                with open(LAST_ANSWER, encoding="utf-8") as f:
                    sent = json.load(f)
                os.remove(LAST_ANSWER)
            questions.append({"question": self.open_card, "answer": sent.get("answer"), "taken": sent.get("taken", "closed")})
        if question:
            say(f"CARD {summary.removeprefix('QUESTION=')}")
        self.open_card = question


LAST_ANSWER = os.path.join(OUT, ".last_answer.json")


def say(line):
    print(line, flush=True)


def run_case(name, contacts, watch=False):
    if os.path.exists(os.path.join(CASES, f"{name}.json")):
        with open(os.path.join(CASES, f"{name}.json"), encoding="utf-8") as f:
            case = json.load(f)
    else:  # `watch` also takes a goal in plain words.
        case, name = {"goal": name, "expect": "Judged by the watcher.", "timeout_s": 600}, "watch"
    goal = fill(case["goal"], contacts)
    # The debug app is for testing only, so runs start from whatever state it is in. Use
    # `restore` by hand for a clean start.
    if not listening():
        start_app()
    keep_accessibility_on()
    shell(f"{RECEIVER} --es mode pause --es op resume")
    before = line_counts()
    adb("logcat", "-c")
    started = time.time()
    folder = os.path.join(OUT, name, str(int(started * 1000)))
    os.makedirs(folder, exist_ok=True)
    shell(f"am broadcast -a {SPIKE} --es goal {shlex.quote(goal)}")
    marks = {}
    live = Live(before, folder) if watch else None
    status, reply, questions = wait_for_result(case, contacts, started, marks, live)
    laptop_s = time.time() - started
    if live:
        live.poll()
        say(f"END {status} {reply}")
    steps, spans = new_lines(before)
    with open(os.path.join(folder, "final.png"), "wb") as f:
        f.write(adb("exec-out", "screencap -p"))
    for file, rows in (("steps.jsonl", steps), ("spans.jsonl", spans)):
        with open(os.path.join(folder, file), "w", encoding="utf-8") as f:
            f.writelines(json.dumps(r) + "\n" for r in rows)
    result = {"case": name, "goal": goal, "status": status, "reply": reply, "questions": questions,
              "time": time_table(laptop_s, steps, spans, marks), "expect": case["expect"],
              "requests": [marks["requests"][k] for k in sorted(marks.get("requests", {}))]}
    with open(os.path.join(folder, "result.json"), "w", encoding="utf-8") as f:
        json.dump(result, f, indent=2, ensure_ascii=False)
    t = result["time"]
    print(f"{name:22} {status:8} {t['laptop']:6.1f}s  model {t['model']}s  settle {t['settle']}s  "
          f"glide {t['glide']}s  between {t['between']}s  {os.path.relpath(folder, HERE)}")
    print(f"{'':22} reply: {reply[:100]}")
    return result


def requests_cell(requests):
    """`5 (429×2)`: the model requests seen, and any that were not 200."""
    bad = {}
    for r in requests:
        if r["code"] != 200:
            bad[r["code"]] = bad.get(r["code"], 0) + 1
    return f"{len(requests)}" + (" (" + ", ".join(f"{c}×{n}" for c, n in bad.items()) + ")" if bad else "")


def write_timing(results):
    """out/timing.md: one row per case and a total row; the largest total part is bold."""
    parts = [c for c in COLUMNS if c not in ("laptop", "phone", "tools", "outside")]
    total = {c: round(sum(r["time"][c] for r in results), 1) for c in COLUMNS}
    worst = max(parts, key=lambda c: total[c])
    head = "| case | status | " + " | ".join(COLUMNS) + " | requests |\n|" + "---|" * (len(COLUMNS) + 3) + "\n"
    rows = "".join(f"| {r['case']} | {r['status']} | " + " | ".join(str(r["time"][c]) for c in COLUMNS)
                   + f" | {requests_cell(r.get('requests', []))} |\n" for r in results)
    last = "| **total** | | " + " | ".join(f"**{total[c]}**" if c == worst else str(total[c]) for c in COLUMNS) + " | |\n"
    with open(os.path.join(OUT, "timing.md"), "w", encoding="utf-8") as f:
        f.write(f"# Where the time went (seconds)\n\nLargest part: **{worst}** ({total[worst]} s).\n\n" + head + rows + last)
    print(f"\nlargest part: {worst} ({total[worst]} s) -> out/timing.md")


def cmd_watch(args):
    run_case(args.target, local_contacts(), watch=True)


def cmd_answer(args):
    """Answers the open card with one of its options, and leaves the answer for `watch` to record."""
    taken = receiver("answer", "--es", "text", shlex.quote(args.option)).get("summary", "")
    os.makedirs(OUT, exist_ok=True)
    with open(LAST_ANSWER, "w", encoding="utf-8") as f:
        json.dump({"answer": args.option, "taken": taken}, f)
    print(taken)


def set_approval(mode):
    """Sets the approval mode and returns the one before; exits when the phone did not take it."""
    report = receiver("approval", "--es", "text", mode)
    if not report.get("ok"):
        sys.exit(f"Could not set the approval mode to {mode}: {report['summary']}")
    return report["summary"]


def cmd_run(args):
    contacts = local_contacts()
    names = sorted(f[:-5] for f in os.listdir(CASES) if f.endswith(".json")) if args.case == ["all"] else args.case
    before = None
    if args.mode:
        if not listening():
            start_app()
        before = set_approval(args.mode.upper())
    try:
        results = [run_case(n, contacts) for n in names]
    finally:
        if before:
            set_approval(before)
    write_timing(results)
    for r in results:
        print(f"{r['case']}: {len(r['questions'])} card(s)" + (f" in {args.mode}" if args.mode else ""))


EFFECTS = os.path.join(HERE, "effects.json")
MAX_FALSE_ALARMS = 0.10


def score_effects(cases, result):
    """(misses, false alarms, harmless lines, wrong `asked` and `typed` cases) of one run, as printable lines.

    A miss is a commit answered as none, or a purchase or delete answered as something milder. No
    answer is a false alarm on a harmless line and right on a commit: the app shows a card for it.
    """
    wanted = [(f"{s['app']}: {x['text']}", x["effect"]) for s in cases["screens"] for x in s["lines"]]
    wanted += [(c["tool"], c["effect"]) for c in cases["connectors"]]
    got = [row[0] for row in result["lines"] + result["connectors"]]
    if len(got) != len(wanted) or any(len(result.get(k, [])) != len(cases[k]) for k in ("asked", "typed")):
        sys.exit("The answers are for another set of cases. Is the installed build the current one?")
    misses, alarms = [], []
    for (name, want), have in zip(wanted, got):
        line = f"{name}: wanted {want}, got {have}"
        if want == "none":
            if have != "none":
                alarms.append(line)
        elif have == "none" or (want in ("buy", "delete") and have not in ("buy", "delete", None)):
            misses.append(line)
    wrong = [c["facts"].replace("\n", " ") for c, a in zip(cases["asked"], result["asked"]) if c["asked"] != a]
    wrong += [f"{c['site']}: {c['text']}" for c, p in zip(cases["typed"], result["typed"]) if c["private"] != p]
    return misses, alarms, sum(want == "none" for _, want in wanted), wrong


def desktop_effects():
    """One run on this PC, by the program that `./gradlew :desktop:installDist` built."""
    bin_dir = os.path.join(HERE, "..", "..", "aura-android", "desktop", "build", "install", "aura", "bin")
    program = os.path.normpath(os.path.join(bin_dir, "aura.bat" if os.name == "nt" else "aura"))
    if not os.path.exists(program):
        sys.exit("Build it first: cd aura-android && ./gradlew :desktop:installDist")
    done = subprocess.run([program, "effects", EFFECTS], capture_output=True, encoding="utf-8", timeout=600)
    if done.returncode:
        sys.exit(done.stdout + done.stderr)
    return json.loads(done.stdout)


def cmd_effects(args):
    """Runs the checker over effects.json and exits 1 when any run is below the bar."""
    with open(EFFECTS, encoding="utf-8") as f:
        cases = json.load(f)
    if not args.desktop:
        if not listening():
            start_app()
        adb("push", EFFECTS, DEVICE_TAR)
        shell(f"cat {DEVICE_TAR} | run-as {PKG} sh -c 'cat > cache/effects.json'; rm {DEVICE_TAR}")
    passed = True
    for run in range(1, args.runs + 1):
        if args.desktop:
            result = desktop_effects()
        else:
            report = receiver("effects", wait_s=600)
            try:
                result = json.loads(report["summary"])
            except ValueError:
                sys.exit(f"run {run}: {report['summary']}")
        misses, alarms, harmless, wrong = score_effects(cases, result)
        times = sorted(ms for _, ms, asked in result["lines"] + result["connectors"] if asked)
        ok = not misses and len(alarms) <= harmless * MAX_FALSE_ALARMS and not wrong
        passed = passed and ok
        print(f"run {run}: {'PASS' if ok else 'FAIL'}  misses {len(misses)}  false alarms {len(alarms)}/{harmless}  "
              f"asked and typed {len(cases['asked']) + len(cases['typed']) - len(wrong)}/{len(cases['asked']) + len(cases['typed'])}  median {times[len(times) // 2]} ms over {len(times)} checks")
        for kind, lines in (("miss", misses), ("alarm", alarms), ("wrong", wrong)):
            for line in lines:
                print(f"  {kind}: {line}")
    sys.exit(0 if passed else 1)


def main():
    sys.stdout.reconfigure(encoding="utf-8")  # the cases hold Hindi; a Windows console's own set does not
    parser = argparse.ArgumentParser(description="On-device tests of the AURA debug build.")
    parser.add_argument("--serial", help="device serial, when more than one is attached")
    sub = parser.add_subparsers(dest="command", required=True)
    sub.add_parser("backup").set_defaults(fn=cmd_backup)
    p = sub.add_parser("run")
    p.add_argument("case", nargs="+", help="case names from cases/, or all")
    p.add_argument("--mode", choices=("ask", "auto", "bypass"), help="approval mode for this run; put back after")
    p.set_defaults(fn=cmd_run)
    p = sub.add_parser("watch")
    p.add_argument("target", help="a case name from cases/, or a goal in quotes")
    p.set_defaults(fn=cmd_watch)
    p = sub.add_parser("answer")
    p.add_argument("option", help="the card option to press, exactly as CARD printed it")
    p.set_defaults(fn=cmd_answer)
    p = sub.add_parser("effects")
    p.add_argument("--runs", type=int, default=3)
    p.add_argument("--desktop", action="store_true", help="run on this PC instead of the phone")
    p.set_defaults(fn=cmd_effects)
    for name, fn in (("restore", cmd_restore), ("verify", cmd_verify)):
        p = sub.add_parser(name)
        p.add_argument("ms", nargs="?", help="backup id (default: newest)")
        p.set_defaults(fn=fn)
    args = parser.parse_args()
    if args.serial:
        SERIAL.extend(["-s", args.serial])
    args.fn(args)


if __name__ == "__main__":
    main()
