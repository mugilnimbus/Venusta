# ADR 0015: The assistant reads notes

| Field | Value |
|---|---|
| Status | Accepted |
| Version | Unreleased |
| Builds on | [ADR 0006](0006-ai-on-device-or-own-server.md) |

**Decision:** Tool results show the notes of entries, loans and bills to the model, on the phone and on the server.

**Reason:** The model runs only on the owner's phone or the owner's private server, so notes stay with the owner. Without them, the assistant could name a category but not what an expense was for.

| Rule | How it is enforced |
|---|---|
| Only what a question needs | A note goes with an entry that a tool returns. The ledger overview holds no notes |
| Small results | A note is on one line, at most 100 characters |
| The user's words only | Text that Venusta generates for reports, such as "Principal 96.52", is not sent as a note |
| A note cannot change the ledger | Every ledger change still waits on a card for the user's tap ([ADR 0008](0008-assistant-changes-with-undo.md)) |

## Limits

| Limit | Effect |
|---|---|
| Another member can write a note in a shared group | The model reads it when it looks up that expense. Basic settings change without a card, and have Undo |
| A note is cut at 100 characters | A search still looks at the first 120 characters |

This decision replaces the earlier rule that the model never sees notes.
