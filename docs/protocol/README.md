# Sync protocol fixtures

The phone and the server each define the JSON of the sync API in their own code: `android/app/src/main/java/com/venusta/app/data/SyncModels.kt` and `server/server/src/main/kotlin/com/venusta/server/Protocol.kt`. The files in `fixtures/` are the agreed format. A test in each build reads every fixture and checks two things:

| Check | Fails when |
|---|---|
| Strict read: no unknown fields | One side has a field that the other side does not have |
| Written again, with every field and every null | One side changed a field name, a type, or a default |

| Test | Build |
|---|---|
| `SyncContractTest` in `android/app/src/test/java/com/venusta/app/sync/` | `./gradlew :app:testDebugUnitTest` |
| `SyncContractTest` in `server/server/src/test/kotlin/com/venusta/server/` | `uv run scripts/check.py --server` |

To change the format, change the fixture first, then both sides, until both tests pass.
