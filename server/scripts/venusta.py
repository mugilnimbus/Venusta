#!/usr/bin/env python3
# /// script
# requires-python = ">=3.10"
# ///
"""Set up and run the Venusta server on Windows or Linux.

Run from the `server` folder:

    uv run scripts/venusta.py setup                         guided setup: asks each choice, then sets everything up
    uv run scripts/venusta.py setup --host-tailscale --model e4b --no-questions
                                                            the same without questions, for scripts
    uv run scripts/venusta.py status                        containers, API, AI, address, backups
    uv run scripts/venusta.py address                       the phone server address
    uv run scripts/venusta.py dashboard                     open the owner dashboard
    uv run scripts/venusta.py add-model FILE.gguf           make a local model file selectable
    uv run scripts/venusta.py backup                        make a verified encrypted backup now
    uv run scripts/venusta.py copy-backup --to DIR          copy the latest verified backup off this computer
    uv run scripts/venusta.py restore-drill                 restore the latest backup into a throwaway database
    uv run scripts/venusta.py restore --from FILE           replace the live database with a backup, after a safety backup

Uses only the Python standard library.
"""

from __future__ import annotations

import argparse
import datetime
import getpass
import hashlib
import json
import os
import platform
import re
import secrets
import shlex
import shutil
import subprocess
import sys
import time
import urllib.error
import urllib.request
import uuid
import webbrowser
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
ENV_PATH = ROOT / ".env"
SECRETS = ROOT / ".secrets"
BACKUPS = ROOT / "data" / "backups"
WINDOWS = platform.system() == "Windows"

# Pinned images. setup writes them into .env, so a rerun after an update uses the new pins.
PINNED_IMAGES = {
    "POSTGRES_BASE_IMAGE": "alpine:3.23.3@sha256:25109184c71bdad752c8312a8623239686a9a2071e8825f20acb8f2198c3f659",
    "BACKUP_BASE_IMAGE": "alpine:3.23.3@sha256:25109184c71bdad752c8312a8623239686a9a2071e8825f20acb8f2198c3f659",
    "SERVER_BASE_IMAGE": "eclipse-temurin:17-jre-jammy@sha256:e17d77fb030dd4b642dc078d048a5fb9efcb3676ee20305d905949105a6ccd5a",
    "TAILSCALE_IMAGE": "tailscale/tailscale:stable@sha256:8c42c4574ab066384fcb72f69e086a2ff1dd3652eb6f56856cee34bcf0d2f680",
    "INFERENCE_IMAGE": "ghcr.io/ggml-org/llama.cpp:server-cuda-b10666@sha256:a2d04d1d1c2b2abe287fef9a22a3700a7fa20aec4c4ab56135e0099f38119848",
    "SPEECH_IMAGE": "ghcr.io/ggml-org/whisper.cpp:main-cuda@sha256:bc505d9b0fd7c202d97ab792dd2609749294385c13666daac505196090b715ae",
}
# Builds the server when this computer has no JDK 17.
BUILD_IMAGE = "eclipse-temurin:17-jdk-jammy@sha256:8fa8154a51eb54bcc7d2579576ed1003beeb81e1efd6b9b2e2bee92d3e42ece3"

# User IDs inside the containers that write to mounted folders (see docker-compose.yml and server/Dockerfile).
API_UID = 10001
INFERENCE_UID = 65532


class SetupError(Exception):
    """A problem the owner can fix; printed without a stack trace."""


# ---------- small helpers ----------

def say(text: str = "") -> None:
    print(text, flush=True)


def run(args: list[str], check: bool = True, capture: bool = False, env: dict | None = None) -> subprocess.CompletedProcess:
    result = subprocess.run(args, cwd=ROOT, text=True, capture_output=capture, env=env)
    if check and result.returncode != 0:
        # Docker ends errors with "Run 'docker … --help'"; the useful line is the one before it.
        lines = [line for line in (result.stderr or "").strip().splitlines() if line.strip() and not line.startswith("Run '")] if capture else []
        detail = lines[-1:]
        raise SetupError(f"Command failed: {' '.join(args[:4])} …" + (f"\n  {detail[0]}" if detail else ""))
    return result


def read_env() -> dict[str, str]:
    values: dict[str, str] = {}
    if ENV_PATH.exists():
        for line in ENV_PATH.read_text(encoding="utf-8").splitlines():
            if "=" in line and not line.lstrip().startswith("#"):
                key, value = line.split("=", 1)
                values[key.strip()] = value.strip()
    return values


def set_env_value(name: str, value: str) -> bool:
    """Sets NAME=value in .env, keeping every other line. Returns True when the file changed."""
    lines = ENV_PATH.read_text(encoding="utf-8").splitlines() if ENV_PATH.exists() else []
    replacement = f"{name}={value}"
    for index, line in enumerate(lines):
        if line.startswith(f"{name}="):
            if line == replacement:
                return False
            lines[index] = replacement
            break
    else:
        lines.append(replacement)
    ENV_PATH.write_text("\n".join(lines) + "\n", encoding="utf-8")
    return True


def use_docker_context() -> None:
    """Docker and Compose read DOCKER_CONTEXT, so every command goes to the engine chosen at setup."""
    context = read_env().get("VENUSTA_DOCKER_CONTEXT", "")
    if context:
        os.environ["DOCKER_CONTEXT"] = context


def api_port() -> int:
    return int(read_env().get("FINANCE_API_PORT", "8080") or "8080")


def api_url(path: str) -> str:
    return f"http://127.0.0.1:{api_port()}{path}"


def http_json(url: str, method: str = "GET", body: dict | None = None, headers: dict | None = None, timeout: float = 5) -> dict:
    data = json.dumps(body).encode() if body is not None else None
    request = urllib.request.Request(url, data=data, method=method, headers={"Content-Type": "application/json", **(headers or {})})
    with urllib.request.urlopen(request, timeout=timeout) as response:
        return json.loads(response.read().decode() or "{}")


def wait_for_api(seconds: int = 60) -> bool:
    for _ in range(seconds):
        try:
            if http_json(api_url("/health/ready"), timeout=2).get("status") == "ready":
                return True
        except (urllib.error.URLError, OSError, ValueError):
            pass
        time.sleep(1)
    return False


def compose(*args: str, profiles: list[str] | None = None, check: bool = True, capture: bool = False) -> subprocess.CompletedProcess:
    profile_args = [part for name in (profiles or []) for part in ("--profile", name)]
    return run(["docker", "compose", *profile_args, *args], check=check, capture=capture)


def sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        for block in iter(lambda: handle.read(1 << 20), b""):
            digest.update(block)
    return digest.hexdigest()


def verified_backups() -> list[Path]:
    """Encrypted backups whose checksum file matches and that the backup service marked verified, newest first."""
    found = []
    for path in BACKUPS.glob("venusta-*.dump.gpg"):
        checksum = Path(f"{path}.sha256")
        if Path(f"{path}.verified").exists() and checksum.exists():
            expected = checksum.read_text().split()[0].lower() if checksum.read_text().split() else ""
            if expected and sha256(path) == expected:
                found.append(path)
    return sorted(found, key=lambda p: p.stat().st_mtime, reverse=True)


# ---------- prerequisites ----------

