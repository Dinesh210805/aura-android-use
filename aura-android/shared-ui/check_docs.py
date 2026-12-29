"""Checks that the docs still name things that exist: every relative link, and every `Name.kt`.

Usage, from anywhere: python shared-ui/check_docs.py
Prints each missing one, then "N missing"; the exit code is 1 when there are any.
"""
import re
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
PHONE = "aura-android/app/src/main/java/com/aura/aura_ui"
DOCS = [
    "CHANGELOG.md",
    "aura-android/shared-ui/README.md",
    "aura-android/desktop/README.md",
    "aura-android/agent-core/README.md",
    f"{PHONE}/presentation/README.md",
    f"{PHONE}/agentcore/README.md",
]

LINK = re.compile(r"\]\(([^)#\s]+)[^)]*\)")
KOTLIN = re.compile(r"(?<!>)\b([A-Z]\w*\.kt)\b")


def main() -> int:
    files = subprocess.run(["git", "ls-files", "-co", "--exclude-standard"], cwd=ROOT, capture_output=True, text=True, check=True).stdout.split("\n")
    kotlin = {Path(f).name for f in files if f.endswith(".kt") and (ROOT / f).exists()}
    missing = 0
    for doc in DOCS:
        for number, line in enumerate((ROOT / doc).read_text(encoding="utf-8").split("\n"), 1):
            links = [link for link in LINK.findall(line) if "://" not in link and not ((ROOT / doc).parent / link).exists()]
            names = [name for name in KOTLIN.findall(line) if name not in kotlin]
            for what in links + names:
                print(f"{doc}:{number}: {what}")
                missing += 1
    print(f"{missing} missing")
    return 1 if missing else 0


if __name__ == "__main__":
    sys.exit(main())
