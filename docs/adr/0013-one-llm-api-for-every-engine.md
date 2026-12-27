# ADR 0013: One LLM API for every engine

| Field | Value |
|---|---|
| Status | Accepted. The phone path is superseded by [ADR 0016](0016-the-phone-uses-the-nimbus-ai-sdk.md) |
| Version | Unreleased |
| Supersedes | The phone path of [ADR 0012](0012-internal-tool-registry.md) (reply-schema tool calls) |

**Decision:** Venusta talks to every model engine through the OpenAI Responses API, with one client. Only the base URL and the token change between targets. Nimbus AI on the phone serves the same API at `http://127.0.0.1:8765/v1/responses`, with native tool calls.

**Reason:** A new or faster engine changes only the engine's side. Venusta keeps one tool loop, one reply parser and one set of request fields.

## Targets

| Target | Base URL | Token |
|---|---|---|
| This phone | `http://127.0.0.1:8765` (Nimbus AI) | Granted by the user in Nimbus AI |
| Your server | The server URL | The account's access token |

## The contract

| Field | Use |
|---|---|
| `model` | Optional. The target chooses its model when it is absent |
| `instructions` | The system prompt |
| `input` | Messages, `function_call` items and `function_call_output` items |
| `tools` | Function tools from `listTools` (ADR 0012) |
| `text.format` | Optional `json_schema` reply shape |
| `previous_response_id` | Continues a chat; the target keeps the history |
| `stream` | Server-sent events (SSE) with text deltas, tool calls and usage |
| `max_output_tokens`, `temperature`, `top_p` | Standard sampling fields |

## Boundaries

| Rule | How it is kept |
|---|---|
| Venusta sends no engine setting | MTP, backend, NPU, grammar and thinking budget are Nimbus AI settings |
| Each target picks its engine | Nimbus AI routes each request to an engine adapter by what the request needs |
| Tools run in Venusta | Unchanged (ADR 0012). The target returns tool calls; Venusta runs them |
| The model never saves | Unchanged (ADR 0007, ADR 0008) |

## Options considered

| Option | Why not chosen |
|---|---|
| Keep the Binder contract for the phone | A second protocol, and its signature permission blocks a release-signed Venusta from a debug Nimbus AI |
| Chat Completions for both targets | The server and its upstream engine already speak the Responses API. Nimbus AI keeps Chat Completions for other apps |
| Reply-schema tool calls on the phone | Not the model's trained tool format, and a second reply parser in Venusta |

## Evidence

Snapdragon 8 Elite phone · Nimbus AI with Gemma 4 E2B (NPU pack) and E4B (GPU) · `bench/responses_check.py` in Nimbus_Mobile_AI_Runtime

| Step | NPU (E2B) | GPU (E4B) |
|---|---|---|
| Native tool call, new chat | `add_expense`, 526 ms | `add_expense`, 8.2 s with model load |
| Tool result with `previous_response_id` | Ends the turn, 64 ms, 220 of 244 prompt tokens cached | Ends the turn, 292 ms, 216 of 233 cached |
| Next user message, streamed | `spending_summary` call, 294 ms | `spending_summary` call, 482 ms |
| Tool result, streamed answer | "You spent 312.40 EUR this month.", 292 ms | Same answer, 484 ms |
| Superseded `previous_response_id` | `404` | `404` |

| Check on the phone | Result |
|---|---|
| Venusta debug build to Nimbus AI debug build, different signing keys | Nimbus AI asked for access once; the first message gave an expense card from a native tool call |
| A follow-up in the same chat | Continued with `previous_response_id` and answered from a tool result |
| Venusta to the server with the new client | Not run on a live server. Covered by server route tests |