def check_docker(need_gpu: bool) -> None:
    if not shutil.which("docker"):
        raise SetupError("Install Docker, then run setup again. Windows: Docker Desktop. Linux: Docker Engine (docs.docker.com/engine/install).")
    info = run(["docker", "info", "--format", "{{json .}}"], check=False, capture=True)
    if info.returncode != 0:
        message = info.stderr.strip()
        if "permission denied" in message.lower():
            raise SetupError(
                "Your user cannot use Docker. Add it to the docker group, then log out and back in:\n"
                "  sudo usermod -aG docker $USER"
            )
        raise SetupError("Docker is not running. Start Docker Desktop (Windows) or the docker service (Linux), then run setup again.")
    details = json.loads(info.stdout)
    if details.get("OSType") != "linux":
        raise SetupError("Switch Docker to Linux containers, then run setup again.")
    if run(["docker", "compose", "version"], check=False, capture=True).returncode != 0:
        raise SetupError("Install the Docker Compose plugin, then run setup again.")
    if need_gpu and not WINDOWS:
        runtimes = details.get("Runtimes") or {}
        cdi = " ".join(device.get("ID", "") if isinstance(device, dict) else str(device) for device in details.get("DiscoveredDevices") or [])
        if "nvidia" not in runtimes and "nvidia.com/gpu" not in cdi:
            raise SetupError(
                "This Docker engine cannot give containers the NVIDIA GPU.\n"
                "  1. Install the NVIDIA Container Toolkit:  sudo apt-get install -y nvidia-container-toolkit\n"
                "  2. Register it with Docker:              sudo nvidia-ctk runtime configure --runtime=docker\n"
                "  3. Restart Docker:                       sudo systemctl restart docker\n"
                "Docker Desktop and the Docker snap cannot use NVIDIA GPUs on Linux. If you have Docker Engine as well,\n"
                "rerun setup with --docker-context default."
            )


def find_jdk17() -> Path | None:
    """A local JDK 17 home, or None. The server's Gradle build needs exactly Java 17."""
    exe = "java.exe" if WINDOWS else "java"
    candidates: list[Path] = []
    for root in (ROOT / ".tooling" / "jdk", ROOT.parent / ".tooling" / "jdk"):
        if root.is_dir():
            candidates += sorted(root.glob("jdk-17*"), reverse=True)
    if os.environ.get("JAVA_HOME"):
        candidates.append(Path(os.environ["JAVA_HOME"]))
    if WINDOWS:
        for base in (Path(os.environ.get("ProgramFiles", r"C:\Program Files")) / "Eclipse Adoptium", Path(os.environ.get("ProgramFiles", r"C:\Program Files")) / "Java"):
            if base.is_dir():
                candidates += sorted(base.glob("jdk-17*"), reverse=True)
    else:
        candidates += sorted(Path("/usr/lib/jvm").glob("*17*"), reverse=True)
    for home in candidates:
        java = home / "bin" / exe
        javac = home / "bin" / ("javac.exe" if WINDOWS else "javac")
        if not (java.exists() and javac.exists()):
            continue
        version = subprocess.run([str(java), "-version"], capture_output=True, text=True).stderr
        if re.search(r'version\s+"17[."]', version):
            return home
    return None


# ---------- setup steps ----------

def write_private(path: Path, value: str) -> None:
    path.write_text(value, encoding="utf-8")
    if not WINDOWS:
        # The folder is private to you; the file itself must be readable inside the containers.
        path.chmod(0o644)


def ensure_secrets(tailscale: bool, replace_tailscale_key: bool, tailscale_key: str) -> None:
    SECRETS.mkdir(exist_ok=True)
    if not WINDOWS:
        SECRETS.chmod(0o700)
    for name in ("postgres_password", "finance_admin_key", "backup_passphrase"):
        path = SECRETS / name
        if not path.exists() or not path.read_text().strip():
            write_private(path, secrets.token_urlsafe(32))
    key_path = SECRETS / "tailscale_auth_key"
    if tailscale_key:
        write_private(key_path, tailscale_key.strip())
    elif not key_path.exists():
        write_private(key_path, "")
    if tailscale and (replace_tailscale_key or not key_path.read_text().strip()):
        key = getpass.getpass("Paste the one-time Tailscale auth key (hidden): ").strip()
        if not key:
            raise SetupError("A Tailscale auth key is required for phone access.")
        write_private(key_path, key)


def prepare_env(docker_context: str | None) -> None:
    if not ENV_PATH.exists():
        shutil.copyfile(ROOT / ".env.example", ENV_PATH)
    for name, value in PINNED_IMAGES.items():
        set_env_value(name, value)
    if docker_context is not None:
        set_env_value("VENUSTA_DOCKER_CONTEXT", docker_context)
    revision = run(["git", "rev-parse", "--short=12", "HEAD"], check=False, capture=True).stdout.strip() if shutil.which("git") else ""
    if not revision:
        revision = "working-tree"
    elif run(["git", "status", "--porcelain"], check=False, capture=True).stdout.strip():
        revision += "-dirty"
    version = re.search(r'^version = "([^"]+)"', (ROOT / "build.gradle.kts").read_text(encoding="utf-8"), re.MULTILINE)
    set_env_value("BUILD_VERSION", version.group(1) if version else "unknown")
    set_env_value("BUILD_REVISION", revision)
    set_env_value("BUILD_TIME", datetime.datetime.now(datetime.timezone.utc).isoformat(timespec="seconds"))


def prepare_folders() -> None:
    folders = [BACKUPS, ROOT / "models", ROOT / "data" / "inference", ROOT / "data" / "model-cache"]
    for folder in folders:
        folder.mkdir(parents=True, exist_ok=True)
    if WINDOWS:
        return
    # On Linux the containers see real file owners. The API writes the model settings, the engine
    # writes its cache, and the backup service (root without the capability to bypass file
    # permissions) writes backups, so each owns its folder. A short root container sets this without sudo.
    owners = {ROOT / "data" / "inference": API_UID, ROOT / "data" / "model-cache": INFERENCE_UID, BACKUPS: 0}
    for folder, uid in owners.items():
        if folder.stat().st_uid != uid:
            run(["docker", "run", "--rm", "-v", f"{folder}:/folder", PINNED_IMAGES["POSTGRES_BASE_IMAGE"],
                 "chown", f"{uid}:{uid}", "/folder"])


def build_server(skip_tests: bool, test_database: tuple[str, str] | None = None) -> None:
    """Build the server jar. [test_database] is a throwaway PostgreSQL for the tests: its container and its local address."""
    tasks = [":server:buildFatJar"] if skip_tests else [":server:test", ":server:buildFatJar"]
    jdk = find_jdk17()
    if jdk:
        say(f"Building the server with the JDK 17 at {jdk} …")
        env = {**os.environ, **({"VENUSTA_TEST_DATABASE": test_database[1]} if test_database else {}), "JAVA_HOME": str(jdk), "PATH": str(jdk / "bin") + os.pathsep + os.environ["PATH"]}
        gradlew = ROOT / ("gradlew.bat" if WINDOWS else "gradlew")
        run([str(gradlew), *tasks, "--dependency-verification=strict"], env=env)
        return
    say("No JDK 17 found on this computer; building the server inside a JDK 17 container …")
    gradle_home = ROOT / "data" / "gradle-home"
    gradle_home.mkdir(parents=True, exist_ok=True)
    user = [] if WINDOWS else ["--user", f"{os.getuid()}:{os.getgid()}"]
    # The sync contract test (Issue #7) reads the shared fixtures in docs/protocol, outside the server folder.
    fixtures = ["-v", f"{ROOT.parent / 'docs' / 'protocol'}:/docs/protocol:ro"] if (ROOT.parent / "docs" / "protocol").is_dir() else []
    # The build shares the network of the test database, so it reaches the database at its own port.
    database = ["--network", f"container:{test_database[0]}", "-e", "VENUSTA_TEST_DATABASE=127.0.0.1:5432"] if test_database else []
    run(["docker", "run", "--rm", *user, *database, "-v", f"{ROOT}:/work", *fixtures, "-v", f"{gradle_home}:/gradle-home",
         "-e", "GRADLE_USER_HOME=/gradle-home", "-e", "HOME=/gradle-home", "-w", "/work", BUILD_IMAGE,
         "sh", "./gradlew", *tasks, "--dependency-verification=strict", "--no-daemon"])


