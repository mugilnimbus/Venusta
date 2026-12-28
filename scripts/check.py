#!/usr/bin/env python3
# /// script
# requires-python = ">=3.11"
# ///
"""Run every check this project has, in order, and say which one failed.

    uv run scripts/check.py            all checks
    uv run scripts/check.py --android  only the Android checks
    uv run scripts/check.py --server   only the server checks
    uv run scripts/check.py --docs     only the documentation links and the version numbers
    uv run scripts/check.py --structure  only the component map: which part may use which

Exit code 0 when every check passes, 1 when one fails.

The Android checks need JDK 17 or newer and the Android SDK (ANDROID_HOME).
The server checks use a local JDK 17, or a JDK 17 container when the computer has none. With Docker,
they also test the server on a throwaway PostgreSQL, never on the real database.
"""
import argparse
import contextlib
import importlib.util
import os
import re
import shutil
import subprocess
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
WINDOWS = os.name == "nt"
# A full path: Windows does not look for a bare program name in the working directory of the new process.
GRADLEW = str(ROOT / "android" / ("gradlew.bat" if WINDOWS else "gradlew"))


def android() -> list[tuple[str, bool]]:
    command = [GRADLEW, ":app:testDebugUnitTest", ":app:lintDebug", ":app:assembleDebug",
               # Device tests only compile here: running them uninstalls the app (Issue #11).
               ":app:compileDebugAndroidTestKotlin", "--dependency-verification=strict"]
    return [("Android unit tests, lint, debug APK, device test build", step(command, ROOT / "android"))]


def server() -> list[tuple[str, bool]]:
    # The server setup script owns the JDK 17 search and the container fallback.
    spec = importlib.util.spec_from_file_location("venusta", ROOT / "server" / "scripts" / "venusta.py")
    venusta = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(venusta)
    print("\n== Server tests and jar", flush=True)
    try:
        with test_database(venusta) as database:
            venusta.build_server(skip_tests=False, test_database=database)
        return [("Server tests and jar" + (", with a real database" if database else " (database tests SKIPPED: no Docker with Linux containers)"), True)]
    except (subprocess.CalledProcessError, venusta.SetupError) as error:
        print(error)
        return [("Server tests and jar", False)]


@contextlib.contextmanager
def test_database(venusta):
    """A PostgreSQL in memory, built like the server's own and removed afterwards. Yields its container and local address, or None without a Docker that runs Linux containers."""
    def docker(*args: str) -> subprocess.CompletedProcess:
        return subprocess.run(["docker", *args], capture_output=True, text=True)

    if not shutil.which("docker") or docker("info", "--format", "{{.OSType}}").stdout.strip() != "linux":
        yield None
        return
    image, name = "venusta-postgres-test", f"venusta-test-db-{os.getpid()}"
    subprocess.run(["docker", "build", "-q", "-t", image, "-f", str(ROOT / "server/infrastructure/postgres/Dockerfile"),
                    "--build-arg", f"POSTGRES_BASE_IMAGE={venusta.PINNED_IMAGES['POSTGRES_BASE_IMAGE']}", str(ROOT / "server")], check=True)
    start = "printf test > /tmp/password && exec venusta-postgres-entrypoint postgres"
    try:
        subprocess.run(["docker", "run", "-d", "--rm", "--name", name, "--tmpfs", "/var/lib/postgresql/data", "-p", "127.0.0.1::5432",
                        "-e", "POSTGRES_PASSWORD_FILE=/tmp/password", "--entrypoint", "sh", image, "-c", start], check=True, stdout=subprocess.DEVNULL)
        # Over TCP: the first start answers only on its socket while it creates the database.
        for _ in range(60):
            if docker("exec", name, "pg_isready", "-h", "127.0.0.1", "-U", "venusta").returncode == 0:
                break
            time.sleep(0.5)
        else:
            raise venusta.SetupError("The test database did not start:\n" + docker("logs", name).stderr)
        yield name, docker("port", name, "5432/tcp").stdout.split()[0]
    finally:
        docker("rm", "-f", name)


def structure() -> list[tuple[str, bool]]:
    return [("Structure", step([sys.executable, "scripts/structure.py"], ROOT))]


def docs() -> list[tuple[str, bool]]:
    print("\n== Documentation links", flush=True)
    files = subprocess.run(["git", "ls-files", "-co", "--exclude-standard", "*.md"], cwd=ROOT, capture_output=True, text=True).stdout.split()
    broken = []
    for name in files:
        path = ROOT / name
        if not path.exists():
            continue
        for target in re.findall(r"\]\(([^)\s]+)\)", path.read_text(encoding="utf-8")):
            if target.startswith(("http", "mailto:", "#")):
                continue
            if not (path.parent / target.split("#")[0]).exists():
                broken.append(f"{name}: {target}")
    for line in broken:
        print(f"   broken link {line}")
    return [("Documentation links", not broken), ("Version numbers", versions_agree())]


def versions_agree() -> bool:
    """The app and the server are released together, and the changelog describes that version."""
    def find(pattern: str, name: str) -> str:
        match = re.search(pattern, (ROOT / name).read_text(encoding="utf-8"), re.MULTILINE)
        return match.group(1) if match else "not found"

    app = find(r'versionName = "([^"]+)"', "android/app/build.gradle.kts")
    server_version = find(r'^version = "([^"]+)"', "server/server/build.gradle.kts")
    # A beta is described under Unreleased.
    section = "Unreleased" if "-" in app else app
    described = re.search(rf"^## \[?{re.escape(section)}\]?$", (ROOT / "CHANGELOG.md").read_text(encoding="utf-8"), re.MULTILINE)
    print(f"\n== Versions: app {app}, server {server_version}, changelog section {section}: {'found' if described else 'missing'}", flush=True)
    return app == server_version and bool(described)


def step(command: list[str], cwd: Path) -> bool:
    print(f"\n== {' '.join(command)} (in {cwd.relative_to(ROOT)})", flush=True)
    return subprocess.run(command, cwd=cwd).returncode == 0


def main() -> None:
    parser = argparse.ArgumentParser(description="Run the project checks.")
    for name in ("android", "server", "docs", "structure"):
        parser.add_argument(f"--{name}", action="store_true", help=f"run only the {name} checks")
    args = parser.parse_args()
    chosen = [name for name in ("structure", "docs", "android", "server") if getattr(args, name)] or ["structure", "docs", "android", "server"]
    results = [result for name in chosen for result in globals()[name]()]
    print()
    for what, passed in results:
        print(f"{'pass' if passed else 'FAIL'}  {what}")
    failed = [what for what, passed in results if not passed]
    if failed:
        print(f"\nFailed: {', '.join(failed)}. The output above each one shows why.")
        sys.exit(1)
    print(f"\nAll {len(results)} checks passed.")


if __name__ == "__main__":
    main()
