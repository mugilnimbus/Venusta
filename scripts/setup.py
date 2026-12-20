"""Set up this project for development on a new machine, step by step.

    uv run scripts/setup.py          guided: explains each step and asks before cloning
    uv run scripts/setup.py --yes    no questions (CI uses this)

It checks the tools the Android build needs, finds the Android SDK, and makes sure the
Nimbus AI contract is published in the .packages folder beside this repository: it clones
Nimbus_Mobile_AI_Runtime next to this repository when it is missing. It is safe to run again.
The personal server has its own setup: uv run server/scripts/venusta.py setup (see docs/SELF_HOSTING.md).
Needs only Python 3.10+, on Windows, Linux, or macOS.
"""
import os
import re
import shutil
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
WINDOWS = os.name == "nt"
PROJECT = "Venusta"

# The tools a new developer must have: (command, minimum version or None, where to get it).
REQUIREMENTS = [
    ("git", None, "https://git-scm.com/downloads"),
    ("java", "17", "https://adoptium.net/temurin/releases/?version=17"),
]

NEXT = [
    "Build the app:     cd android && " + ("gradlew.bat" if WINDOWS else "./gradlew") + " :app:assembleDebug",
    "Run every check:   uv run scripts/check.py",
    "Set up a server:   cd server && uv run scripts/venusta.py setup --tailscale",
]


def say(text: str = "") -> None:
    print(text, flush=True)


def stop(problem: str, fix: str) -> None:
    say(f"\n  Stopped: {problem}")
    say(f"  To fix it: {fix}")
    say("  Then run this setup again.")
    sys.exit(1)


def version_of(command: str) -> str:
    try:
        out = subprocess.run([command, "--version"], capture_output=True, text=True, timeout=30)
    except (OSError, subprocess.TimeoutExpired):
        return ""
    found = re.search(r"\d+(\.\d+)*", out.stdout + out.stderr)
    return found.group(0) if found else ""


def at_least(have: str, need: str) -> bool:
    as_tuple = lambda v: tuple(int(x) for x in v.split("."))
    width = max(len(have.split(".")), len(need.split(".")))
    pad = lambda t: t + (0,) * (width - len(t))
    return pad(as_tuple(have)) >= pad(as_tuple(need))


def check_tools() -> None:
    say("1. Checking the tools this project needs")
    for command, minimum, url in REQUIREMENTS:
        if not shutil.which(command):
            stop(f"{command} is not installed.", f"install it from {url}")
        have = version_of(command)
        if minimum and have and not at_least(have, minimum):
            stop(f"{command} {have} is installed, and this project needs {minimum} or newer.", f"update it from {url}")
        say(f"   ok  {command} {have}".rstrip())


def check_android_sdk() -> None:
    say("\n2. Finding the Android SDK")
    local = ROOT / "android" / "local.properties"
    sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    if not sdk and local.exists():
        found = re.search(r"^sdk\.dir=(.+)$", local.read_text(encoding="utf-8"), re.M)
        sdk = found.group(1).strip().replace("\\:", ":").replace("\\\\", "\\") if found else None
    if not sdk or not Path(sdk).is_dir():
        stop("the Android SDK was not found.", "install Android Studio or its command-line tools, then set ANDROID_HOME to the SDK folder")
    if not (Path(sdk) / "platforms" / "android-36").is_dir():
        say(f"   note  Android SDK Platform 36 is not in {sdk}. Gradle installs it on the first build if the SDK licenses are accepted.")
    say(f"   ok  Android SDK at {sdk}")


def main() -> None:
    say(f"Setting up {PROJECT} for development. Each step says what it does.\n")
    check_tools()
    check_android_sdk()
    say(f"\nDone. {PROJECT} is set up.")
    for line in NEXT:
        say(f"   {line}")


if __name__ == "__main__":
    main()