def tailscale_owner_login() -> str:
    """The login of the person who owns the server's Tailscale node, or "" (tagged node, or not ready)."""
    socket = ["tailscale", "--socket=/tmp/tailscaled.sock"]
    raw = compose("exec", "-T", "tailscale", *socket, "status", "--json", profiles=["tailscale"], check=False, capture=True).stdout.strip()
    try:
        status = json.loads(raw) if raw else {}
    except json.JSONDecodeError:
        return ""
    user = (status.get("User") or {}).get(str((status.get("Self") or {}).get("UserID", "")), {})
    login = str(user.get("LoginName", "")).strip()
    return "" if not login or login == "tagged-devices" else login


DEFAULT_HOST_HTTPS_PORT = 8599


def host_https_port() -> int | None:
    """The HTTPS port on this computer's own Tailscale, or None when the server uses the Tailscale container."""
    value = read_env().get("HOST_TAILSCALE_HTTPS_PORT", "").strip()
    return int(value) if value.isdigit() else None


def host_tailscale(*args: str) -> subprocess.CompletedProcess:
    if not shutil.which("tailscale"):
        raise SetupError("Tailscale is not installed on this computer. Install it from https://tailscale.com/download, sign in, then try again.")
    return run(["tailscale", *args], check=False, capture=True)


def host_tailscale_status() -> dict:
    result = host_tailscale("status", "--json")
    try:
        status = json.loads(result.stdout) if result.stdout.strip() else {}
    except json.JSONDecodeError:
        status = {}
    if status.get("BackendState") != "Running":
        raise SetupError(f"Tailscale on this computer is not connected (state: {status.get('BackendState', 'unknown')}). Sign in to Tailscale, then try again.")
    return status


def host_owner_login(status: dict) -> str:
    user = (status.get("User") or {}).get(str((status.get("Self") or {}).get("UserID", "")), {})
    login = str(user.get("LoginName", "")).strip()
    return "" if not login or login == "tagged-devices" else login


def host_serve(port: int) -> None:
    """Publish the API on this computer's Tailscale, private to the tailnet. Other serve entries stay as they are."""
    result = host_tailscale("serve", "--bg", f"--https={port}", f"http://127.0.0.1:{api_port()}")
    if result.returncode != 0:
        detail = (result.stderr or result.stdout).strip()
        if "denied" in detail.lower():
            raise SetupError("Tailscale refused the change. Run once: sudo tailscale set --operator=$USER, then run setup again.")
        raise SetupError(f"tailscale serve failed: {detail}")


def host_server_address(port: int) -> str:
    """The phone address on this computer's Tailscale; raises SetupError with the reason when not ready."""
    dns_name = str((host_tailscale_status().get("Self") or {}).get("DNSName", "")).strip().rstrip(".")
    if not dns_name:
        raise SetupError("Tailscale reported no MagicDNS name. Turn on MagicDNS and HTTPS certificates in the Tailscale admin console.")
    raw = host_tailscale("serve", "status", "--json").stdout.strip()
    serve = json.loads(raw) if raw else {}
    handler = ((serve.get("Web") or {}).get(f"{dns_name}:{port}") or {}).get("Handlers", {}).get("/", {})
    if handler.get("Proxy", "").rstrip("/") != f"http://127.0.0.1:{api_port()}":
        raise SetupError(f"Port {port} on Tailscale does not point to the Venusta API. Run: uv run scripts/venusta.py setup --host-tailscale")
    return f"https://{dns_name}" if port == 443 else f"https://{dns_name}:{port}"


def server_address() -> str:
    """The phone address; raises SetupError with the reason when not ready."""
    port = host_https_port()
    if port is not None:
        return host_server_address(port)
    running = compose("ps", "--status", "running", "-q", "tailscale", profiles=["tailscale"], check=False, capture=True).stdout.strip()
    if not running:
        raise SetupError("The Tailscale server is not running. Run: uv run scripts/venusta.py setup --tailscale")
    # The sidecar's filesystem is read-only, so address its userspace socket directly.
    socket = ["tailscale", "--socket=/tmp/tailscaled.sock"]
    raw = compose("exec", "-T", "tailscale", *socket, "status", "--json", profiles=["tailscale"], check=False, capture=True).stdout.strip()
    if not raw:
        raise SetupError("Tailscale is starting or not signed in yet. Wait a few seconds and try again.")
    status = json.loads(raw)
    if status.get("BackendState") != "Running":
        raise SetupError(f"Tailscale is not ready (state: {status.get('BackendState')}). Check the auth key and the container logs.")
    dns_name = str((status.get("Self") or {}).get("DNSName", "")).strip().rstrip(".")
    if not dns_name:
        raise SetupError("Tailscale reported no MagicDNS name. Turn on MagicDNS and HTTPS certificates in the Tailscale admin console.")
    serve = compose("exec", "-T", "tailscale", *socket, "serve", "status", "--json", profiles=["tailscale"], check=False, capture=True).stdout.strip()
    if not serve or not json.loads(serve):
        raise SetupError("Tailscale is connected, but HTTPS is not ready. Turn on HTTPS certificates at "
                         "https://login.tailscale.com/admin/dns, then run setup --tailscale again.")
    return f"https://{dns_name}"


# ---------- guided choices ----------

# Models setup can download. The server reads the same file to list them in the dashboard.
# A pinned revision and SHA-256 make each file the one that was tested.
SERVER_MODELS = {model["key"]: model for model in json.loads(
    (ROOT / "server" / "src" / "main" / "resources" / "model-catalog.json").read_text(encoding="utf-8"))}
# Speech to text for the assistant's microphone. Setup downloads it with server AI; it needs about 1.5 GB of GPU memory.
SPEECH_MODEL = {
    "title": "Whisper large-v3-turbo (speech)",
    "repo": "ggerganov/whisper.cpp",
    "revision": "5359861c739e955e79d9a303bcbc70fb988958b1",
    "file": "ggml-large-v3-turbo-q8_0.bin",
    "size": 874_188_075,
    "sha256": "317eb69c11673c9de1e1f0d459b253999804ec71ac4c23c17ecf5fbe24e259a1",
}
# GPU memory for the context and working buffers, on top of the model file.
MODEL_OVERHEAD_BYTES = 1_500_000_000
ACCESS_CHOICES = ("host", "container", "none")
DEFAULT_IDLE_MINUTES = 2
# Reply limits: thinking needs room for its reasoning before the JSON reply.
# The answer limit stays the same; thinking has its own budget on top of it.
ANSWER_TOKENS = 384
THINKING_TOKENS = 2_048


class SetupPlan:
    def __init__(self) -> None:
        self.access = "none"           # host | container | none
        self.inference = False
        self.model_file = ""           # a file in models/ after acquisition
        self.model_source = ""         # catalog key, models/ file name, or a path
        self.thinking = True
        self.gpu = ""                  # "all" (split evenly), a GPU index, or "" to keep the current choice
        self.idle_minutes = DEFAULT_IDLE_MINUTES
        self.backup_days = 30
        self.keep_ai_settings = False  # True: keep thinking, idle time and GPU as the dashboard has them


def gib(size: int) -> str:
    return f"{size / 1_000_000_000:.1f} GB"


def ask(question: str) -> str:
    try:
        return input(question)
    except EOFError:
        raise SetupError("Setup needs answers. Run it in a terminal, or give the choices as options (see setup --help).") from None


def choose(title: str, options: list[tuple[str, str]], default: int = 0) -> int:
    """Shows numbered options with a one-line description each; returns the chosen index."""
    say("")
    say(title)
    for index, (label, description) in enumerate(options):
        mark = " (recommended)" if index == default else ""
        say(f"  {index + 1}. {label}{mark}")
        if description:
            say(f"     {description}")
    while True:
        answer = ask(f"Choose 1-{len(options)} [{default + 1}]: ").strip()
        if not answer:
            return default
        if answer.isdigit() and 1 <= int(answer) <= len(options):
            return int(answer) - 1
        say(f"Type a number from 1 to {len(options)}.")


