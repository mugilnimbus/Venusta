# Building and development

Every command runs from the repository folder, `Venusta`.

## Build the app from source

Requirements: Git, JDK 17 or newer, and the Android SDK Platform 36 (from [Android Studio](https://developer.android.com/studio) or its command-line tools). Set `ANDROID_HOME` to the SDK folder. The phone needs Android 8.0 or later.

1. Clone the repository and go into it:

   ```bash
   git clone https://github.com/mugilnimbus/Venusta.git
   ```

   ```bash
   cd Venusta
   ```

2. Build the Venusta APK:

   ```bash
   android/gradlew -p android :app:assembleDebug
   ```

   On Windows:

   ```powershell
   android\gradlew.bat -p android :app:assembleDebug
   ```

3. Turn on **USB debugging** on the phone, connect it, and install the APK:

   ```bash
   adb install -r android/app/build/outputs/apk/debug/app-debug.apk
   ```

4. Open Venusta. In **Settings → Profile & accounts**, set your name, currency and accounts. In **Settings → Cycle & reminders**, set the day your month starts.

On Windows, this script builds the APK and writes it with its checksum to `var\dist\`:

```powershell
powershell -ExecutionPolicy Bypass -File android\scripts\build-apk.ps1 -NoVersionBump
```

Before an update, save an encrypted backup. Install the update over the existing app. Do not uninstall an app that holds your only records. An APK signed with a different key cannot update the existing app.

## On-device AI app

Venusta uses Nimbus AI through its local endpoint, so the two apps can have different signing keys. On the first assistant message, Nimbus AI asks you to allow Venusta. The [Nimbus AI release](https://github.com/mugilnimbus/Nimbus_Mobile_AI_Runtime/releases/latest) works with a debug build of Venusta. To build Nimbus AI from source too, these commands clone it next to the `Venusta` folder.

Clone Nimbus AI:

```bash
git clone https://github.com/mugilnimbus/Nimbus_Mobile_AI_Runtime.git ../Nimbus_Mobile_AI_Runtime
```

Build it:

```bash
../Nimbus_Mobile_AI_Runtime/gradlew -p ../Nimbus_Mobile_AI_Runtime :ai-runtime:assembleDebug
```

Install it:

```bash
adb install -r ../Nimbus_Mobile_AI_Runtime/ai-runtime/build/outputs/apk/debug/ai-runtime-debug.apk
```

## Dev app

The dev app is a debug build that installs beside the released app, with its own records and settings. Test a change there first. Venusta Dev talks only to Nimbus AI Dev, so install both.

Build Venusta Dev:

```bash
android/gradlew -p android :app:assembleDebug -Pdev
```

Install it:

```bash
adb install -r android/app/build/outputs/apk/debug/app-debug.apk
```

Build Nimbus AI Dev:

```bash
../Nimbus_Mobile_AI_Runtime/gradlew -p ../Nimbus_Mobile_AI_Runtime :ai-runtime:assembleDebug -Pdev
```

Install it:

```bash
adb install -r ../Nimbus_Mobile_AI_Runtime/ai-runtime/build/outputs/apk/debug/ai-runtime-debug.apk
```

| App | Package | Local endpoint port |
|---|---|---|
| Venusta Dev | `com.venusta.app.dev` | — |
| Nimbus AI Dev | `com.nimbus.ai.runtime.dev` | 8766 |

Nimbus AI Dev keeps its own model files, so it needs the storage for them a second time.

### Dev server

The dev app can use its own server, so tests never touch the live one. The dev server has its own containers (`venusta-dev`), port, database and secrets in `var/dev-server`. It shares only the model files with the live server, and only reads them.

The graphics cards may hold only one server's model. Stop the dev server when the tests are done, or the live server's AI may not load.

Build and start it:

```bash
uv run scripts/dev_server.py start
```

Print a registration code. In Venusta Dev, create an account with it at `http://127.0.0.1:18080`:

```bash
uv run scripts/dev_server.py invite
```

Stop it and keep its data:

```bash
uv run scripts/dev_server.py stop
```

Delete it with all its data:

```bash
uv run scripts/dev_server.py reset
```

### Device tests

Run them in Venusta Dev, with the phone unlocked. Do not use `connectedDebugAndroidTest`: it uninstalls the app afterwards.

Build the tests:

```bash
android/gradlew -p android :app:assembleDebugAndroidTest -Pdev
```

Install them:

```bash
adb install -r -t android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
```

Run them:

```bash
adb shell am instrument -w com.venusta.app.dev.test/androidx.test.runner.AndroidJUnitRunner
```

A test that needs Nimbus AI Dev or a signed-in server is skipped when that is missing.

## Repository layout

| Folder | Holds |
|---|---|
| `android/` | Venusta Android app (`com.venusta.app`), unit and device tests, Room schemas |
| `server/` | Ktor sync and inference API, PostgreSQL migrations, Docker and Tailscale files, `venusta.py` |
| `scripts/` | `setup.py`, which prepares a new computer, `check.py`, which runs every check, and `dev_server.py`, which runs a separate server for tests |
| `.github/` | Manual-start CI (Linux and Windows) and Dependabot updates |
| `docs/` | Requirements, architecture, API, decisions, security, guides, sync format fixtures |
| `bench/` | Assistant benchmark: runs the eval on each model and keeps the results |

Requirements: JDK 17 and Android SDK Platform 36 for `android/`; Docker and [uv](https://docs.astral.sh/uv/) for `server/`. The server checks use a JDK 17 container when the computer has no JDK 17.

## Checks and tools

Prepare a new computer (tools, Android SDK):

```bash
uv run scripts/setup.py
```

Run every check:

```bash
uv run scripts/check.py
```

Android unit tests, lint, debug APK and device test build:

```bash
uv run scripts/check.py --android
```

Server tests and jar:

```bash
uv run scripts/check.py --server
```

Documentation links:

```bash
uv run scripts/check.py --docs
```

Android unit tests only:

```bash
android/gradlew -p android :app:testDebugUnitTest --dependency-verification=strict
```

Architecture model check:

```bash
node docs/architecture/check.mjs
```

Assistant eval on one model, with thresholds:

```bash
VENUSTA_EVAL_MODEL=gemma-4-e4b-it android/gradlew -p android :app:testDebugUnitTest --tests '*AssistantEvalTest*' --rerun
```

Assistant benchmark on every model, with LM Studio at `127.0.0.1:1234`:

```bash
uv run bench/run.py
```

To run CI on GitHub, open the Actions tab, choose **CI**, then **Run workflow**.

[Requirements](REQUIREMENTS.md) · [Architecture and test strategy](ARCHITECTURE.md) · [API](API.md) · [Decision records](adr/README.md) · [Changelog](../CHANGELOG.md)

## Publish a release

| Step | Passes when |
|---|---|
| 1. [Dev app](#dev-app) | Every changed function works on a phone |
| 2. Beta | The signed beta works as an update over the last release |
| 3. Release | The same code, with the final version |

For a beta, set `versionName` to a beta version, such as `1.4.2-beta.1`, and describe the changes under `Unreleased` in `CHANGELOG.md`. Its tag, such as `v1.4.2-beta.1`, publishes a pre-release that GitHub does not offer as the latest version.

Pushing a version tag runs the [release workflow](../.github/workflows/release.yml). It runs the Android tests, builds the APK signed with the release key, and creates the GitHub Release with the APK, its checksum, and that version's section of `CHANGELOG.md`.

1. Set `versionName` and a higher `versionCode` in `android/app/build.gradle.kts`, set the same `version` in `server/server/build.gradle.kts`, and name the version's section in `CHANGELOG.md`. Commit and push.
2. Tag the commit and push the tag:

   ```bash
   git tag -a v1.5.0 -m "Venusta 1.5.0"
   ```

   ```bash
   git push origin v1.5.0
   ```

The workflow needs four repository secrets, set once: `VENUSTA_KEYSTORE_BASE64`, `VENUSTA_KEYSTORE_PASSWORD`, `VENUSTA_KEY_ALIAS` and `VENUSTA_KEY_PASSWORD`. Keep the keystore and its passwords in a password manager: an app signed with a lost key can never be updated.

## Troubleshooting

| Problem | What to check |
|---|---|
| `SDK location not found` | Set `ANDROID_HOME` to the Android SDK folder |
| `INSTALL_FAILED_USER_RESTRICTED` | Allow installs over USB on the phone, then tap **Install** on its prompt. On Xiaomi phones, turn on **Install via USB** in Developer options |
| The assistant says to turn on the local endpoint | Open Nimbus AI, then turn on **Local endpoint** |
| The assistant says Nimbus AI did not allow access | Send a message again, then tap **Allow** in the Nimbus AI dialog. To check access, open Nimbus AI and look at its list of apps |
