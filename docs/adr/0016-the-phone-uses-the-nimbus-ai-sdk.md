# ADR 0016: The phone uses the Nimbus AI SDK

| Field | Value |
|---|---|
| Status | Accepted |
| Version | Unreleased |
| Supersedes | The phone path of [ADR 0013](0013-one-llm-api-for-every-engine.md) and of [ADR 0014](0014-the-app-keeps-the-chat.md) |

**Decision:** Venusta reaches the model on the phone through the Nimbus AI SDK (`nimbus-ai-sdk`), which uses Binder, Android's connection between two apps. The server keeps the Responses API of ADR 0013.

**Reason:** Nimbus AI 2.0 has no local HTTP endpoint any more. Its [client contract](https://github.com/mugilnimbus/Nimbus_Mobile_AI_Runtime/blob/main/docs/API.md) is the only way to connect.

## What changed

| Part | Before | Now |
|---|---|---|
| Connection | HTTP on `127.0.0.1:8765` | The SDK, which also checks the signing key of Nimbus AI |
| Access | A token, renewed every 24 hours | The user allows Venusta once |
| Frozen or stopped Nimbus AI | Venusta checked, woke it and asked again | The SDK does it |
| The chat | Nimbus AI kept it and shortened it | Venusta sends all of it with each request, and shortens it |
| Sampling | A setting of Nimbus AI | Venusta asks for the likeliest word each time, so amounts and tool calls do not vary |
| Unencrypted traffic | Allowed to `127.0.0.1` | Never allowed in a release build |

## How a chat stays fast and fits

| Case | What Venusta does |
|---|---|
| Next message | Sends the same chat plus the new part, with the same conversation key. Nimbus AI then reads only the new part |
| The chat fills half of the context | Before the next question, empties the results of finished look-ups, and drops old balances, dates and internal checks. The questions, the replies, the cards and the look-up calls stay |
| Little room is left, or Nimbus AI answers `CONTEXT_EXCEEDED` | Drops the older half at once, look-ups first. Dropping a little each time would make Nimbus AI read the whole chat for each message |
| Nimbus AI may leave out old messages itself, from 2.0.0-beta.2 | The ledger overview goes with the instructions, which Nimbus AI always keeps. As the first message it would leave first |
| A message with a newer ledger overview may leave the chat | That overview replaces the one in the instructions, so the model never falls back to an older balance. Nimbus AI then reads the whole chat once, so this waits until the context is nearly full |
| A look-up result does not fit in the middle of a turn | The question of that turn and its tool calls stay |
| Switch to the server | The server gets the whole kept chat, as before |

## Why old look-ups are emptied

| Way | Result on the phone with Gemma 4 E4B |
|---|---|
| Keep every result until the context is full | "Which was my largest expense?" named an investment after two other questions, because the model repeated the shape of earlier look-ups. In an empty chat, it was right |
| Remove look-ups completely after each question | The model stopped looking things up in one of ten messages, and each question took about 7 s |
| Empty the results when the chat is half full | All ten messages were right, most in 3 s, and 7 s when the chat was cleaned |

Emptying alone was not enough in every chat, so three more rules hold:

| Rule | Reason |
|---|---|
| `find_activity` needs a `kind`, and each entry in a result names its kind | Without it, "largest" could mean a salary or an investment |
| The last checked reply counts as known while the records are the same | "How much does it cost?" may repeat an amount without a new look-up |
| The instructions say that "it" or "he" means the thing or person in the last reply | On the desktop question set, 83 of 101 turns passed with this line and 81 without it, in three runs each. The phone has fewer tools than the set needs, so 101 is not reachable |

Venusta still shortens the chat itself, because it can drop old look-ups first. Nimbus AI drops the oldest questions with everything that belongs to them.

## Options considered

| Option | Why not chosen |
|---|---|
| Stay on Nimbus AI 1.x | The two versions cannot be installed side by side, and 1.x gets no more work |
| Use the AIDL files without the SDK | Venusta would have to write the signature check, the event order and the reconnection again |
| Support 1.x and 2.0 | Two connections to test for one feature |

## Limits

| Limit | Effect |
|---|---|
| Nimbus AI 2.0 needs Android 15 | On an older phone, the assistant needs the server. The rest of Venusta still works from Android 8.0 |
| The SDK is in `android/third_party/maven` | A new SDK version is copied from its Nimbus AI release, after a check of its SHA-256 |
| The SDK of 2.0.0-beta.3 needs Nimbus AI 2.0.0-beta.2 or later | With an older one, the assistant asks for an update |