def gpus() -> list[tuple[str, int, int]]:
    """(name, total bytes, free bytes) for each NVIDIA GPU this computer reports, or []."""
    if not shutil.which("nvidia-smi"):
        return []
    result = run(["nvidia-smi", "--query-gpu=name,memory.total,memory.free", "--format=csv,noheader,nounits"], check=False, capture=True)
    found = []
    for line in result.stdout.splitlines() if result.returncode == 0 else []:
        parts = [part.strip() for part in line.split(",")]
        if len(parts) == 3 and parts[1].isdigit() and parts[2].isdigit():
            found.append((parts[0], int(parts[1]) * 1_048_576, int(parts[2]) * 1_048_576))
    return found


def local_models() -> list[Path]:
    folder = ROOT / "models"
    return sorted(folder.glob("*.gguf")) if folder.is_dir() else []


def model_id(file_name: str) -> str:
    """The engine's model name for a file in models/; matches InferenceAdminService.sanitizeModelId."""
    stem = file_name[: file_name.rfind(".")] if "." in file_name else file_name
    value = re.sub(r"[^a-z0-9._-]+", "-", stem.lower()).strip("-")[:128]
    return value or "local-model"


def host_tailscale_state() -> str:
    """A short description of this computer's Tailscale, for the access question."""
    if not shutil.which("tailscale"):
        return "not installed on this computer"
    try:
        status = host_tailscale_status()
        return f"installed and connected as {(status.get('Self') or {}).get('DNSName', '').rstrip('.') or 'this computer'}"
    except SetupError:
        return "installed, but not connected"


def ask_access(plan: SetupPlan) -> None:
    options = [
        ("This computer's Tailscale",
         f"Tailscale on this computer publishes the server privately to your devices. Now: {host_tailscale_state()}."),
        ("Tailscale container",
         "Nothing is installed on this computer. A container joins your Tailscale network with a one-time auth key."),
        ("No phone access now",
         "The server is reachable only on this computer. Run setup again later to add phone access."),
    ]
    plan.access = ACCESS_CHOICES[choose("How should your phone reach the server?", options, 0)]


def ask_inference(plan: SetupPlan) -> None:
    found = gpus()
    if not found:
        say("")
        say("Server AI needs an NVIDIA GPU. None was found, so the server runs without AI.")
        plan.inference = False
        return
    listed = "; ".join(f"{name}, {gib(total)}" for name, total, _ in found)
    options = [
        ("Yes", f"Run a private AI model on this computer's GPU ({listed})."),
        ("No", "The phone can still use the AI model on the phone."),
    ]
    plan.inference = choose("Run the assistant's AI on this server?", options, 0) == 0


def ask_gpu(plan: SetupPlan) -> None:
    found = gpus()
    if len(found) < 2:
        plan.gpu = "all"
        return
    total = sum(memory for _, memory, _ in found)
    options = [(f"Split across all {len(found)} GPUs evenly", f"Together {gib(total)}: room for the largest model.")]
    options += [(f"Only GPU {index}: {name}", f"{gib(memory)}. The other GPUs stay free for other work.")
                for index, (name, memory, _) in enumerate(found)]
    choice = choose("Which GPU should the server model use?", options, 0)
    plan.gpu = "all" if choice == 0 else str(choice - 1)


def chosen_gpu_memory(plan: SetupPlan) -> int:
    found = gpus()
    if plan.gpu.isdigit() and int(plan.gpu) < len(found):
        return found[int(plan.gpu)][1]
    return sum(memory for _, memory, _ in found)


def ask_model(plan: SetupPlan) -> None:
    # A model fits when the memory of the chosen GPUs is enough.
    total_gpu = chosen_gpu_memory(plan)
    present = {path.name: path for path in local_models()}
    options: list[tuple[str, str]] = []
    sources: list[str] = []
    fits: list[bool] = []
    for name, path in present.items():
        need = path.stat().st_size + MODEL_OVERHEAD_BYTES
        fit = "" if total_gpu == 0 or need <= total_gpu else f" The chosen GPU memory is {gib(total_gpu)}, so it does not fit."
        options.append((f"Use {name}", f"Already on this computer, {gib(path.stat().st_size)}.{fit}"))
        sources.append(name)
        fits.append(not fit)
    for key, model in SERVER_MODELS.items():
        if model["file"] in present:
            continue
        need = model["size"] + MODEL_OVERHEAD_BYTES
        fit = "" if total_gpu == 0 or need <= total_gpu else f" The chosen GPU memory is {gib(total_gpu)}, so it does not fit."
        note = model["note"][0].upper() + model["note"][1:]
        options.append((f"Download {model['title']}", f"{note}. {gib(model['size'])} download; needs about {gib(need)} of GPU memory.{fit}"))
        sources.append(key)
        fits.append(not fit)
    options.append(("Use another model file on this computer", "Type the path of a .gguf file."))
    sources.append("path")
    say("")
    say("Only GGUF model files work (file names that end in .gguf).")
    index = choose("Which model should the server use?", options, fits.index(True) if True in fits else 0)
    if sources[index] != "path":
        plan.model_source = sources[index]
        return
    while True:
        path = Path(ask("Path of the .gguf file: ").strip().strip('"')).expanduser()
        if path.is_file() and path.suffix.lower() == ".gguf":
            plan.model_source = str(path.resolve())
            return
        say("That is not a .gguf file. Only GGUF model files work.")


def ask_thinking(plan: SetupPlan) -> None:
    options = [
        ("On", "The model reasons before it answers: more correct answers and corrections, but slower."),
        ("Off", "Faster answers. Good for adding entries and simple questions."),
    ]
    plan.thinking = choose("Should the server model think before it answers?", options, 0) == 0


def ask_idle(plan: SetupPlan) -> None:
    options = [
        ("After 2 minutes", "Frees the GPU memory soon. The first message after a pause waits while the model loads."),
        ("After 5 minutes", "Fewer reloads while you use the assistant. Holds the GPU memory longer."),
    ]
    plan.idle_minutes = (2, 5)[choose("When should an unused model leave the GPU?", options, 0)]


def ask_backups(plan: SetupPlan) -> None:
    options = [
        ("30 days", "One encrypted backup a day; each is kept for 30 days."),
        ("90 days", "Uses about three times the disk space."),
        ("7 days", "Uses the least disk space."),
    ]
    plan.backup_days = (30, 90, 7)[choose("How long should daily backups be kept?", options, 0)]


# The owner dashboard saves changes that need Docker here; setup applies them, then removes the file.
DASHBOARD_PLAN = ROOT / "data" / "inference" / "setup-plan.json"


def dashboard_plan(args: argparse.Namespace, interactive: bool) -> SetupPlan | None:
    """The plan saved in the owner dashboard, when no option gives a choice and the owner accepts it."""
    if not DASHBOARD_PLAN.is_file():
        return None
    if any((args.host_tailscale, args.tailscale, args.no_phone_access, args.inference, args.no_inference,
            args.model, args.backup_days is not None)):
        say("The plan saved in the owner dashboard is not used, because options give the choices.")
        return None
    try:
        saved = json.loads(DASHBOARD_PLAN.read_text(encoding="utf-8"))
        plan = SetupPlan()
        plan.access = saved["phoneAccess"] if saved["phoneAccess"] in ACCESS_CHOICES else "none"
        plan.inference = bool(saved["serverAi"])
        plan.backup_days = int(saved["backupDays"])
        plan.model_source = saved.get("downloadModel") or ""
        if plan.model_source and plan.model_source not in SERVER_MODELS:
            raise ValueError(plan.model_source)
    except (OSError, ValueError, KeyError, TypeError):
        say("The plan saved in the owner dashboard cannot be read. Setup asks each choice instead.")
        return None
    plan.keep_ai_settings = True
    say("The owner dashboard saved these changes:")
    for label, value in describe(plan):
        say(f"  {label + ':':<20} {value}")
    if interactive and ask("Apply them? Answer n to choose each setting again. [Y/n]: ").strip().lower() in ("n", "no"):
        return None
    return plan


