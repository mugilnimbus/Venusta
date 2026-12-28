# Architecture decision records

One record for each major decision. A record is never edited to change its decision: a new record supersedes it.

| ADR | Decision | Version | Status |
|---|---|---|---|
| [0001](0001-android-app-with-encrypted-local-ledger.md) | Native Android app with an encrypted local ledger | 1.0.0 | Accepted |
| [0002](0002-kotlin-server-with-postgresql.md) | Kotlin server with PostgreSQL, run in Docker Compose | 1.0.0 | Accepted |
| [0003](0003-sync-change-log-last-writer-wins.md) | Sync through an ordered change log, last writer wins | 1.0.0 | Accepted |
| [0004](0004-private-network-and-token-sessions.md) | Private network access and hashed token sessions | 1.0.0 | Accepted |
| [0005](0005-backups-encrypted-with-a-separate-secret.md) | Backups are encrypted with a secret kept apart from the data | 1.0.0 | Accepted |
| [0006](0006-ai-on-device-or-own-server.md) | AI runs on the phone or on the owner's server only | 1.0.0 | Accepted |
| [0007](0007-assistant-prepares-entries.md) | Assistant prepares ledger entries; the user saves them | Unreleased | Accepted |
| [0008](0008-assistant-changes-with-undo.md) | Assistant changes the ledger and basic settings, with Undo | Unreleased | Accepted |
| [0009](0009-venusta-name-and-glass-design.md) | Venusta name and the glass design | Unreleased | Accepted |
| [0010](0010-double-entry-ledger-in-any-currency.md) | Double-entry ledger in any currency, saved one record at a time | Unreleased | Accepted |
| [0011](0011-sign-up-and-groups-across-servers.md) | Sign-up by invitation, and groups shared across servers | Unreleased | Accepted |
| [0012](0012-internal-tool-registry.md) | An internal tool server, with native tool calling on the server | Unreleased | Proposed |
| [0013](0013-one-llm-api-for-every-engine.md) | One LLM API for every engine | Unreleased | Accepted |
| [0014](0014-the-app-keeps-the-chat.md) | The app keeps the chat | Unreleased | Accepted |
| [0015](0015-the-assistant-reads-notes.md) | The assistant reads notes | Unreleased | Accepted |
| [0016](0016-the-phone-uses-the-nimbus-ai-sdk.md) | The phone uses the Nimbus AI SDK | Unreleased | Accepted |
| [0017](0017-postings-are-the-only-calculation.md) | Postings are the only money calculation | Unreleased | Accepted |
| [0018](0018-venusta-fills-in-the-charts.md) | Venusta fills in the charts | Unreleased | Accepted |
| [0019](0019-a-loan-is-three-choices.md) | A loan is three choices | Unreleased | Accepted |

The records hold product and architecture decisions, in build order: app, server, sync, network, backups, AI, assistant, design. Records 0001 to 0006 are recovered from the code and older notes, and the owner accepted them.
