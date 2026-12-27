# ADR 0014: The app keeps the chat

| Field | Value |
|---|---|
| Status | Accepted. How the phone gets the chat is superseded by [ADR 0016](0016-the-phone-uses-the-nimbus-ai-sdk.md) |
| Version | Unreleased |
| Builds on | [ADR 0013](0013-one-llm-api-for-every-engine.md) |

**Decision:** Venusta keeps the whole assistant chat itself, as Responses input items. On the same engine it continues with `previous_response_id`, so only new input is sent and the engine's prompt cache is used. When the engine changes (this phone and the server), or the engine has closed the chat, Venusta opens a new chat there with the whole conversation once. Only **Clear** starts an empty chat.

**Reason:** A switch between this phone and the server, or a new model in Nimbus AI, no longer loses the conversation. Each request stays small on the same engine.

## How a chat moves

| Event | What Venusta sends |
|---|---|
| Next message, same engine | The new input and `previous_response_id` |
| Switch between this phone and the server | A new chat: instructions, tools, the ledger overview, the kept chat, the new input |
| The engine answers `404` for `previous_response_id` (restart, expiry) | The same opening request, once |
| A new model in Nimbus AI | Nothing extra. Nimbus AI keeps the chat's history and the new model reads it once |
| **Clear** | Nothing kept. The next message opens an empty chat |

## What the chat holds

| Item | Kept as |
|---|---|
| User message | Its text; a photo is not sent again |
| Reply | Its text |
| Tool call and tool result | `function_call` and `function_call_output` |
| A tool call whose result never came | Left out of an opening request |
| Size | About 48,000 characters; the oldest whole exchanges drop first. Each engine trims further to fit its context |
| Size on this phone | What fits the context that Nimbus AI reports: the oldest look-ups drop first, then the oldest exchanges. The kept chat stays whole, so a switch back to the server carries all of it |

## Engine side

| Engine | Change |
|---|---|
| Nimbus AI | Only the opening ledger message is pinned; a carried chat compacts like any other history |
| Server | An opening request may carry earlier replies and tool turns, kept as history exchanges. Requests may be up to 256 KB |

## Options considered

| Option | Why not chosen |
|---|---|
| Send the whole chat in every request | More data per turn, and a larger change in both engines for the same result |
| A switch starts a new, empty chat | The earlier behaviour; the user loses the conversation |
| Each engine keeps the chat alone | The phone and the server share nothing, so a switch cannot continue |

## Limits

| Limit | Effect |
|---|---|
| The prompt cache belongs to one model | After a switch, the new model reads the whole chat once. Later turns use its cache |
| The chat lives in memory | Closing the app ends it, as before |
| The phone has fewer tools than the server | Tool calls to server-only tools stay in the history the phone reads |