def plan_from(args: argparse.Namespace) -> SetupPlan:
    """Takes each choice from its option; asks for the rest when setup runs in a terminal."""
    interactive = sys.stdin.isatty() and not args.no_questions
    planned = dashboard_plan(args, interactive)
    if planned:
        return planned
    plan = SetupPlan()
    previous = read_env()
    if args.host_tailscale:
        plan.access = "host"
    elif args.tailscale:
        plan.access = "container"
    elif args.no_phone_access:
        plan.access = "none"
    elif interactive:
        ask_access(plan)
    else:
        plan.access = "host" if previous.get("HOST_TAILSCALE_HTTPS_PORT") else "none"

    if args.inference or args.model:
        plan.inference = True
    elif args.no_inference:
        plan.inference = False
    elif interactive:
        ask_inference(plan)

    if plan.inference:
        if args.gpu:
            plan.gpu = args.gpu
        elif interactive:
            ask_gpu(plan)
        if args.model:
            plan.model_source = args.model
        elif interactive:
            ask_model(plan)
        if args.thinking:
            plan.thinking = args.thinking == "on"
        elif interactive:
            ask_thinking(plan)
        if args.idle_minutes is not None:
            plan.idle_minutes = args.idle_minutes
        elif interactive:
            ask_idle(plan)

    if args.backup_days is not None:
        plan.backup_days = args.backup_days
    elif interactive:
        ask_backups(plan)
    else:
        retained = previous.get("BACKUP_RETENTION_DAYS", "")
        plan.backup_days = int(retained) if retained.isdigit() else 30
    return plan


def describe(plan: SetupPlan) -> list[tuple[str, str]]:
    access = {"host": "This computer's Tailscale", "container": "Tailscale container", "none": "None (this computer only)"}[plan.access]
    rows = [("Phone access", access), ("Server AI", "Yes" if plan.inference else "No")]
    if plan.inference:
        source = plan.model_source
        model = SERVER_MODELS.get(source)
        rows.append(("Model", f"Download {model['title']} ({gib(model['size'])})" if model else (Path(source).name if source else "Keep the current model")))
        if plan.gpu:
            rows.append(("GPU", "Split across all GPUs evenly" if plan.gpu == "all" else f"Only GPU {plan.gpu}"))
        if plan.keep_ai_settings:
            rows.append(("Other AI settings", "As saved in the owner dashboard"))
        else:
            rows.append(("Thinking", "On" if plan.thinking else "Off"))
            rows.append(("Unload when unused", f"After {plan.idle_minutes} minutes"))
    rows.append(("Daily backups kept", f"{plan.backup_days} days"))
    return rows


def confirm(plan: SetupPlan, args: argparse.Namespace) -> None:
    say("")
    say("Setup will use these choices:")
    for label, value in describe(plan):
        say(f"  {label + ':':<20} {value}")
    if sys.stdin.isatty() and not args.no_questions and not args.yes:
        if ask("Continue? [Y/n]: ").strip().lower() not in ("", "y", "yes"):
            raise SetupError("Setup stopped. Nothing was changed.")


def download_model(key: str) -> str:
    """Downloads a catalog model into models/."""
    model = SERVER_MODELS[key]
    return download_checked(model, ROOT / "models" / model["file"])


def download_speech_model() -> str:
    """Downloads the speech model into models/speech/, which only the speech service reads."""
    return download_checked(SPEECH_MODEL, ROOT / "models" / "speech" / SPEECH_MODEL["file"])


def download_checked(model: dict, target: Path) -> str:
    """Downloads a pinned Hugging Face file, resumes a partial download, and checks its SHA-256."""
    if target.exists() and target.stat().st_size == model["size"]:
        return target.name
    target.parent.mkdir(parents=True, exist_ok=True)
    part = target.with_name(target.name + ".part")
    have = part.stat().st_size if part.exists() else 0
    if have > model["size"]:
        part.unlink()
        have = 0
    needed = model["size"] - have
    if shutil.disk_usage(target.parent).free < needed + 1_000_000_000:
        raise SetupError(f"{model['title']} needs {gib(needed)} more disk space in {target.parent}.")
    digest = hashlib.sha256()
    if have:
        with part.open("rb") as existing:
            for block in iter(lambda: existing.read(8 * 1_048_576), b""):
                digest.update(block)
    url = f"https://huggingface.co/{model['repo']}/resolve/{model['revision']}/{model['file']}"
    request = urllib.request.Request(url, headers={"Range": f"bytes={have}-"} if have else {})
    say(f"Downloading {model['title']} ({gib(model['size'])}) from Hugging Face …")
    try:
        with urllib.request.urlopen(request, timeout=60) as response, part.open("ab" if have and response.status == 206 else "wb") as out:
            if have and response.status != 206:
                digest, have = hashlib.sha256(), 0
            shown = -1
            for block in iter(lambda: response.read(8 * 1_048_576), b""):
                out.write(block)
                digest.update(block)
                have += len(block)
                percent = have * 100 // model["size"]
                if percent != shown:
                    shown = percent
                    print(f"\r  {percent:3d}%  {gib(have)} of {gib(model['size'])}", end="", flush=True)
        print(flush=True)
    except (urllib.error.URLError, OSError) as error:
        raise SetupError(f"The download stopped ({error}). Run setup again to continue it.") from None
    if have != model["size"] or digest.hexdigest() != model["sha256"]:
        part.unlink(missing_ok=True)
        raise SetupError(f"The downloaded {model['title']} file did not match its checksum and was deleted. Run setup again.")
    part.replace(target)
    say(f"{model['title']} downloaded and checked.")
    return target.name


def add_model_file(source: Path) -> str:
    """Puts a .gguf file into models/ as a hard link (no extra space) or a copy; returns its file name."""
    source = source.expanduser().resolve()
    if not source.is_file() or source.suffix.lower() != ".gguf":
        raise SetupError("Give the path of a .gguf model file. Only GGUF model files work.")
    target = ROOT / "models" / source.name
    target.parent.mkdir(parents=True, exist_ok=True)
    if target.exists():
        say(f"{target.name} is already in the model library.")
        return target.name
    try:
        os.link(source, target)
        say(f"Linked {source.name} into the model library (no copy).")
    except OSError:
        say(f"Copying {source.name} into the model library …")
        shutil.copy2(source, target)
    return target.name


def acquire_model(plan: SetupPlan) -> None:
    source = plan.model_source
    if not source:
        return
    if source in SERVER_MODELS:
        plan.model_file = download_model(source)
    elif (ROOT / "models" / source).is_file():
        plan.model_file = source
    else:
        plan.model_file = add_model_file(Path(source))


def admin_session() -> dict[str, str]:
    """Signs in to the owner API on this computer with the administrator key; returns the cookie header."""
    key = (SECRETS / "finance_admin_key").read_text().strip()
    request = urllib.request.Request(api_url("/v1/dashboard/admin/login"), data=json.dumps({"adminKey": key}).encode(),
                                     method="POST", headers={"Content-Type": "application/json"})
    with urllib.request.urlopen(request, timeout=10) as response:
        cookie = response.headers.get("Set-Cookie", "").split(";", 1)[0]
    if not cookie:
        raise SetupError("The server did not accept the administrator key.")
    return {"Cookie": cookie}


