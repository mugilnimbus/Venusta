# Keystore timing

**Question:** how long does one row decrypt take when every row uses the Android Keystore key, as `LocalCipher` does, and how long with a software data key?

**Method:** a separate app (`com.venusta.spike.keystore`, no libraries) encrypts 1,000 payloads of 400 bytes (about one ledger record) with each key, then times 5 runs of 1,000 AES-GCM decrypts after 50 warm-up calls. The Keystore key is looked up for every call, like `LocalCipher`.

**Run:** build with `../../android/gradlew -p . :app:assembleDebug`, install the APK, open **Keystore timing**, and read logcat tag `KeystoreTiming`.

**Result** (Xiaomi 25010PN30G, Android 17):

| Operation | 1,000 rows | Per row |
|---|---|---|
| Keystore key, decrypt | 12.4 to 13.0 s | 12.4 to 13.0 ms |
| Keystore key, encrypt | 12.6 to 13.0 s | 12.6 to 13.0 ms |
| Software AES-256 data key, decrypt | 15 to 17 ms | 0.015 to 0.017 ms |

**What it means:** with one row per record and a Keystore call per row, a ledger of 5,000 entries needs about 63 s to load at every start, and the same again for the one-time move. A software data key is about 800 times faster.
