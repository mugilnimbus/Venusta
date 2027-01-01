# Venusta

**Can you track your money and ask an AI about it without your finances going to someone else's cloud?**

Venusta is an offline-first Android finance app. Your ledger stays on your phone, sync runs on a server you own, and AI runs on your phone or your own computer.

How it works: the app calculates every amount itself with exact integer money. The optional AI assistant reads those results through the app's own tools, so it can explain your finances but never invent them. It can add, edit or delete entries from chat or an invoice photo: each change waits on a card for your tap, and every change has Undo.


## Get started

Clone the repository:

```bash
git clone https://github.com/mugilnimbus/Venusta.git
```

Go into it:

```bash
cd Venusta
```

Every command in this README runs from this `Venusta` folder.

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
| + Personal server | The phone and your own computer | Sync across phones, shared groups, server AI | Your phone and your computer | [Personal server](#personal-server) |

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

Feature guide and metric definitions: [FEATURES.md](docs/FEATURES.md).

## How it works

![Venusta architecture](docs/images/architecture.svg)

The Venusta app owns the phone ledger and calculates every financial answer. Nimbus AI provides optional on-device inference through its Android SDK. For server use, the phone connects through Tailscale HTTPS to your server, which handles authenticated sync and optional inference. The [architecture page](docs/ARCHITECTURE.md) describes each part.

## Install the app

### On the phone

Download `venusta-<version>.apk` from the latest [GitHub Release](https://github.com/mugilnimbus/Venusta/releases/latest) on your phone and open it. Android asks you to allow installs from your browser or file app once. The phone needs Android 8.0 or later.

| File | What it is |
|---|---|
| `venusta-<version>.apk` | The app, signed with the Venusta release key |
| `venusta-<version>.apk.sha256` | Its SHA-256 checksum, to check that the download is complete and unchanged |

If your phone has a Venusta you built yourself, it is signed with a different key, so the release cannot update it. Save an encrypted backup in **Settings → Sync & backup**, uninstall the old app, install the release, and restore the backup.

To check the checksum on a computer, put both files in one folder and run:

```bash
sha256sum -c venusta-<version>.apk.sha256
```

To build the app yourself instead, see [Building and development](docs/DEVELOPMENT.md).

## Personal server

The server adds sync across phones, shared groups, encrypted server backups and optional server AI. It runs in Docker on your own computer. Phones reach it over Tailscale, a private network between your own devices.

### 1. Install the tools on the computer

| Tool | Windows | Linux |
|---|---|---|
| Docker | [Docker Desktop](https://docs.docker.com/desktop/setup/install/windows-install/) with WSL2 and Linux containers | [Docker Engine](https://docs.docker.com/engine/install/) with the Compose plugin; add your user to the `docker` group |
| Git | [Git for Windows](https://git-scm.com/downloads/win) | Your package manager, for example `sudo apt install git` |
| uv | [uv installer](https://docs.astral.sh/uv/getting-started/installation/) | [uv installer](https://docs.astral.sh/uv/getting-started/installation/) |
| Server AI (optional) | An NVIDIA GPU and its driver | An NVIDIA GPU, its driver and the [NVIDIA Container Toolkit](https://docs.nvidia.com/datacenter/cloud-native/container-toolkit/latest/install-guide.html) |

The server needs no Android SDK and no Java: setup builds it in a container when the computer has no JDK 17.

### 2. Set up Tailscale on the computer

1. Create a Tailscale account at the [Tailscale admin console](https://login.tailscale.com/admin/). Remember the sign-in provider: every phone signs in with the same one.
2. Install [Tailscale](https://tailscale.com/download) on the computer and sign in. On Linux:

   ```bash
   curl -fsSL https://tailscale.com/install.sh | sh
   ```

   ```bash
   sudo tailscale up
   ```

3. On Linux, let setup publish the server without `sudo`:

   ```bash
   sudo tailscale set --operator=$USER
   ```

4. In the admin console, under **DNS**, turn on **MagicDNS** and **HTTPS Certificates**. The computer's name appears in its certificate, so choose a name that reveals nothing private.

### 3. Set up and start the server

Setup asks each choice, shows a summary and changes nothing until you confirm. Run it once, and again only to change a choice:

```bash
uv run server/scripts/venusta.py setup --host-tailscale
```

Check that everything runs, and see the phone address:

```bash
uv run server/scripts/venusta.py status
```

### 4. Set up Tailscale on the phone

1. Install [Tailscale for Android](https://tailscale.com/download/android), accept Android's VPN request, and sign in with the same account as the computer.
2. Keep Tailscale connected while you use sync or server AI. No exit node is needed.
3. If **Private DNS** in Android settings names a provider, set it to **Off** or **Automatic**. Otherwise the phone cannot find the server's name.

### 5. Connect the phone

1. Open the owner dashboard on the computer:

   ```bash
   uv run server/scripts/venusta.py dashboard
   ```

2. Open **Create an enrollment QR**, choose an expiry and click **Create invitation**.
3. On the phone, open Venusta → **Settings → Sync & backup → Scan Venusta QR**, scan it and create your account.
4. On each other phone of yours, connect Tailscale and **Sign in** with the same account.

### Everyday server commands

Stop the server. Data, models and settings stay on disk:

```bash
uv run server/scripts/venusta.py stop
```

Start it again:

```bash
uv run server/scripts/venusta.py start
```

Show containers, API, server AI, address and backups:

```bash
uv run server/scripts/venusta.py status
```

Make a verified encrypted backup now:

```bash
uv run server/scripts/venusta.py backup
```

### Friends

| Who | How they join |
|---|---|
| A friend who only shares groups with you | Share your server in Tailscale, then show a group invitation QR. The friend gets a group account |
| A friend who wants a full account on your server | Share your server in Tailscale, then **Settings → Sync & backup → Invite a new user** |
| A friend with their own Venusta server | Share your server in Tailscale, then show a group invitation QR. Their phone stays on their own server and adds a group account on yours |

The [self-hosting guide](docs/SELF_HOSTING.md) has every option: server AI and models, the Tailscale container, backups and restore, [inviting friends](docs/SELF_HOSTING.md#6a-invite-friends-and-share-groups) and troubleshooting.

## On-device AI

The assistant can also run on the phone through the separate Nimbus AI app, version 2.0.0-beta.2 or later. Nimbus AI needs Android 15 or later.

1. Download `nimbus-ai-<version>.apk` 2.0.0-beta.2 or later from the [Nimbus AI releases](https://github.com/mugilnimbus/Nimbus_Mobile_AI_Runtime/releases) and install it.
2. In Nimbus AI, download a supported model that fits the phone's memory and storage.
3. In Venusta, open **Settings → Advanced options → AI assistant** and select **On device**.
4. Send the first message. Nimbus AI asks you once to allow Venusta; tap **Allow**.

Model downloads need the internet. Inference stays on the phone.

## Need to know

- The phone is the source of truth. Venusta works offline; sync sends queued changes when the server is reachable again.
- An open app pulls changes from other phones and group members every minute, and when you return to it. **Sync now** in Settings pulls at once.
- Server sync is not a backup of everything: chat history, models and app settings stay on the phone. Save an encrypted backup too.
- Venusta cannot recover a backup password. Store it in a password manager.
- A registration invitation works once. Create one for each new person. It is not your Tailscale key or the server admin key.
- A Venusta password needs 12 to 128 characters. It goes only to your own server.
- Signing in with another account replaces the ledger on that phone with the other account's records. Save a backup first if the phone holds records that exist nowhere else.
- The assistant can be wrong. Check important answers against Home and Reports. Every assistant change has Undo until you clear the chat.

## Security and privacy

- Ledger data stays on the phone unless you turn on sync or send assistant context to your own inference server.
- Tailscale protects transport. Sync is not end-to-end encrypted against the server owner.
- The assistant changes records only through cards you tap. It cannot change sign-in, server, sync, backup, app-lock or erase settings.
- Do not post financial data, backups, credentials, invitation codes or private addresses in GitHub issues.

Report a vulnerability as described in [SECURITY.md](docs/SECURITY.md).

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

- Version 2.0.0; see the [changelog](CHANGELOG.md). Update your server before you update the app. The [release APK](https://github.com/mugilnimbus/Venusta/releases/latest) is signed with the Venusta release key. An APK built from source is debug-signed, so it cannot update a release install, and a release cannot update it.
- On-device AI needs Nimbus AI 2.0.0-beta.2 or later, on Android 15 or later. Older versions of Nimbus AI do not work with this version of Venusta.
- The phone's AI model has a smaller tool set: it answers questions and adds entries. Changing or deleting a saved entry, a budget or a setting needs the server assistant or the app's own screens.
- Voice input uses your server's Whisper model when the assistant uses your server, and Android's on-device recognizer otherwise. On-device voice input needs Android 12 or later; on Android 12 the waveform moves less closely with the voice.
- After a quiet spell the server unloads its AI model. The next message waits about 15 seconds while it loads.
- Server setup is tested on Linux with Docker Engine. Windows with Docker Desktop is supported by the script but not yet tested with it.
- Server AI needs a compatible NVIDIA GPU.
- Open work is tracked in [GitHub Issues](https://github.com/mugilnimbus/Venusta/issues).

## Troubleshooting

| Problem | What to check |
|---|---|
| Android blocks the APK install | Allow installs from your browser or file app when Android asks |
| The release does not update the app | The installed app was built from source with another key: save a backup, uninstall, install the release, restore |
| The assistant says Nimbus AI is not installed or not authorized | Install Nimbus AI 2.0.0-beta.2 or later. In Nimbus AI, open **Apps** and check that Venusta is allowed. To allow it, send a message in Venusta and tap **Allow** |
| The server assistant fails after updating the app | Update the server: [self-hosting guide](docs/SELF_HOSTING.md) |
| Building the app | [Building and development, troubleshooting](docs/DEVELOPMENT.md#troubleshooting) |
| Server and phone problems | [Self-hosting guide, troubleshooting](docs/SELF_HOSTING.md#troubleshooting) |

## More

| Page | Covers |
|---|---|
| [Self-hosting guide](docs/SELF_HOSTING.md) | Every server option, backups, restore, server AI |
| [Feature guide](docs/FEATURES.md) | Every screen and metric |
| [Money model](docs/MONEY_MODEL.md) | Accounts, balances and currencies, defined once |
| [Building and development](docs/DEVELOPMENT.md) · [Releasing](docs/RELEASING.md) | Build from source, checks, benchmark, releases |
| [Requirements](docs/REQUIREMENTS.md) | What the product must do |
| [Architecture](docs/ARCHITECTURE.md) · [API](docs/API.md) · [Assistant tools](docs/ASSISTANT_TOOLS.md) · [Decisions](docs/adr/README.md) | How it is built |
| [Security](docs/SECURITY.md) | How your data is protected, and how to report a weakness |
| [Changelog](CHANGELOG.md) | What changed in each version |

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