def apply_ai_settings(plan: SetupPlan) -> None:
    """Saves the model, thinking and idle choices through the same API the owner dashboard uses."""
    headers = admin_session()
    last_error = ""
    for _ in range(60):
        try:
            settings = http_json(api_url("/v1/dashboard/admin/inference?reload=1"), headers=headers, timeout=20)["settings"]
            if plan.model_file:
                settings["activeModel"] = model_id(plan.model_file)
            if not plan.keep_ai_settings:
                settings["reasoningEffort"] = "auto" if plan.thinking else "none"
                settings["maxOutputTokens"] = ANSWER_TOKENS
                settings["thinkingTokens"] = THINKING_TOKENS
                settings["idleUnloadSeconds"] = plan.idle_minutes * 60
            if plan.gpu == "all":
                count = max(1, len(gpus()))
                settings.update(splitMode="layer", mainGpu=0, tensorSplit=",".join(["1"] * count) if count > 1 else "")
            elif plan.gpu.isdigit():
                # split-mode none keeps the whole model on one GPU.
                settings.update(splitMode="none", mainGpu=int(plan.gpu), tensorSplit="")
            http_json(api_url("/v1/dashboard/admin/inference/settings"), "POST", settings, headers, timeout=30)
            return
        except (urllib.error.URLError, OSError, ValueError, KeyError) as error:
            last_error = str(error)
            time.sleep(2)
    raise SetupError(f"The server started, but the AI settings could not be saved ({last_error}). "
                     "Run setup again, or set them in the dashboard.")


# ---------- commands ----------

def cmd_setup(args: argparse.Namespace) -> None:
    if args.docker_context is not None:
        os.environ["DOCKER_CONTEXT"] = args.docker_context
    else:
        use_docker_context()
    if sum(bool(value) for value in (args.tailscale, args.host_tailscale, args.no_phone_access)) > 1:
        raise SetupError("Choose one of --host-tailscale, --tailscale and --no-phone-access.")
    if args.no_inference and (args.inference or args.model):
        raise SetupError("Choose --inference or --no-inference, not both.")
    plan = plan_from(args)
    if not (plan.keep_ai_settings and sys.stdin.isatty() and not args.no_questions):
        confirm(plan, args)  # An accepted dashboard plan was confirmed already.
    if plan.access == "host":
        # Fail before the build when this computer's Tailscale cannot serve the API.
        host_tailscale_status()
    check_docker(need_gpu=plan.inference)
    if plan.inference:
        acquire_model(plan)
        download_speech_model()
        if not plan.model_file and not local_models():
            raise SetupError("Server AI needs a model. Run setup again and choose one, or give --model e4b, 12b, 26b or a .gguf path.")
    ensure_secrets(plan.access == "container", args.replace_tailscale_key, args.tailscale_key)
    prepare_env(args.docker_context)
    set_env_value("BACKUP_RETENTION_DAYS", str(plan.backup_days))
    # The API shows these choices in the owner dashboard.
    set_env_value("PHONE_ACCESS", plan.access)
    set_env_value("SERVER_AI", "on" if plan.inference else "off")
    if plan.access != "host":
        set_env_value("HOST_TAILSCALE_HTTPS_PORT", "")
    prepare_folders()
    build_server(args.skip_tests)

    # Only the chosen profiles start, so the Tailscale and inference images are not pulled unless chosen.
    profiles = (["tailscale"] if plan.access == "container" else []) + (["inference"] if plan.inference else [])
    say("Starting the containers …")
    compose("up", "-d", "--build", profiles=profiles)
    # A choice turned off removes its container; images, models and Tailscale state stay on disk.
    for service, profile, kept in (("venusta-inference", "inference", plan.inference), ("tailscale", "tailscale", plan.access == "container")):
        if not kept:
            compose("rm", "--stop", "--force", service, profiles=[profile], check=False, capture=True)
    if plan.access == "container":
        # Restart so a newly enabled HTTPS certificate setting applies even when nothing else changed.
        compose("restart", "tailscale", profiles=profiles)
    if not wait_for_api():
        raise SetupError("The containers started, but the API did not become ready. See: docker compose logs finance-api")

    say("")
    say("Venusta server setup completed.")
    say(f"API on this computer: {api_url('')}")
    if plan.access == "container":
        address, reason = None, ""
        for _ in range(30):
            try:
                address = server_address()
                break
            except SetupError as error:
                reason = str(error)
                time.sleep(2)
        if not address:
            raise SetupError(f"The server runs on this computer, but phone HTTPS is not ready. {reason}")
        changed = set_env_value("PUBLIC_SERVER_URL", address)
        # Only this login reaches the owner dashboard through Tailscale (Issue #5).
        owner = read_env().get("OWNER_TAILSCALE_LOGIN", "") or tailscale_owner_login()
        if owner:
            changed = set_env_value("OWNER_TAILSCALE_LOGIN", owner) or changed
            say(f"Owner dashboard through Tailscale: only {owner}")
        else:
            say("The Tailscale node has no personal owner, so the dashboard is closed through Tailscale. "
                "Set OWNER_TAILSCALE_LOGIN in server/.env to your Tailscale login to open it for you.")
        if changed:
            compose("up", "-d", "--force-recreate", "finance-api", profiles=profiles)
            if not wait_for_api():
                raise SetupError("The server address was found, but the API did not come back after the restart.")
        say(f"Phone server address: {address}")
    elif plan.access == "host":
        port = args.https_port
        host_serve(port)
        set_env_value("HOST_TAILSCALE_HTTPS_PORT", str(port))
        address = host_server_address(port)
        changed = set_env_value("PUBLIC_SERVER_URL", address)
        owner = read_env().get("OWNER_TAILSCALE_LOGIN", "") or host_owner_login(host_tailscale_status())
        if owner:
            changed = set_env_value("OWNER_TAILSCALE_LOGIN", owner) or changed
            say(f"Owner dashboard through Tailscale: only {owner}")
        if changed:
            compose("up", "-d", "--force-recreate", "finance-api", profiles=profiles)
            if not wait_for_api():
                raise SetupError("The server address was found, but the API did not come back after the restart.")
        say(f"Phone server address: {address}")
    else:
        say("The server is reachable only on this computer. Run setup again to add phone access.")
    if plan.inference:
        say("Saving the AI choices …")
        apply_ai_settings(plan)
        say("Server AI is ready. It loads the model on the first message, and unloads it when it is not used.")
    say("")
    for label, value in describe(plan):
        say(f"  {label + ':':<20} {value}")
    DASHBOARD_PLAN.unlink(missing_ok=True)
    if plan.access in ("host", "container"):
        say("If the phone access changed, sign in again on each phone with the new phone server address.")
    say("To change a choice, run setup again. The owner dashboard (uv run scripts/venusta.py dashboard) shows the same settings.")


def script_command(command: str) -> str:
    """How to run a venusta.py command from the folder the user is in."""
    script = Path(__file__).resolve()
    try:
        shown = script.relative_to(Path.cwd()).as_posix()
    except ValueError:
        shown = str(script)
    return f"uv run {shown} {command}"


def saved_profiles() -> list[str]:
    """The optional parts that setup turned on, read from .env."""
    env = read_env()
    return (["tailscale"] if env.get("PHONE_ACCESS") == "container" else []) + (["inference"] if env.get("SERVER_AI") == "on" else [])


def cmd_start(_: argparse.Namespace) -> None:
    use_docker_context()
    if not ENV_PATH.exists():
        raise SetupError(f"The server is not set up yet. Run: {script_command('setup')}")
    say("Starting the containers …")
    compose("up", "-d", profiles=saved_profiles())
    if not wait_for_api(120):
        raise SetupError("The containers started, but the API did not become ready. See: docker compose logs finance-api")
    say("The server is up. Your data, models and settings were kept.")


def cmd_stop(_: argparse.Namespace) -> None:
    use_docker_context()
    say("Stopping the containers …")
    # Every profile, so the server AI, speech and Tailscale containers stop too.
    compose("stop", profiles=["tailscale", "inference"])
    say(f"The server is down. Data, models and settings stay on disk. Start it with: {script_command('start')}")


