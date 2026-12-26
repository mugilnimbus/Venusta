#!/usr/bin/env python3
# /// script
# requires-python = ">=3.10"
# ///
"""Run a Venusta dev server beside the live one, from the code in this folder.

    uv run scripts/dev_server.py start            build and start it, and let the connected phone reach it
    uv run scripts/dev_server.py start --no-ai    without the model and speech engines
    uv run scripts/dev_server.py invite           print a new registration code
    uv run scripts/dev_server.py stop             stop it; its data stays
    uv run scripts/dev_server.py reset            delete its containers and all its data

It has its own containers (venusta-dev), port, database, secrets and settings in var/dev-server. It shares only the
model files with the live server, and only reads them. Venusta Dev signs in at http://127.0.0.1:18080.

The graphics cards may hold only one server's model. While the dev server answers, the live server's AI can then not
load, until the dev model is idle for the time set on its dashboard. Stop the dev server when the tests are done.
"""
import argparse
import importlib.util
import os
import shutil
import subprocess
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SERVER = ROOT / "server"
HOME = ROOT / "var" / "dev-server"
PROJECT = "venusta-dev"
PORT = 18080
# The live server, the dev server and the app build share this computer, so the dev server starts only with room to spare.
NEEDED_FREE_GB = 10
AI_MEMORY_LIMIT = "4g"


def copy_code() -> None:
    """The server's files as they are now, without the live server's data, models, settings and secrets."""
    keep = {"data", "models", ".secrets", ".env", ".gradle", "server"}
    HOME.mkdir(parents=True, exist_ok=True)
    for old in HOME.iterdir():
        if old.name not in keep:
            shutil.rmtree(old) if old.is_dir() else old.unlink()
    listed = subprocess.run(["git", "ls-files", "-co", "--exclude-standard", "."], cwd=SERVER, capture_output=True, text=True, check=True)
    shutil.rmtree(HOME / "server" / "src", ignore_errors=True)
    for name in listed.stdout.splitlines():
        if (SERVER / name).is_file():
            (HOME / name).parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(SERVER / name, HOME / name)
    if not (HOME / "models").exists():
        (HOME / "models").symlink_to(SERVER / "models", target_is_directory=True)


def dev_venusta():
    """The server's own setup script, working on the dev folder and the dev containers."""
    os.environ["COMPOSE_PROJECT_NAME"] = PROJECT
    spec = importlib.util.spec_from_file_location("venusta_dev", HOME / "scripts" / "venusta.py")
    venusta = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(venusta)
    if venusta.ROOT != HOME:
        raise SystemExit("The dev server must run from its own folder.")
    return venusta


def require_free_memory() -> None:
    meminfo = Path("/proc/meminfo")
    if not meminfo.exists():
        return
    free = next(int(line.split()[1]) for line in meminfo.read_text().splitlines() if line.startswith("MemAvailable:")) / 1024 / 1024
    if free < NEEDED_FREE_GB:
        raise SystemExit(f"Only {free:.0f} GB of memory is free and the dev server needs {NEEDED_FREE_GB} GB. Close another program, or start it with --no-ai.")


def start(ai: bool) -> None:
    if ai:
        require_free_memory()
    copy_code()
    venusta = dev_venusta()
    first = not (HOME / "data").exists()
    venusta.ensure_secrets(False, False, "")
    venusta.prepare_env(None)
    for name, value in {"FINANCE_API_PORT": PORT, "PUBLIC_SERVER_URL": f"http://127.0.0.1:{PORT}", "PHONE_ACCESS": "none", "SERVER_AI": "on" if ai else "off", "INFERENCE_MEMORY_LIMIT": AI_MEMORY_LIMIT}.items():
        venusta.set_env_value(name, str(value))
    if first and (SERVER / "data" / "inference").exists():
        # The same model and context as the live server, so a test meets the same limits.
        shutil.copytree(SERVER / "data" / "inference", HOME / "data" / "inference")
    venusta.prepare_folders()
    venusta.build_server(skip_tests=True)
    venusta.compose("up", "-d", "--build", profiles=["inference"] if ai else [])
    if not venusta.wait_for_api():
        raise SystemExit("The dev server did not become ready.")
    connect_phone()
    print(f"The dev server is ready at http://127.0.0.1:{PORT}")


def connect_phone() -> None:
    """The phone reaches this computer's port at its own 127.0.0.1, so the app needs no other permission."""
    if shutil.which("adb") and subprocess.run(["adb", "reverse", f"tcp:{PORT}", f"tcp:{PORT}"], capture_output=True).returncode == 0:
        print("The connected phone can reach it at the same address.")
    else:
        print(f"No phone is connected. Connect one, then run: adb reverse tcp:{PORT} tcp:{PORT}")


def invite() -> None:
    key = (HOME / ".secrets" / "finance_admin_key").read_text().strip()
    print(dev_venusta().http_json(f"http://127.0.0.1:{PORT}/v1/admin/registration-invites", "POST", {"expiresInHours": 24, "maxUses": 5}, {"X-Admin-Key": key})["code"])


def reset() -> None:
    venusta = dev_venusta()
    venusta.compose("down", "--volumes", profiles=["inference", "tailscale"])
    # The containers own some of these files, so a container deletes them. The models link is removed, never followed.
    (HOME / "models").unlink(missing_ok=True)
    subprocess.run(["docker", "run", "--rm", "-v", f"{HOME}:/dev-server", venusta.PINNED_IMAGES["POSTGRES_BASE_IMAGE"],
                    "find", "/dev-server", "-mindepth", "1", "-delete"], check=True)
    print("The dev server and its data are gone. The live server was not touched.")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("command", choices=["start", "invite", "stop", "reset"])
    parser.add_argument("--no-ai", action="store_true", help="start without the model and speech engines")
    args = parser.parse_args()
    if args.command == "start":
        start(ai=not args.no_ai)
    elif not (HOME / "scripts" / "venusta.py").exists():
        raise SystemExit("There is no dev server yet. Run: uv run scripts/dev_server.py start")
    elif args.command == "invite":
        invite()
    elif args.command == "stop":
        dev_venusta().compose("stop", profiles=["inference"])
    else:
        reset()


if __name__ == "__main__":
    main()
