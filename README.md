# Venusta

**Can you track your money and ask an AI about it without your finances going to someone else's cloud?**

Venusta is an offline-first Android finance app. Your ledger stays on your phone, sync runs on a server you own, and AI runs on your phone or your own computer.

How it works: the app calculates every amount itself with exact integer money. The optional AI assistant reads those results through the app's own tools, so it can explain your finances but never invent them. It can add, edit or delete entries from chat or an invoice photo: each change waits on a card for your tap, and every change has Undo.

```bash
git clone https://github.com/mugilnimbus/Venusta.git
```

## Names

| Item | Name |
|---|---|
| App | Venusta (`com.venusta.app`) |
| On-device AI app | Nimbus AI (`com.nimbus.ai.runtime`), from [Nimbus_Mobile_AI_Runtime](https://github.com/mugilnimbus/Nimbus_Mobile_AI_Runtime) |
| This repository | [mugilnimbus/Venusta](https://github.com/mugilnimbus/Venusta) |
| Backup files | `.venustabackup` |

## Choose how to use Venusta

Each level adds only devices you trust.

| Level | You need | You get | Your data lives on | Setup |
|---|---|---|---|---|
| Ledger only | An Android phone | Full finance tracking, offline | Your phone | [Install the app](#install-the-app) |
| + On-device AI | The phone and Nimbus AI | An AI assistant that runs on the phone | Your phone | [On-device AI](#on-device-ai) |
| + Personal server | The phone and your own computer | Sync across phones, shared groups, server AI | Your phone and your computer | [Self-hosting guide](docs/SELF_HOSTING.md) |

## What it does

- Track income, expenses and accounts with a custom monthly cycle.
- Manage budgets, loans, credit cards, scheduled payments and subscriptions.
- Split shared expenses in groups, and settle up.
- Track investments with return on investment and multiple on invested capital.
- Scan an invoice and allocate its lines to categories.
- Read reports in cash-flow and economic views, and export CSV.
- Save encrypted backups to the phone, or share them to OneDrive, Google Drive or another app.
- Ask the assistant about your records, or tell it to add, change or delete an entry. Nothing changes until you tap the card.
- Speak instead of typing: tap the microphone and your words appear live in the message bar, recognised on the phone.
- Move around with one glass dock: swipe it to change section, swipe up to ask the assistant.
- Choose Night or Pearl, and a glow colour: Venus (default), Aurora, Purple, Emerald, Ocean or Sunset.

Feature guide and metric definitions: [FINANCE_FEATURES.md](docs/FINANCE_FEATURES.md).

## How it works

![Venusta architecture](docs/images/architecture.svg)

The Venusta app owns the phone ledger and calculates every financial answer. Nimbus AI provides optional on-device inference through a Binder interface. For server use, the phone connects through Tailscale HTTPS to your server, which handles authenticated sync and optional inference. The [architecture page](docs/ARCHITECTURE.md) describes each part.

## Install the app

### Download

Download `venusta-<version>.apk` from the latest [GitHub Release](https://github.com/mugilnimbus/Venusta/releases/latest) on your phone and open it. Android asks you to allow installs from your browser or file app once. The phone needs Android 8.0 or later.

| File | What it is |
|---|---|
| `venusta-<version>.apk` | The app, signed with the Venusta release key |
| `venusta-<version>.apk.sha256` | Its SHA-256 checksum, to check that the download is complete and unchanged |

To check the checksum on a computer, put both files in one folder and run `sha256sum -c venusta-<version>.apk.sha256`.

If your phone has a Venusta you built yourself, it is signed with a different key, so the release cannot update it. Save an encrypted backup in **Settings → Sync & backup**, uninstall the old app, install the release, and restore the backup.

### Build from source

The Nimbus AI contract package the app builds against is included in `android/third_party/`.

Requirements: Git, JDK 17 or newer, and the Android SDK Platform 36 (from [Android Studio](https://developer.android.com/studio) or its command-line tools). Set `ANDROID_HOME` to the SDK folder. The phone needs Android 8.0 or later.

1. Clone the repository:

   ```bash
   git clone https://github.com/mugilnimbus/Venusta.git
   ```

2. Build the Venusta APK:

   ```bash
   cd Venusta/android
   ./gradlew :app:assembleDebug
   ```

3. Turn on **USB debugging** on the phone, connect it, and install the APK:

   ```bash
   adb install -r app/build/outputs/apk/debug/app-debug.apk
   ```

4. Open Venusta. In **Settings → Profile & accounts**, set your name, currency and accounts. In **Settings → Cycle & reminders**, set the day your month starts.

On Windows, use `gradlew.bat` in place of `./gradlew`, or run `android\scripts\build-apk.ps1 -NoVersionBump`. It writes the APK and its checksum to `var\dist\`.

Before an update, save an encrypted backup. Install the update over the existing app. Do not uninstall an app that holds your only records. An APK signed with a different key cannot update the existing app.

### Publish a release

Pushing a version tag runs the [release workflow](.github/workflows/release.yml). It runs the Android tests, builds the APK signed with the release key, and creates the GitHub Release with the APK, its checksum, and that version's section of `CHANGELOG.md`.

1. Set `versionName` and a higher `versionCode` in `android/app/build.gradle.kts`, and name the version's section in `CHANGELOG.md`. Commit and push.
2. Tag the commit and push the tag:

   ```bash
   git tag -a v1.2.1 -m "Venusta 1.2.1"
   git push origin v1.2.1
   ```

The workflow needs four repository secrets, set once: `VENUSTA_KEYSTORE_BASE64`, `VENUSTA_KEYSTORE_PASSWORD`, `VENUSTA_KEY_ALIAS` and `VENUSTA_KEY_PASSWORD`. Keep the keystore and its passwords in a password manager: an app signed with a lost key can never be updated.

## On-device AI

1. Build and install Nimbus AI on the same computer that built Venusta. The assistant connects only to a Nimbus AI that is signed with the same key:

   ```bash
   cd Nimbus_Mobile_AI_Runtime
   ./gradlew :ai-runtime:assembleDebug
   adb install -r ai-runtime/build/outputs/apk/debug/ai-runtime-debug.apk
   ```

2. In Nimbus AI, download a supported model that fits the phone's memory and storage.
3. In Venusta, open **Settings → Advanced options → AI assistant** and select **On device**.
4. Ask a question, and compare the answer with Home or Reports.

Model downloads need the internet. Inference stays on the phone.

## Personal server

The server adds sync, shared groups, encrypted server backups and optional server AI. It runs in Docker on your own computer and connects to phones through Tailscale. The short version, from the `server` folder:

```bash
uv run scripts/venusta.py setup --host-tailscale
uv run scripts/venusta.py status
uv run scripts/venusta.py dashboard
```

Then create an invitation in the dashboard, and choose **Settings → Sync & backup → Scan Venusta QR** on the phone. The [self-hosting guide](docs/SELF_HOSTING.md) has every step, the prerequisites, server AI, backups and troubleshooting.

| Who | How they join |
|---|---|
| You, on all your phones | The dashboard invitation QR, then **Sign in** on each other phone |
| A friend who only shares groups with you | Share your server in Tailscale, then show a group invitation QR. The friend gets a group account |
| A friend who wants a full account on your server | Share your server in Tailscale, then **Settings → Sync & backup → Invite a new user** |
| A friend with their own Venusta server | Share your server in Tailscale, then show a group invitation QR. Their phone stays on their own server and adds a group account on yours |

[Invite friends and share groups](docs/SELF_HOSTING.md#6a-invite-friends-and-share-groups) has the steps.

## Need to know

- The phone is the source of truth. Venusta works offline; sync sends queued changes when the server is reachable again.
- An open app pulls changes from other phones and group members every minute, and when you return to it. **Sync now** in Settings pulls at once.
- Server sync is not a backup of everything: chat history, models and app settings stay on the phone. Save an encrypted backup too.
- Venusta cannot recover a backup password. Store it in a password manager.
- A registration invitation works once. Create one for each new person. It is not your Tailscale key or the server admin key.
- A Venusta password needs 12 to 128 characters. It goes only to your own server.
- Signing in with another account replaces the ledger on that phone with the other account's records. Save a backup first if the phone holds records that exist nowhere else.
- The assistant can be wrong. Check important answers against Home and Reports. Every assistant change has Undo until you clear the chat.
- On Xiaomi phones, `adb install` needs **Install via USB** in Developer options, and a tap on **Install** on the phone.

## Security and privacy

- Ledger data stays on the phone unless you turn on sync or send assistant context to your own inference server.
- Tailscale protects transport. Sync is not end-to-end encrypted against the server owner.
- The assistant changes records only through cards you tap. It cannot change sign-in, server, sync, backup, app-lock or erase settings.
- Do not post financial data, backups, credentials, invitation codes or private addresses in GitHub issues.

Report a vulnerability as described in [SECURITY.md](docs/SECURITY.md).

## Development

| Folder | Holds |
|---|---|
| `android/` | Venusta Android app (`com.venusta.app`), unit and device tests, Room schemas |
| `server/` | Ktor sync and inference API, PostgreSQL migrations, Docker and Tailscale files, `venusta.py` |
| `scripts/` | `setup.py`, which prepares a new computer, and `check.py`, which runs every check |
| `.github/` | Manual-start CI (Linux and Windows) and Dependabot updates |
| `docs/` | Requirements, architecture, API, decisions, security, guides, sync format fixtures |
| `bench/` | Assistant benchmark: runs the eval on each model and keeps the results |

Requirements: JDK 17 and Android SDK Platform 36 for `android/`; Docker and [uv](https://docs.astral.sh/uv/) for `server/`. The server checks use a JDK 17 container when the computer has no JDK 17.

| Task | Command |
|---|---|
| Prepare a new computer (tools, Android SDK) | `uv run scripts/setup.py` |
| Run every check | `uv run scripts/check.py` |
| Android unit tests, lint, debug APK and device test build | `uv run scripts/check.py --android` |
| Server tests and jar | `uv run scripts/check.py --server` |
| Documentation links | `uv run scripts/check.py --docs` |
| Android unit tests only | `cd android && ./gradlew :app:testDebugUnitTest --dependency-verification=strict` |
| Server setup (Windows or Linux) | `cd server && uv run scripts/venusta.py setup --host-tailscale` |
| Architecture model check | `node docs/architecture/check.mjs` |
| Assistant eval on one model, with thresholds | `cd android && VENUSTA_EVAL_MODEL=gemma-4-e4b-it ./gradlew :app:testDebugUnitTest --tests '*AssistantEvalTest*' --rerun` |
| Assistant benchmark on every model | `uv run bench/run.py` (LM Studio at `127.0.0.1:1234`) |
| Run CI on GitHub | Actions tab, **CI**, **Run workflow** |

[Requirements](docs/REQUIREMENTS.md) · [Architecture and test strategy](docs/ARCHITECTURE.md) · [API](docs/API.md) · [Decision records](docs/adr/README.md) · [Changelog](CHANGELOG.md)

## Assistant results

Two benchmarks were run: first through LM Studio, then through a Venusta server with llama.cpp, which is how the server assistant runs now.

### Through a Venusta server (llama.cpp)

i7-13700K · 2× RTX 3080 Ti · llama.cpp · Venusta 1.0.0 · 92 scored turns · thinking on, budget 2,048 tokens · native tool calling · 3 runs

| Model | Pass rate | Turn time p50 | p95 | Tokens per case | Thresholds |
|---|---|---|---|---|---|
| Gemma 4 26B A4B (QAT Q4_0) | 87 to 91 of 92 | 2.7 to 3.0 s | 7.3 to 9.5 s | 6,243 to 7,159 | ✅ met in all 3 runs |
| Gemma 4 12B (QAT Q4_0) | 84 to 89 of 92 | 4.0 to 4.4 s | 11.3 to 12.3 s | 6,295 to 7,223 | ✅ met in all 3 runs |
| Gemma 4 E4B (Q4_K_M) | 84 to 90 of 92 | 2.4 to 2.6 s | 5.5 to 6.8 s | 5,995 to 6,892 | ✅ met in all 3 runs |

With thinking off, the 26B passed 81 of 92 at 1.1 s a turn. Thinking is on by default. The same file compares the older JSON-prompt and reply-schema formats.

The full table, method and environment are in [bench/results/1.0.0-server.md](bench/results/1.0.0-server.md).

### Through LM Studio

i7-13700K · 2× RTX 3080 Ti · LM Studio · Venusta 1.0.0 · 37 golden cases · thinking off · 3 runs

| Model | Pass rate | Turn time p50 | p95 | JSON repairs per case | Tokens per case | Thresholds |
|---|---|---|---|---|---|---|
| `gemma-4-e4b-it` | 34 of 37 | 1.7 s | 5.2 s | 0.08 | 4,133 | ✅ met |
| `gemma-4-26b-a4b-it-qat` | 34 of 37 | 4.0 s | 6.7 s | 0.00 | 3,935 | ❌ missed: pass rate below 93% |
| `google/gemma-4-e2b` | 17 to 20 of 37 | 1.8 s | 7.1 s | 0.11 | 5,320 | ❌ missed: pass rate |

With thinking on and 1,200 output tokens, one run of `google/gemma-4-e2b` passed 32 of 37 and met its thresholds, at about twice the model time of `gemma-4-e4b-it`.

Gemma 4 E4B is the default server model. On the phone, Venusta uses the model that is active in Nimbus AI: Gemma 4 E2B or E4B. In Automatic mode, the assistant uses the server when it is available.

The full table, method and environment are in [bench/results/1.0.0.md](bench/results/1.0.0.md). [bench/README.md](bench/README.md) has the plan and the command.

## Status and limitations

- Version 1.2.1; see the [changelog](CHANGELOG.md). The [release APK](https://github.com/mugilnimbus/Venusta/releases/latest) is signed with the Venusta release key. An APK built from source is debug-signed, so it cannot update a release install, and a release cannot update it.
- The phone's AI model has a smaller tool set: it answers questions and adds entries. Changing or deleting a saved entry, a budget or a setting needs the server assistant or the app's own screens.
- Voice input uses your server's Whisper model when the assistant uses your server, and Android's on-device recognizer otherwise. On-device voice input needs Android 12 or later; on Android 12 the waveform moves less closely with the voice.
- After a quiet spell the server unloads its AI model. The next message waits about 15 seconds while it loads.
- Server setup is tested on Linux with Docker Engine. Windows with Docker Desktop is supported by the script but not yet tested with it.
- Server AI needs a compatible NVIDIA GPU.
- Open work is tracked in [GitHub Issues](https://github.com/mugilnimbus/Venusta/issues).

## Troubleshooting

| Problem | What to check |
|---|---|
| Gradle cannot find `com.nimbus.mobile:nimbus-ai-contract` | Check that `android/third_party/maven/` is complete (`git status`); [third_party/README.md](android/third_party/README.md) explains how to update it |
| `SDK location not found` | Set `ANDROID_HOME` to the Android SDK folder |
| `INSTALL_FAILED_USER_RESTRICTED` | Allow installs over USB on the phone, then tap **Install** on its prompt |
| The assistant says Nimbus AI is not installed or not authorized | Build both apps on the same computer, so they share a signing key |
| Server and phone problems | [Self-hosting guide, troubleshooting](docs/SELF_HOSTING.md#troubleshooting) |

## Credits

| Used | For | License |
|---|---|---|
| Kotlin, Jetpack Compose, Room | Android app | Apache-2.0 |
| Ktor | Server API | Apache-2.0 |
| PostgreSQL | Server database | PostgreSQL License |
| Tailscale | Private network between phone and server | BSD-3-Clause |
| llama.cpp | Server inference | MIT |
| ML Kit | On-device text recognition and QR scanning | ML Kit Terms |
| CameraX | Camera for invoice and QR scanning | Apache-2.0 |
| ZXing | QR code creation | Apache-2.0 |
| argon2-jvm | Password hashing on the server | LGPL-3.0 |
| Venus image [PIA00271](https://science.nasa.gov/photojournal/venus-computer-simulated-global-view-of-the-northern-hemisphere/), NASA/JPL Magellan | App icon (`branding/make_icons.py`) | NASA media, no copyright; no NASA endorsement implied |

## License

[Apache-2.0](LICENSE).