def cmd_status(_: argparse.Namespace) -> None:
    use_docker_context()
    say("Venusta server containers")
    compose("ps", profiles=["tailscale", "inference"], check=False)
    say("")
    try:
        health = http_json(api_url("/health/ready"))
        say(f"API: {health.get('status')} (version {health.get('version')})")
    except (urllib.error.URLError, OSError, ValueError):
        say("API: unavailable")
    services = compose("ps", "--status", "running", "--services", profiles=["inference"], check=False, capture=True).stdout.split()
    if "venusta-inference" in services:
        raw = compose("exec", "-T", "finance-api", "wget", "-q", "-O", "-", "http://venusta-inference:8080/health", check=False, capture=True).stdout
        ready = '"ok"' in raw.replace(" ", "")
        say("Server AI: model engine ready" if ready else "Server AI: running; no model loaded yet")
    else:
        say("Server AI: not started (setup --inference)")
    try:
        say(f"Phone server address: {server_address()}")
    except SetupError as error:
        say(f"Phone server address: not available\n  {error}")
    latest = verified_backups()
    if latest:
        hours = (time.time() - latest[0].stat().st_mtime) / 3600
        say(f"Latest verified encrypted backup: {latest[0].name} ({latest[0].stat().st_size} bytes, {hours:.1f} hours old)")
    else:
        say("Latest verified encrypted backup: none")
    last_error = BACKUPS / ".last-error"
    if last_error.exists():
        say(f"Backup alert: the last automatic backup failed at {last_error.read_text().strip()}")
    # Issue #18: the same journey metrics the owner dashboard shows.
    try:
        with urllib.request.urlopen(api_url("/metrics"), timeout=5) as response:
            lines = response.read().decode("utf-8").splitlines()
        values = {line.rsplit(" ", 1)[0]: line.rsplit(" ", 1)[1] for line in lines if " " in line}
        say("Requests since the API started (requests / server errors / slowest 5%):")
        for journey, label in (("sign_in", "Sign-in"), ("sync_push", "Sync upload"), ("sync_pull", "Sync download"), ("ai_relay", "Server AI")):
            key = f'{{journey="{journey}"}}'
            say(f"  {label}: {values.get('venusta_requests_total' + key, '0')} / {values.get('venusta_errors_total' + key, '0')} / {values.get('venusta_latency_p95_ms' + key, '0')} ms")
        if values.get("venusta_backup_ok") == "0":
            say("Backup alert: no recent verified backup. The owner's phone shows this after sync.")
    except (urllib.error.URLError, OSError, ValueError, IndexError):
        say("Request metrics: unavailable")


def cmd_address(_: argparse.Namespace) -> None:
    use_docker_context()
    say(server_address())


def cmd_dashboard(_: argparse.Namespace) -> None:
    key_path = SECRETS / "finance_admin_key"
    if not key_path.exists() or not key_path.read_text().strip():
        raise SetupError("Run setup first: uv run scripts/venusta.py setup")
    try:
        launch = http_json(api_url("/v1/dashboard/admin/launch"), "POST", {}, {"X-Admin-Key": key_path.read_text().strip()}, timeout=10)
    except (urllib.error.URLError, OSError) as error:
        raise SetupError(f"The API is not reachable on this computer ({error}). Check: uv run scripts/venusta.py status") from None
    # The one-use login token goes straight to the browser and is never printed.
    webbrowser.open(api_url(f"/dashboard#owner={urllib.request.quote(launch['token'], safe='')}"))
    say("The owner dashboard opened in your browser. Its one-use login link expires in 60 seconds.")


def cmd_add_model(args: argparse.Namespace) -> None:
    add_model_file(Path(args.file))
    say("To use it, run setup again and choose it.")


def cmd_backup(_: argparse.Namespace) -> None:
    use_docker_context()
    compose("run", "--rm", "--no-deps", "finance-backup", "--once")


def cmd_copy_backup(args: argparse.Namespace) -> None:
    destination = Path(args.to).expanduser().resolve() if args.to else None
    if destination is None:
        one_drive = os.environ.get("OneDrive")
        if not one_drive:
            raise SetupError("Pass --to with a protected folder on another device or an encrypted cloud drive.")
        destination = Path(one_drive) / "Venusta verified backups"
    if destination.is_relative_to(ROOT.parent):
        raise SetupError("The copy must be outside the Venusta repository.")
    latest = verified_backups()
    if not latest:
        raise SetupError("No verified backup is available to copy. Run: uv run scripts/venusta.py backup")
    source = latest[0]
    destination.mkdir(parents=True, exist_ok=True)
    for path in (source, Path(f"{source}.sha256"), Path(f"{source}.verified")):
        shutil.copy2(path, destination / path.name)
    if sha256(destination / source.name) != sha256(source):
        raise SetupError("The copied backup's checksum does not match.")
    say(f"Copied the verified encrypted backup to {destination / source.name}")
    say("The backup passphrase was not copied. Keep it separately.")


def cmd_restore_drill(_: argparse.Namespace) -> None:
    use_docker_context()
    candidates = list(BACKUPS.glob("venusta-*.dump.gpg"))
    candidates = [p for p in candidates if Path(f"{p}.verified").exists()]
    candidates += [p for p in BACKUPS.glob("venusta-*.dump.gz.enc") if p.stat().st_size > 1024]
    if not candidates:
        raise SetupError(f"No encrypted backup exists in {BACKUPS}")
    latest = max(candidates, key=lambda p: p.stat().st_mtime)
    database = compose("ps", "-q", "finance-db", capture=True).stdout.strip()
    if not database:
        raise SetupError("The Finance database container is not running.")
    network = run(["docker", "inspect", database, "--format", "{{range $name, $_ := .NetworkSettings.Networks}}{{$name}}{{end}}"], capture=True).stdout.strip()
    name = f"venusta-restore-drill-{uuid.uuid4().hex[:8]}"
    password = secrets.token_hex(32)
    try:
        # The project's own database image: already on this computer, and the same PostgreSQL as the live database.
        start = ('umask 077; printf %s "$DRILL_PASSWORD" > /tmp/drill-password; chown postgres /tmp/drill-password; '
                 'exec venusta-postgres-entrypoint postgres')
        run(["docker", "run", "--detach", "--rm", "--name", name, "--network", network,
             "--env", f"DRILL_PASSWORD={password}", "--env", "POSTGRES_USER=postgres", "--env", "POSTGRES_DB=postgres",
             "--env", "POSTGRES_PASSWORD_FILE=/tmp/drill-password", "--entrypoint", "sh", "venusta-postgres:17", "-c", start], capture=True)
        # Over TCP: the first start runs a socket-only setup server that would look ready too early.
        for _ in range(60):
            if run(["docker", "exec", name, "pg_isready", "-h", "127.0.0.1", "-U", "postgres"], check=False, capture=True).returncode == 0:
                break
            time.sleep(0.5)
        else:
            raise SetupError("The throwaway restore database did not start.")
        if latest.name.endswith(".gpg"):
            decrypt = ("export GNUPGHOME=/tmp/gnupg; mkdir -p -m 0700 $GNUPGHOME; gpg --batch --yes --pinentry-mode loopback "
                       f"--passphrase-file /run/secrets/backup_passphrase --decrypt /backups/{latest.name}")
        else:
            decrypt = f"openssl enc -d -aes-256-cbc -pbkdf2 -pass file:/run/secrets/backup_passphrase -in /backups/{latest.name} | gzip -d"
        restore = (f"export PGPASSWORD='{password}'; createdb -h {name} -U postgres venusta_restore && "
                   f"{decrypt} | pg_restore -h {name} -U postgres -d venusta_restore --no-owner --exit-on-error")
        compose("run", "--rm", "--no-deps", "--entrypoint", "sh", "finance-backup", "-c", restore)
        counts = run(["docker", "exec", name, "psql", "-U", "postgres", "-d", "venusta_restore", "-Atc",
                      "SELECT 'users='||count(*) FROM users UNION ALL SELECT 'groups='||count(*) FROM finance_groups "
                      "UNION ALL SELECT 'changes='||count(*) FROM change_log;"], capture=True).stdout
        say(f"Restore drill passed using {latest.name}")
        say(counts.strip())
    finally:
        run(["docker", "rm", "-f", name], check=False, capture=True)


