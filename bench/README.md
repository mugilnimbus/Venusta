# Assistant benchmark

Measures the Venusta assistant on each model that the app can use: how often it gets a request right, how long a turn takes, and how many tokens it uses. It drives the app's own turn runner, tools and prompt through the assistant eval (`android/app/src/test/java/com/venusta/app/eval/`), so the numbers describe the app, not the model alone.

## What can limit the assistant

| Part | What can limit it | Measured by |
|---|---|---|
| The model | Wrong tool, wrong amount, a question instead of an entry | Pass rate |
| The JSON protocol | A reply that needs a repair turn: one more model call | JSON repairs per case |
| The tool loop | Many tool calls before the answer | Model calls per case |
| The context | Long tool results and ledger overview | Tokens per case |
| The GPU | Time to generate each reply | Turn time p50 and p95 |

## Plan

| Item | Value |
|---|---|
| Workload | The 32 golden cases in `android/app/src/test/resources/assistant-eval/cases.json`, on the made-up ledger in `EvalLedger.kt` |
| Models | `google/gemma-4-e2b` and `gemma-4-e4b-it` (phone-size), `gemma-4-26b-a4b-it-qat` (server-size) |
| Server | LM Studio on the server computer, OpenAI-compatible API at `http://127.0.0.1:1234/v1` |
| Warm-up | One case per model before the measured runs, so model load time is not counted |
| Runs | 3 for each model. The table shows the median, and the range for the pass rate |
| Targets | The eval thresholds in `android/app/src/test/resources/assistant-eval/thresholds.json` (AI-11) |
| Tolerance | Runs of one model agree within 2 cases on the pass rate |
| Quiet machine | No other model loaded and no other GPU work during a run |

## Run it

```bash
uv run bench/run.py
uv run bench/run.py --models gemma-4-e4b-it --runs 1
```

| Output | Holds |
|---|---|
| `var/bench/<run id>/` | Each eval report and the environment, not in git |
| `bench/results/<app version>.md` | The results table, the environment and the command |
