# ADR 0012: An internal tool server, with native tool calling on the server

| Field | Value |
|---|---|
| Status | Proposed |
| Version | Unreleased |
| Spike | [tool-definitions](../../.spikes/tool-definitions/README.md) |

**Decision:** Venusta has an internal tool server with the two operations of an MCP server: `listTools` and `callTool`. Each tool has a name, a description and a JSON argument schema. A server chat uses the model's native tool calling. The system prompt holds rules only, with no tools and no ledger data. The tools go in the engine's `tools` field, and the model's own chat template writes them after the system prompt. The ledger overview is the chat's first message. The model answers with a native tool call or with plain text.

**Reason:** The model reads the tools in the format it was trained on. The engine parses each tool call and its arguments, so a malformed reply stops where the model is served. The tools stay the same for the whole chat, so the engine keeps its cache of the prompt from one turn to the next.

## The prompt, from the top

| Order | Part | Written by | Changes when |
|---|---|---|---|
| 1 | System prompt: short, readable rules | Venusta | The user edits the prompt |
| 2 | Tools: name, description, argument schema | `listTools`, through the engine's `tools` field. The chat template places them | A new chat |
| 3 | Ledger overview, as the first user message | Venusta. The server never trims it | A new chat. Later changes come as `ledger_update` in a turn |
| 4 | The chat: user turns, tool calls, tool results, answers | One below another | Every turn |

## One turn

```text
 user turn ──▶ engine ──▶ native tool call (name, call_id, arguments)
                              │
                              ▼
               callTool ──▶ Finance tools (business rules, cards, Undo)
                              │
 tool result (function_call_output, same call_id) ──▶ engine ──▶ … ──▶ plain text
```

| Reply | Form | The app treats it as |
|---|---|---|
| Tool call | A native `function_call` item | A tool call |
| Text that ends with a question | Plain text | A question to the user |
| Any other text | Plain text | An answer |

## Switching between phone and server

The phone and the server have different tools, and the tools are fixed for a chat. A switch therefore starts a new, empty chat. If the chat has messages, the app asks first, because the messages and any unsaved cards are cleared.

## Boundaries

| Rule | How it is kept |
|---|---|
| Internal and Venusta-only | The tool server is code inside the Venusta app. It has no port and no transport |
| Tools run where the ledger is | The tools always run in Venusta on the phone. The server only sends their definitions to the engine |
| The model never saves | Unchanged (ADR 0007, ADR 0008) |
| Each tool checks its arguments | Unchanged. For example, an amount of 0 is refused |
| The server checks the tools | At most 32 tools and 32,000 characters. Each tool needs a unique name and a parameters schema. Only the name, description and parameters reach the engine |
| A tool result follows its call | When the server trims old turns, the history never starts with a tool result |

## Options considered

| Option | Why not chosen |
|---|---|
| The tools as text in the system prompt | The system prompt must stay short and readable |
| A tool list below the newest message, new on each turn | Not the trained format, and the model reads it as user text |
| A JSON reply shape enforced by a reply schema | Works (90 of 92 with the 12B), but it is not the model's own tool format. It stays for the phone until Nimbus AI supports native tools |
| A real MCP server with the official Kotlin SDK | A transport and a dependency with no gain inside one app |
| Android AppFunctions | It exposes functions to other apps' agents; the goal is internal only |

## Open points

| Point | State |
|---|---|
| Quality against the JSON reply shape | Measured: native calling passed 91, 89 and 90 of 92 with the 26B, 12B and E4B, against 88, 90 and 78 with the reply schema (`bench/results/1.0.0-server.md`). Shorter tool descriptions lowered the 12B to 85 and the E4B to 84 |
| The phone (Nimbus AI, LiteRT-LM) | Not built. Phone chats keep the JSON reply shape and the tool lines in the prompt |
