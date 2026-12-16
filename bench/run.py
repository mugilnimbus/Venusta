"""Runs the assistant eval on each model several times and writes a results table (bench/README.md)."""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import platform
import re
import shutil
import statistics
import subprocess
import sys
import uuid
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
ANDROID = ROOT / "android"
CASES = ANDROID / "app/src/test/resources/assistant-eval/cases.json"
THRESHOLDS = ANDROID / "app/src/test/resources/assistant-eval/thresholds.json"
MODELS = ["google/gemma-4-e2b", "gemma-4-e4b-it", "gemma-4-26b-a4b-it-qat"]
GRADLEW = str(ANDROID / ("gradlew.bat" if os.name == "nt" else "gradlew"))


def eval_run(model: str, label: str, base_url: str, only: str | None = None, server_session: Path | None = None) -> Path:
    env = {**os.environ, "VENUSTA_EVAL_MODEL": model, "VENUSTA_EVAL_LABEL": label, "VENUSTA_EVAL_URL": base_url}
    if only:
        env["VENUSTA_EVAL_ONLY"] = only
    if server_session:
        env["VENUSTA_EVAL_SERVER_SESSION"] = str(server_session.resolve())
    # A missed threshold fails the test task; the report is still written, so the exit code is not used here.
    subprocess.run([GRADLEW, ":app:testDebugUnitTest", "--tests", "*AssistantEvalTest*", "--rerun",
                    "--dependency-verification=strict", "-q"], cwd=ANDROID, env=env,
                   stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    report = ROOT / "var/eval" / f"{model.replace('/', '_')}-{label}.md"
    if not report.exists():
        sys.exit(f"The eval wrote no report for {model}. Is the model served at {base_url}?")
    # A run that never reached the model measures the server, not the assistant: stop, do not score it.
    if re.search(r"Model calls 0,", report.read_text()):
        sys.exit(f"{model}: no model call succeeded ({report.name}). Is the model server at {base_url} running?")
    return report


def parse(report: Path) -> list[dict]:
    rows = []
    for line in report.read_text().splitlines():
        cells = [c.strip() for c in line.strip().strip("|").split("|")]
        if len(cells) >= 7 and cells[1] in ("✅", "❌"):
            rows.append({"case": cells[0], "pass": cells[1] == "✅", "calls": int(cells[3]),
                         "tokens": int(cells[4]), "ms": int(cells[5])})
    repairs = re.search(r"JSON repairs (\d+)", report.read_text())
    return rows if not repairs else [dict(r, repairs_total=int(repairs.group(1))) for r in rows]


def percentile(values: list[int], share: float) -> int:
    ordered = sorted(values)
    return ordered[min(len(ordered) - 1, round(share * (len(ordered) - 1)))]


def command(*args: str) -> str:
    try:
        return subprocess.run(args, capture_output=True, text=True, timeout=20).stdout.strip()
    except (OSError, subprocess.SubprocessError):
        return "unknown"


def environment(models: list[str]) -> dict:
    cpu = next((line.split(":", 1)[1].strip() for line in Path("/proc/cpuinfo").read_text().splitlines()
                if line.startswith("model name")), platform.processor()) if Path("/proc/cpuinfo").exists() else platform.processor()
    memory = next((line.split()[1] for line in Path("/proc/meminfo").read_text().splitlines() if line.startswith("MemTotal")), "0") \
        if Path("/proc/meminfo").exists() else "0"
    version = re.search(r'versionName = "([^"]+)"', (ANDROID / "app/build.gradle.kts").read_text()).group(1)
    prompt = re.search(r"PROMPT_CONTRACT_VERSION = (\d+)", (ANDROID / "app/src/main/java/com/venusta/app/FinanceAssistantSettings.kt").read_text()).group(1)
    return {
        "cpu": cpu, "memory_gb": round(int(memory) / 1024 / 1024), "os": f"{platform.system()} {platform.release()}",
        "gpu": command("nvidia-smi", "--query-gpu=name,memory.total", "--format=csv,noheader").replace("\n", "; ") or "none",
        "app_version": version, "commit": command("git", "-C", str(ROOT), "rev-parse", "--short", "HEAD"),
        "prompt_version": prompt, "cases_sha256": hashlib.sha256(CASES.read_bytes()).hexdigest()[:16],
        "thresholds_sha256": hashlib.sha256(THRESHOLDS.read_bytes()).hexdigest()[:16], "models": models,
    }


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--models", nargs="+", default=MODELS)
    parser.add_argument("--runs", type=int, default=3)
    parser.add_argument("--url", default=os.environ.get("VENUSTA_EVAL_URL", "http://127.0.0.1:1234/v1"))
    parser.add_argument("--server-session", type=Path,
                        help="run through a Venusta server, with the sign-in file from bench/server_login.py; "
                             "--models then names the model that the server runs")
    parser.add_argument("--from-reports", type=Path, help="summarise the reports of an earlier run in var/bench/<run id> instead of running")
    args = parser.parse_args()
    if args.from_reports:
        return from_reports(args)

    run_id = uuid.uuid4().hex[:8]
    out = ROOT / "var/bench" / run_id
    out.mkdir(parents=True, exist_ok=True)
    env = environment(args.models)
    env["path"] = "server" if args.server_session else "lm-studio"
    (out / "environment.json").write_text(json.dumps(env, indent=2))
    first_case = json.loads(CASES.read_text())[0]["id"]

    results = []
    for model in args.models:
        print(f"{model}: warm-up", flush=True)
        eval_run(model, f"bench-{run_id}-warmup", args.url, only=first_case, server_session=args.server_session)
        runs = []
        for index in range(1, args.runs + 1):
            report = eval_run(model, f"bench-{run_id}-{index}", args.url, server_session=args.server_session)
            shutil.copy(report, out / report.name)
            rows = parse(report)
            runs.append(rows)
            print(f"{model}: run {index}: {sum(r['pass'] for r in rows)} of {len(rows)}", flush=True)
        results.append(summarise(model, runs))

    table = render(env, results, args)
    target = results_file(env)
    target.write_text(table)
    (out / "results.md").write_text(table)
    print(table)
    print(f"Written: {target.relative_to(ROOT)} and {out.relative_to(ROOT)}")


def from_reports(args: argparse.Namespace) -> None:
    """Rebuilds the table from saved reports; runs that never reached the model are left out."""
    folder = args.from_reports
    env = json.loads((folder / "environment.json").read_text())
    results, counts = [], []
    for model in env["models"]:
        reports = sorted(folder.glob(f"{model.replace('/', '_')}-bench-*-[0-9].md"))
        valid = [p for p in reports if not re.search(r"Model calls 0,", p.read_text())]
        print(f"{model}: {len(valid)} of {len(reports)} runs reached the model")
        if valid:
            results.append(summarise(model, [parse(p) for p in valid]))
            counts.append(len(valid))
    args.runs = "/".join(str(c) for c in counts)
    table = render(env, results, args)
    results_file(env).write_text(table)
    print(table)


def results_file(env: dict) -> Path:
    """LM Studio results and results through a Venusta server are kept apart."""
    suffix = "-server" if env.get("path") == "server" else ""
    return ROOT / "bench/results" / f"{env['app_version']}{suffix}.md"


def summarise(model: str, runs: list[list[dict]]) -> dict:
    limits = json.loads(THRESHOLDS.read_text())
    key = max((k for k in limits["models"] if k.lower() in model.lower()), key=len, default=None)
    limit = limits["models"][key] if key else limits["default"]
    passed = [sum(r["pass"] for r in rows) for rows in runs]
    cases = len(runs[0])
    every = [r for rows in runs for r in rows]
    repairs = statistics.median((rows[0].get("repairs_total", 0) if rows else 0) / max(1, len(rows)) for rows in runs)
    tokens = statistics.median(sum(r["tokens"] for r in rows) / len(rows) for rows in runs)
    rate = statistics.median(passed) / cases
    return {
        "model": model, "cases": cases, "passed": statistics.median(passed), "low": min(passed), "high": max(passed),
        "p50": percentile([r["ms"] for r in every], 0.5), "p95": percentile([r["ms"] for r in every], 0.95),
        "calls": statistics.median(sum(r["calls"] for r in rows) / len(rows) for rows in runs),
        "repairs": repairs, "tokens": tokens,
        "meets": rate >= limit["minPassRate"] and repairs <= limit["maxRepairsPerCase"] and tokens <= limit["maxTokensPerCase"],
        "target": limit["minPassRate"], "reproduces": max(passed) - min(passed) <= 2,
    }


def render(env: dict, results: list[dict], args: argparse.Namespace) -> str:
    server = env.get("path") == "server"
    lines = [
        f"# Assistant benchmark: Venusta {env['app_version']}{' through a Venusta server' if server else ''}",
        "",
        f"{env['cpu']} · {env['memory_gb']} GB RAM · {env['gpu']} · {env['os']} · commit {env['commit']} · "
        f"prompt version {env['prompt_version']} · cases {env['cases_sha256']} · {args.runs} runs per model",
        "",
        "| Model | Pass rate (range) | Target | Turn time p50 | p95 | Model calls per case | JSON repairs per case | Tokens per case | Thresholds | Reproduces |",
        "|---|---|---|---|---|---|---|---|---|---|",
    ]
    for r in results:
        lines.append(
            f"| `{r['model']}` | {r['passed']:g} of {r['cases']} ({r['low']}–{r['high']}) | {r['target']:.0%} | "
            f"{r['p50'] / 1000:.1f} s | {r['p95'] / 1000:.1f} s | {r['calls']:.2f} | {r['repairs']:.2f} | {r['tokens']:,.0f} | "
            f"{'✅ met' if r['meets'] else '❌ missed'} | {'✅' if r['reproduces'] else '❌ runs differ by more than 2 cases'} |")
    lines += [
        "",
        "Turn time is one scored turn: every model call and tool call of that turn, measured at the API. "
        "The served model, its quantisation and the GPU decide it; a phone is slower.",
        "",
        ("Reproduce: `uv run bench/server_login.py`, then `uv run bench/run.py --server-session var/bench/server-session.json "
         "--models <the server's active model>`. The server's own model settings apply (bench/README.md)." if server else
         "Reproduce: `uv run bench/run.py` with LM Studio serving the models at `http://127.0.0.1:1234/v1` (bench/README.md)."),
        "",
    ]
    return "\n".join(lines)


if __name__ == "__main__":
    main()
