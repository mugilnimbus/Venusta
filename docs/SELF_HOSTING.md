# Self-hosting the Venusta server

Run your own server for Venusta synchronization, shared groups and optional AI assistance. Install the Android app as the [README](../README.md#install-the-app) describes.

Clone the repository and build the server on your computer using the steps below. Your database, credentials, models and backups remain local.

## Architecture

![Venusta system](images/architecture.svg)

Venusta owns the phone ledger and financial calculations. The optional Nimbus AI app runs models on the phone without this server. For server use, the phone connects through Tailscale HTTPS to the Finance API. PostgreSQL stores synchronized records, a backup service creates encrypted copies, and the owner dashboard controls optional server AI.

The backend uses Kotlin/JVM, Java 17 and Ktor/Netty. Gradle builds the server; Docker runs the API, PostgreSQL, backups, Tailscale and optional inference. The database and inference engine have no public host ports.

## 1. Prepare your computer

One script, `scripts/venusta.py`, sets up and runs the server on Windows and Linux.

| System | Status |
|---|---|
| Linux (Ubuntu, Docker Engine), Intel/AMD 64-bit | Tested: setup with server AI, status, backup, copy-backup, restore-drill, restore |
| Windows (Docker Desktop with WSL2), Intel/AMD 64-bit | Supported by the script; not yet tested with it |
| macOS, ARM | Not tested |

You do not need Android Studio, an Android SDK or Java. When the computer has no JDK 17, setup builds the server inside a pinned JDK 17 container.

Install these once:

| Tool | Windows | Linux |
|---|---|---|
| Docker | [Docker Desktop](https://docs.docker.com/desktop/setup/install/windows-install/): finish its WSL2 setup and select Linux containers | [Docker Engine](https://docs.docker.com/engine/install/) and its Compose plugin; add your user to the `docker` group |
| Git | [Git for Windows](https://git-scm.com/downloads/win) | Your package manager, for example `sudo apt install git` |
| uv | [uv installer](https://docs.astral.sh/uv/getting-started/installation/) | [uv installer](https://docs.astral.sh/uv/getting-started/installation/) |

Open a new terminal after installation and check:

```bash
git --version
uv --version
docker compose version
docker info --format '{{.OSType}}'
```

You should see versions for Git, uv and Docker Compose 2.30 or newer, and `linux`. If a command is missing, finish its installation and open a new terminal.

Keep the computer powered on, awake and connected to the internet while using phone sync or server AI. The first build downloads dependencies and images; allow time and disk space. AI models need additional memory and storage. Venusta still works on the phone when the server is offline.

## 2. Clone the server

In a terminal, go to a folder where you want to keep the server, then run:

```bash
git clone https://github.com/mugilnimbus/Venusta.git
cd Venusta/server
```

The folder holds `docker-compose.yml`, `gradlew`, `server` and `scripts`. Run the following commands from this `server` folder.

You do not need to edit the source. Keep this folder: it will hold your local configuration, models and backups.

## 3. Set up your own Tailscale network

Tailscale provides the private connection between your phone and server. It is separate from your Venusta login.

Choose one route for the server:

| Route | Setup option | Use it when | Network changes |
|---|---|---|---|
| **This computer's Tailscale** (recommended) | `--host-tailscale` | Tailscale is installed and signed in on this computer | Follows them: cable, Wi-Fi and new networks |
| Tailscale container | `--tailscale` | You do not want Tailscale installed on this computer | Can go offline for minutes after the computer changes network |

The container sits behind Docker's network address translation, so it cannot see when the computer changes network. This computer's own Tailscale sees each change and reconnects at once.

1. Open the [Tailscale admin console](https://login.tailscale.com/admin/) and sign in using your own account. Remember the email and sign-in provider.
2. If onboarding asks for a first device, install Tailscale on your phone using Step 5, then return here.
3. In **DNS**, enable **MagicDNS** and **HTTPS Certificates**. Read the certificate notice and use a non-sensitive server hostname.
4. For `--host-tailscale`: install [Tailscale](https://tailscale.com/download) on this computer and sign in. On Linux, run `sudo tailscale set --operator=$USER` once, so setup can publish the API without `sudo`.
5. For `--tailscale` only: under **Settings → Keys**, generate an auth key for the server. Leave **Reusable** and **Ephemeral** off. Setup asks for it using a hidden prompt. If device approval is enabled, approve the server after it joins.
6. Do not put an auth key in GitHub, screenshots, issues or the phone's Venusta login.

Each phone connecting to the server needs the Android Tailscale app. [Tailscale auth keys](https://tailscale.com/docs/features/access-control/auth-keys) · [HTTPS setup](https://tailscale.com/docs/how-to/set-up-https-certificates)

## 4. Build and start the server

On Windows, keep Docker Desktop running. From the `server` folder:

```bash
uv run scripts/venusta.py setup --host-tailscale
```

With the Tailscale container, run `setup --tailscale` instead and paste the auth key when prompted.

`--host-tailscale` publishes the API on HTTPS port 8599 of this computer's Tailscale name. Other `tailscale serve` entries stay as they are. To use another port, add `--https-port PORT`. Setup:

1. Checks Docker and, with `--inference`, that Docker can use the NVIDIA GPU.
2. Creates local credentials if they are missing.
3. Builds and tests the server.
4. Builds the Docker images and starts the services.
5. Waits for the API and prints the phone server address.

Reruns keep existing credentials and database volumes. Do not close the terminal while the first build runs.

On Linux with more than one Docker engine, add `--docker-context default` once; later commands use the same engine.

When setup finishes:

```bash
uv run scripts/venusta.py status
uv run scripts/venusta.py address
uv run scripts/venusta.py dashboard
```

The dashboard opens on your computer. Save your actual **Phone server address**, such as `https://my-pc.example.ts.net:8599`. Do not use this example, `localhost` or `127.0.0.1` on your phone.

**Checkpoint:** the API is ready, database/API/backup containers are running, and Tailscale reports a usable HTTPS address. A backup may need time to finish its first run. Optional inference is not expected yet.

The normal local API/dashboard port is 8080. If it is occupied, stop the conflicting program or set `FINANCE_API_PORT` in `.env`.

Keep `.env`, `.secrets/`, `data/` and `models/` private. They are not included in Git. The dashboard helper obtains a short-lived login link without printing it. Never send your admin key to phone users.

## 5. Connect Tailscale on the phone

1. Install [Tailscale for Android](https://tailscale.com/download/android).
2. Open it, tap **Get Started**, and accept Android's VPN configuration request.
3. Sign in using the same Tailscale account/provider as your server.
4. Turn the connection on and confirm that your server appears in the device list.
5. Keep Tailscale connected whenever using server sync or AI. No exit node is needed.
6. If Android **Private DNS** names a provider, such as `dns.adguard.com`, set it to **Off** or **Automatic**. Private DNS overrides Tailscale's DNS, so the phone cannot find the server's name. To keep a filtering DNS provider, add it as a global nameserver in the Tailscale admin console under **DNS** instead.

A friend's phone uses the friend's own Tailscale account. [Share your server](https://tailscale.com/kb/1084/sharing) with that account in the Tailscale admin console: **Machines → your server → Share**. The friend accepts the share in their Tailscale app. Never share your own Tailscale password or auth key. A Venusta invitation is needed next ([step 6a](#6a-invite-friends-and-share-groups)).

**Checkpoint:** open your actual server address followed by `/health/ready` in the phone browser. It should respond without a connection or certificate error. Never bypass a certificate warning. [Android instructions](https://tailscale.com/docs/install/android)

## 6. Install Finance and create an account

1. Install Venusta on the phone. The [README](../README.md#install-the-app) has the build and install commands.
2. On the computer dashboard, open **Create an enrollment QR**, choose an expiry and click **Create invitation**. The dashboard makes invitations only for the private HTTPS address from step 4.
3. On the phone, keep Tailscale connected. Open Finance → settings gear → **Sync & backup**.
4. Choose **Scan Venusta QR** and scan the invitation. Alternatively choose **Create account**, enter the **Server address** and **Registration invite code**.
5. Choose a **Username**, enter your **Name** and a **Password** of at least 12 characters, then tap **Create**.
6. Wait for **Account created and synced**. Existing users choose **Sign in**, not another new account.
7. For another phone belonging to you, connect Tailscale there and sign into the same Venusta account.

Use a separate one-use registration invitation for each new user. A Venusta registration invitation is not a Tailscale auth key and is not the server admin key.

**Checkpoint:** **Settings → Sync & backup** shows your name and **Up to date**.

## 6a. Invite friends and share groups

First, share your server with the friend's Tailscale account ([step 5](#5-connect-tailscale-on-the-phone)). Then choose the case that fits the friend:

| Friend | What they get on your server | Invitation to make |
|---|---|---|
| Wants only to share groups with you | A group account: only the groups they join | A group invitation |
| Wants their whole ledger synced and backed up on your server | A full account: sync, backups, server AI | A user invitation, then group invitations |
| Runs their own Venusta server | A group account on your server; their own records stay on their server | A group invitation |

A group lives on the server of the person who created it. Members on other servers reach it through their group account. [ADR 0011](adr/0011-sign-up-and-groups-across-servers.md) has the design.

**Share a group.**

1. Open **Groups → Create group**, enter a name and tap **Create**.
2. Open the group and tap **Invite**. It shows a one-use QR and **Copy code**.
3. On the friend's phone, open **Groups → Scan invite** and scan the QR.
   - Friend signed in to your server: the group joins at once.
   - Friend with no server, or signed in to another server: the phone shows **Join a group on another server**. The friend chooses a username and a password of 12 or more characters, then taps **Join**. This makes a group account on your server.
4. Either person taps **Add entry** in the group. **Paid by** starts as the person who adds it.
5. **Who owes whom** shows each balance. Tap **Settle** to record a repayment.

**Give a friend a full account.** Open **Settings → Sync & backup → Invite a new user**. The friend scans the QR with **Scan Venusta QR** and creates an account, as in [step 6](#6-install-finance-and-create-an-account).

**Leave a group server.** **Settings → Sync & backup → Group servers → Leave** signs out of that server and removes its groups from the phone. The groups stay on that server.

A group account cannot sync personal records, create groups, invite users or use server AI. It is never the server owner. The dashboard user list shows each account.

**Checkpoint:** both phones show the same entries and balances within a minute.

## 7. Optional server AI

Skip this section if you only need sync. Server AI currently uses the CUDA inference image and requires a compatible NVIDIA GPU, drivers and working Docker GPU support. It is not a CPU-only or AMD/Apple GPU setup. See [NVIDIA container guidance](https://docs.nvidia.com/datacenter/cloud-native/container-toolkit/latest/install-guide.html).

1. Open the dashboard → **Models and inference → Model library**.
2. Choose a supported model and select **Download model**, or add a local file with `add-model` (step 3). The suggested model is Gemma 4 E4B (`google/gemma-4-E4B-it-qat-q4_0-gguf:Q4_0`), the default for server AI. It has the best measured quality for its speed: see [Assistant results](../README.md#assistant-results). Wait for the download to complete. Model licenses and provider access requirements apply.
3. From the `server` folder, enable inference:

```bash
uv run scripts/venusta.py setup --host-tailscale --inference
```

On Linux, setup stops with the fix-it steps when Docker cannot reach the GPU. A `.gguf` file already on the computer joins the model library without a copy:

```bash
uv run scripts/venusta.py add-model /path/to/model.gguf
```

4. In the dashboard select/activate the downloaded model and wait until it loads. Service startup alone does not mean a model is ready.
5. On the signed-in phone, open **Settings → Advanced options → AI assistant → Private server**.
6. Tap **Test private inference** and wait for **Ready**. Ask a simple balance question and compare it with Home.

The model unloads after 5 minutes without a request, which frees GPU memory. The next request loads it again: about 2 s for a small model, about 16 s for a 26B model on two 12 GB GPUs. Change the time in the dashboard: **Unload after idle**; 0 keeps the model loaded.

No model file is bundled in Git. You do not need the separate Nimbus AI app for this server path. Alternatively, install Nimbus AI for on-device AI and skip server inference entirely.

## Everyday commands

Run from the `server` folder:

| Task | Command |
|---|---|
| Containers, API, server AI, address, backups | `uv run scripts/venusta.py status` |
| Open the owner dashboard | `uv run scripts/venusta.py dashboard` |
| Print the phone server address | `uv run scripts/venusta.py address` |
| Make a verified encrypted backup now | `uv run scripts/venusta.py backup` |
| Copy the latest backup off this computer | `uv run scripts/venusta.py copy-backup --to /path/to/private/folder` |
| Test the latest backup in a throwaway database | `uv run scripts/venusta.py restore-drill` |
| Replace the live database with a backup | `uv run scripts/venusta.py restore --from data/backups/venusta-….dump.gpg` |
| Stop or start the containers | `docker compose stop` · `docker compose start` |
| Read logs | `docker compose logs --tail 100 finance-api` |

Use your own private destination for copied backups. `stop` and `start` act on existing containers; use setup to create or rebuild them. Do not post unredacted logs.

## Backups and updates

Backups run daily by default and keep 30 days under `data/backups/`. Export copies to separate private storage and keep the backup passphrase separately. Losing the passphrase makes encrypted backups unusable. Save encrypted backups from Finance too: server backups do not cover phone-only records, local chat, models or Tailscale identity.

`restore-drill` tests a backup in an isolated temporary database. It does not change the live database.

### Restore the live database

Use this only when the live server data is lost or damaged. Phones keep their own records and sync again after the restore. Changes that reached the server after the backup are lost from the server.

| Step | What happens |
|---|---|
| 1. Run `uv run scripts/venusta.py restore --from <file>` | Checks the file and its `.sha256` checksum. Without `--from`, uses the latest verified backup |
| 2. Type `RESTORE` | Any other answer stops, and nothing changes |
| 3. Safety backup | Saves a verified backup of the live database first. If it fails, nothing is restored |
| 4. Restore | Stops the API, then replaces the database in one transaction. If the restore fails, the database stays as it was |
| 5. Start | Starts the API and prints the number of users, groups and changes |

The backup passphrase in `.secrets/` must be the one that encrypted the file. Keep the safety backup until the phones have synced and you have checked the data.

Before an update, read version changes, create/export a backup, then from a clean source checkout:

```bash
git pull --ff-only
uv run scripts/venusta.py setup --host-tailscale
```

Include `--inference` if you use server AI. If Git reports local changes, stop and resolve them without overwriting local configuration. Keep `.env`, `.secrets/`, `data/`, `models/` and Docker volumes. Do not blindly downgrade after a schema migration.

Never use `docker compose down -v` or volume pruning for routine cleanup: these can erase your database and Tailscale identity.

## Security and privacy

- Public source does not make your running server public. Access still requires your Tailscale network and Venusta authentication.
- Tailscale protects transport. Sync is not end-to-end encrypted against the server owner, who can access server-side records.
- The dashboard and `/metrics` answer only your own Tailscale login (`OWNER_TAILSCALE_LOGIN`, set by `setup --host-tailscale` or `setup --tailscale`). Friends you share the server with get `404`. Database and model-engine ports are internal; do not enable router forwarding or Tailscale Funnel.
- A friend with a group account sees only the groups they joined. Sharing the server in Tailscale lets the friend's device reach the server address, nothing more.
- Protect the computer's storage, user account and backups. Docker/root administrators can access mounted secrets.
- The assistant reads records and prepares changes. A new, edited or deleted record waits on a card until you tap it; basic display settings change at once. Every assistant change has Undo in the chat until the chat is cleared. Sign-in, server, sync, backup, app-lock and erase settings stay with you. Verify important answers against app reports.
- Never commit credentials, database/model files, phone/server backups, personal documents or local working notes.
- Public issues must contain no personal finances, usernames, tokens, invitation codes or private addresses. If the repository offers **Security → Report a vulnerability**, use it for sensitive reports; otherwise request a private reporting channel without posting exploit details.
- Setup/build success is not proof of security, phone connectivity, GPU compatibility or a successful restore. Check the relevant behavior on your own deployment.

## Troubleshooting

| Problem | What to check |
|---|---|
| Docker cannot connect | Windows: start Docker Desktop and choose Linux containers. Linux: start the `docker` service. |
| Docker permission denied (Linux) | `sudo usermod -aG docker $USER`, then log out and back in. |
| Image pull fails with `docker-credential-desktop` not found | `~/.docker/config.json` still names Docker Desktop's credential helper after Docker Desktop was removed. Delete the `"credsStore": "desktop"` line. |
| First build fails | Read the first build error; check internet access, disk space and dependency downloads. Do not delete server data. |
| Private HTTPS not ready | Tailscale account, device approval, MagicDNS and HTTPS certificates. Rerun setup after correcting settings. |
| Phone cannot connect | Phone Tailscale VPN connected, correct account/access and actual HTTPS server address; keep the computer awake. |
| Valid access token required | Sign into Venusta; do not substitute the admin key. |
| Model unavailable | GPU support, inference enabled, completed download and a selected model. Opening the assistant starts loading the selected model; wait until it loads. |
| Sync error | Review server/app status and preserve records; do not clear data as a workaround. |
| A change from another phone does not appear | An open app pulls every minute and when it returns to the screen. Tap **Settings → Sync & backup → Sync now** to pull at once. |

## Local development

From the `server` folder: source is in `server/`; Docker configuration is in `infrastructure/` and `docker-compose.yml`. `Application.kt` handles HTTP routes and database operations, `ServerConfig.kt` loads validated configuration, and `Protocol.kt` defines request/response payloads. Inference and owner model controls remain separate modules. Session settings accept 5–240 idle minutes and 1–8 sessions per user; invalid numbers or empty secret files stop startup with a configuration error.

To test and build without starting containers:

```bash
./gradlew :server:test :server:buildFatJar --dependency-verification=strict
```

This needs JDK 17. On Windows use `gradlew.bat`.

This repository does not include GitHub publishing or audit workflows. A source push does not restart anyone's server. Third-party dependencies and models retain their respective licenses.
