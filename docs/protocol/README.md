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

## The upload file

`ledger_upload.json` holds one record of every kind, as the phone uploads it. All data in it is synthetic. It joins the two builds, so a change on one side fails a test:

| Test | Checks |
|---|---|
| `LedgerSyncFixtureTest` in the app | The app uploads exactly this file. A new kind of record must be added to it |
| `ServerDatabaseTest` in the server | The real server accepts every record of the file and returns it unchanged |

After an intended change in the app, write the file again, then run the server checks:

```bash
VENUSTA_WRITE_FIXTURES=1 android/gradlew -p android :app:testDebugUnitTest --tests '*LedgerSyncFixtureTest*'
```
