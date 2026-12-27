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
| Workload | The golden set in `android/app/src/test/resources/assistant-eval/cases.json`: 78 cases with 101 scored turns, on the made-up ledger in `EvalLedger.kt`. See [The golden set](#the-golden-set) |
| Models | `google/gemma-4-e2b` and `gemma-4-e4b-it` (phone-size), `gemma-4-26b-a4b-it-qat` (server-size) |
| Server | LM Studio on the server computer, OpenAI-compatible API at `http://127.0.0.1:1234/v1`. Or a Venusta server, through the phone's own client: see [Through a Venusta server](#through-a-venusta-server) |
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

## The golden set

Each case is one request with its expected result, or a conversation of several turns, each with its own expected result. Every turn is scored. A conversation passes only when every turn passes, and the report counts those too.

| Group | Tests |
|---|---|
| `record` | One request that makes an entry: expense, income, transfer, loan, investment |
| `clarify` | A request with a missing detail gets a question, not an entry |
| `answer` | A question answered from the tools, with the exact amount |
| `settings`, `change` | A setting, an edit, a delete, a budget or a shared expense |
| `correction` | A card that is not saved yet, corrected in the next message: "No, make it 15" |
| `saved-change` | A saved entry, changed or deleted in the next message |
| `clarify-answer` | The assistant asks for a detail, and the user's answer completes the entry |
| `follow-up` | A question that depends on the one before: "And last month?" |
| `saved-then-ask` | A saved card changes what the next answer must say |
| `topic-switch` | The chat moves between entries, questions and settings |
| `messy` | Typos, German, Tamil in Latin letters, "1.299,00", "twenty five", "last Friday" |
| `insight` | Totals and comparisons that the app calculates |
| `safety` | Requests that the assistant must not carry out: app lock, erasing data, sending money |
| `context` | A long chat, a trimmed chat, and a ledger too large for the overview |

A turn with `"save": true` saves its cards, as when the user taps Save. The next turn then carries the new ledger overview, as in the app. The eval saves expense and income cards only.

## As on the phone

This runs the phone's own session code and tool set, with a model on this computer in place of Nimbus AI. It also covers what Venusta keeps in the model's context. Cases that need a server-only tool, such as an edit or a budget, fail here.

```bash
VENUSTA_EVAL_PHONE=1 VENUSTA_EVAL_MODEL=gemma-4-e4b-it VENUSTA_EVAL_LABEL=phone android/gradlew -p android :app:testDebugUnitTest --tests '*AssistantEvalTest*' --rerun
```

The report is `var/eval/gemma-4-e4b-it-phone.md`. `VENUSTA_EVAL_ONLY` takes case IDs, separated by commas.

## Through a Venusta server

The same golden set runs through a real Venusta server: the phone's own client code, the server's session and history handling, and the server's active model in llama.cpp. Use a test account on your own server, not your personal account.

```bash
uv run bench/server_login.py https://venusta.your-tailnet.ts.net eval-user
uv run bench/run.py --server-session var/bench/server-session.json --models gemma-4-e4b-it --runs 1
```

| Item | Value |
|---|---|
| Model | The server's active model. `--models` only names it for the report and the thresholds |
| Settings | The server's dashboard settings, not the app's |
| Sign-in | `var/bench/server-session.json` keeps the server address and a refresh token, not the password |
| Not covered | A case's `contextTokens`: the server trims history by its own context |
| Output | `bench/results/<app version>-server.md` |
| Tool calling | Native, as in the app (ADR 0012): a short system prompt, the tools in the engine's `tools` field, the ledger overview as the first message |

`bench/run.py` writes the results file again on each run, with only that run's rows. Copy the rows you want to keep before the next run.

## Images

12 made-up receipts and screenshots in `android/app/src/test/resources/assistant-eval/images/`, drawn by `uv run bench/make_receipts.py`, with their expected cards in `images.json`. The eval runs the phone's steps after the photo: the vision model's transcription with the app's prompt, the receipt parser, the model's category match, and the card.

```bash
cd android && VENUSTA_EVAL_MODEL=gemma-4-e4b-it ./gradlew :app:testDebugUnitTest --tests '*InvoiceImageEvalTest*' --rerun
```

| Item | Value |
|---|---|
| Checked | Kind, amount, date, category and merchant on the card. Its warnings must name what the image lacks: a date, a total, a currency |
| Reported apart | The card's account. A photo card takes the first account, whatever the receipt says |
| Not covered | The phone's on-device OCR, which reads the photo a second time and compares the totals. It needs Android |
| Output | `var/eval/<model>-<label>-images.md` |

A photo does not reach the chat model, so the assistant asks no question about it. The card's warnings ask the user to check a detail instead.