def cmd_restore(args: argparse.Namespace) -> None:
    """Replaces the live database with a verified backup, after a safety backup of the live database."""
    use_docker_context()
    if args.source:
        source = Path(args.source).expanduser().resolve()
        if not source.is_file() or not source.name.endswith(".dump.gpg"):
            raise SetupError(f"{source} is not an encrypted Venusta backup (venusta-*.dump.gpg).")
        checksum = Path(f"{source}.sha256")
        if checksum.exists() and checksum.read_text().split()[0].lower() != sha256(source):
            raise SetupError(f"{source.name} does not match its checksum file. Use another copy.")
    else:
        latest = verified_backups()
        if not latest:
            raise SetupError("No verified backup exists. Pass --from with a backup file.")
        source = latest[0]
    if not compose("ps", "-q", "finance-db", capture=True).stdout.strip():
        raise SetupError("The Finance database container is not running. Start the server first: uv run scripts/venusta.py setup")

    say(f"This replaces every account, group and record on this server with the backup {source.name}.")
    say("Phones keep their own records and sync again after the restore. Changes made after that backup are lost from the server.")
    say("A safety backup of the live database is saved first.")
    answer = args.confirm if args.confirm is not None else (input("Type RESTORE to continue: ") if sys.stdin.isatty() else "")
    if answer.strip() != "RESTORE":
        say("Nothing changed.")
        return

    say("\nSaving a safety backup of the live database …")
    before = set(BACKUPS.glob("venusta-*.dump.gpg"))
    cmd_backup(args)
    safety = sorted(set(BACKUPS.glob("venusta-*.dump.gpg")) - before)
    if not safety:
        raise SetupError("The safety backup was not saved, so nothing was restored.")
    say(f"Safety backup: {safety[-1].name}")

    say("Stopping the API so nothing writes during the restore …")
    compose("stop", "finance-api")
    try:
        # A file outside the backup folder is mounted read-only; that folder belongs to the backup container.
        inside = source.parent == BACKUPS.resolve()
        mount = [] if inside else ["-v", f"{source}:/restore/{source.name}:ro"]
        container_path = f"/backups/{source.name}" if inside else f"/restore/{source.name}"
        decrypt = ("export GNUPGHOME=/tmp/gnupg; mkdir -p -m 0700 $GNUPGHOME; gpg --batch --yes --pinentry-mode loopback "
                   f"--passphrase-file /run/secrets/backup_passphrase --decrypt {shlex.quote(container_path)}")
        # One transaction: a failed restore leaves the live database as it was.
        # Streamed: the container's /tmp is too small to hold a large dump.
        restore = ('set -o pipefail; export PGPASSWORD="$(cat "$POSTGRES_PASSWORD_FILE")"; '
                   f"{decrypt} | pg_restore --clean --if-exists --no-owner --single-transaction --exit-on-error -d \"$PGDATABASE\"")
        result = compose("run", "--rm", "--no-deps", *mount, "--entrypoint", "sh", "finance-backup", "-c", restore, check=False)
        if result.returncode != 0:
            raise SetupError(f"The restore failed, so the live database was left as it was. The safety backup is {safety[-1].name}.")
    finally:
        say("Starting the API again …")
        compose("start", "finance-api", check=False)
        if not wait_for_api(120):
            say("The API did not become ready. Check: docker compose logs finance-api")
    counts = compose("exec", "-T", "finance-db", "psql", "-U", "venusta", "-d", "venusta", "-Atc",
                     "SELECT 'users='||count(*) FROM users UNION ALL SELECT 'groups='||count(*) FROM finance_groups "
                     "UNION ALL SELECT 'changes='||count(*) FROM change_log;", capture=True).stdout
    say(f"Restored {source.name}.")
    say(counts.strip())


def main() -> int:
    parser = argparse.ArgumentParser(prog="venusta.py", description="Set up and run the Venusta server on Windows or Linux.")
    commands = parser.add_subparsers(dest="command", required=True)

    setup = commands.add_parser("setup", help="create credentials, build, and start the server")
    setup.add_argument("--tailscale", action="store_true", help="start private phone access over Tailscale HTTPS")
    setup.add_argument("--host-tailscale", action="store_true",
                       help="serve the API through this computer's own Tailscale; it follows network changes")
    setup.add_argument("--https-port", type=int, default=DEFAULT_HOST_HTTPS_PORT,
                       help=f"HTTPS port on this computer's Tailscale for --host-tailscale (default {DEFAULT_HOST_HTTPS_PORT})")
    setup.add_argument("--no-phone-access", action="store_true", help="reach the server only on this computer")
    setup.add_argument("--inference", action="store_true", help="start the server AI engine (NVIDIA GPU)")
    setup.add_argument("--no-inference", action="store_true", help="run the server without AI")
    setup.add_argument("--model", help="server model: e4b, 12b or 26b to download, or a .gguf file path or name in models/")
    setup.add_argument("--gpu", help="server model GPU: 'all' to split evenly across every GPU, or one GPU index such as 0")
    setup.add_argument("--thinking", choices=["on", "off"], help="let the server model think before it answers (default: on)")
    setup.add_argument("--idle-minutes", type=int, choices=range(1, 1441), metavar="1-1440",
                       help=f"unload an unused model from the GPU after this many minutes (default {DEFAULT_IDLE_MINUTES})")
    setup.add_argument("--backup-days", type=int, choices=range(1, 3651), metavar="1-3650", help="days to keep daily backups (default 30)")
    setup.add_argument("--no-questions", action="store_true", help="ask nothing; use the options given and the defaults")
    setup.add_argument("--yes", action="store_true", help="skip the final confirmation")
    setup.add_argument("--replace-tailscale-key", action="store_true", help="ask for a new Tailscale auth key")
    setup.add_argument("--tailscale-key", default="", help=argparse.SUPPRESS)
    setup.add_argument("--docker-context", help="Docker engine to use and remember, for example 'default' for Docker Engine on Linux")
    setup.add_argument("--skip-tests", action="store_true", help="build without running the server tests")
    setup.set_defaults(handler=cmd_setup)

    commands.add_parser("start", help="start the server with the parts setup chose").set_defaults(handler=cmd_start)
    commands.add_parser("stop", help="stop every server container; data stays on disk").set_defaults(handler=cmd_stop)
    commands.add_parser("status", help="show containers, API, server AI, address and backups").set_defaults(handler=cmd_status)
    commands.add_parser("address", help="print the phone server address").set_defaults(handler=cmd_address)
    commands.add_parser("dashboard", help="open the owner dashboard").set_defaults(handler=cmd_dashboard)
    add_model = commands.add_parser("add-model", help="add a local .gguf model file to the model library")
    add_model.add_argument("file")
    add_model.set_defaults(handler=cmd_add_model)
    commands.add_parser("backup", help="make a verified encrypted backup now").set_defaults(handler=cmd_backup)
    copy_backup = commands.add_parser("copy-backup", help="copy the latest verified backup to another place")
    copy_backup.add_argument("--to", help="destination folder outside this repository")
    copy_backup.set_defaults(handler=cmd_copy_backup)
    commands.add_parser("restore-drill", help="restore the latest backup into a throwaway database").set_defaults(handler=cmd_restore_drill)
    restore = commands.add_parser("restore", help="replace the live database with a backup, after a safety backup")
    restore.add_argument("--from", dest="source", help="a venusta-*.dump.gpg file; the latest verified backup when left out")
    restore.add_argument("--confirm", help=argparse.SUPPRESS)
    restore.set_defaults(handler=cmd_restore)

    args = parser.parse_args()
    try:
        args.handler(args)
    except SetupError as error:
        print(f"\n{error}", file=sys.stderr)
        return 1
    except KeyboardInterrupt:
        return 130
    return 0


if __name__ == "__main__":
    sys.exit(main())
