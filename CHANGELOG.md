# Changelog

Each version lists what was added, changed, fixed and removed.

## Unreleased

**Breaking for AI on this phone:** Venusta now needs Nimbus AI 2.0 (2.0.0-beta.2 or later), which needs Android 15. Update both apps. The server assistant and everything else work as before.

### Added

- Charts in the chat. Ask for a bar, line or pie chart of your spending, income, balances, loans or investments, such as "Show my spending this month by category as a pie chart", or of numbers that you type. Venusta takes the values from your records. You can save a chart to Pictures/Venusta (Android 10 or later).
- A photo that you send to the assistant now shows in the chat. Tap a photo or a chart to open it on the whole screen, and pinch to zoom. The small button in its corner saves it to the gallery.
- **Add → Scan an invoice** lists every photo that you scanned before, there or in the chat, with its shop, date and total. Tap one to open, save or delete it. For a PDF, the list keeps the first page.
- **Accounts** filter in Activity and Reports. Choose one or several accounts. Activity then lists only their entries. A report counts only their money: a transfer to an account that you did not choose is money out, and a transfer between two chosen accounts counts as nothing.
- Scanned photos are encrypted in the private storage of Venusta, where the gallery and other apps cannot see them. They stay until you delete them or erase the app data. A backup does not hold them.
- More kinds of loans. Choose Friend or family, Pay back once, Personal loan, Car loan, Mortgage, Credit card debt, or Buy now, pay later, and Venusta fills in the usual terms. New repayment plans: equal principal, interest-only, and EMI with a large last payment.
- **More options** for a loan: flat rate, how the lender counts days, unpaid interest that is added to the loan, rate changes, and fees.
- Each loan is an account. Tap it on Home to see what is owed, every entry, and the whole payment plan.
- One account for each friend. Money you give and get back goes on it, and it shows who owes whom. It is not spending or income.

### Changed

- A photo from the chat or from **Add → Scan an invoice** is no longer attached to the entry, and never goes to your server. The entry keeps what was read from it: shop, date, items, total and payment method. Photos of earlier entries stay. To keep a photo with an entry, add it yourself with **Attach image or file**.
- The page of an entry shows its amount and its facts, without long explanations. A loan and a loan payment also show what is owed today.
- The pages of **Scan an invoice** use the same rows as the other forms, and show a message only when something needs your attention.
- Update the server before the app, and update every phone. An older server refuses the new loan plans, and an older app cannot read them.
- A loan payment that the assistant records now pays the interest first, and then the loan.
- A monthly payment that does not cover the interest is refused, with the smallest payment that works.

- Venusta connects to Nimbus AI through its SDK instead of a local network address. If you allowed Venusta in Nimbus AI before, it stays allowed.
- On this phone, a message with several entries is answered faster, because the model no longer reads the whole chat again.
- The server assistant can also use several tools for one message at once, for example for two charts. Update both the app and the server; an older app or server works as before.
- When a chat on this phone gets too long for the model, Venusta drops its older half and keeps your newest balances. They also stay when Nimbus AI leaves out old messages itself. The app and the server still have the whole chat.
- The assistant on this phone keeps its chat short: once it is half full, what old look-ups returned is removed. Your messages, the replies and the cards stay.
- When Nimbus AI cannot answer, the assistant says why and what to do, for example that the phone is too hot or has too little free memory.
- A release build no longer allows any unencrypted connection.
- An expense or income without a named account goes to the main bank account.
- A card that you corrected and saved in the editor also offers **Undo**.
- A change that Venusta refuses, for example in a locked month, keeps the card or the editor open.
- The app and the server are split into components with clear limits, and unused parts are gone. Your records do not change.
- Every amount now comes from one double-entry calculation: balances, statements, Home, Reports and the assistant. With accounts in one currency your figures stay the same, except for the cases under **Fixed**.
- Money in another currency has its own figures. Home, Reports, reminders and the assistant show €1,165.00 and ₹49,500.00 next to each other and never convert or add them. Budgets count spending in your home currency.
- An entry between two currencies has its own exchange rate. For a transfer, a shared expense, a settlement, a loan payment or an investment through an account in another currency, enter the amount that really left or arrived, or the rate; one fills in the other. The details of the entry show the rate.
- A repayment or shared entry with a future date changes the debt on its date, together with the money.
- The opening balance of an account without a start date is part of the balance before the first month of its statement, not a line in it.
- A report and its CSV file hold one currency, which you choose at the top of **Reports**.

### Removed

- The editor for the assistant's instructions in **Advanced options**. The assistant always uses the instructions that come with the app.
- **Exchange rates** in **Settings → Profile & accounts**, and the rates you entered there. Totals are no longer converted, so nothing needs them.

### Fixed

- When the server cannot load its model, for example because its graphics memory is in use, the assistant now says so. Before, it said "still loading" after two minutes. Update both the app and the server.
- **Erase all**, **Sign out** and deleting the account now wait for a sync that is running. Before, its last answer could bring entries back, or show you as signed in.
- After your server could not be reached for a while, a new entry could wait for hours before it synced, unless Venusta stayed open. It now syncs at once.
- In the statement of an account, entries of the same day were in the reverse order.
- Overdue loan payments under **This cycle** could add up to more than what is owed, when the balance from the lender was newer than an unpaid date.
- Editing a payment that was made before you added the loan took the money from the account again.
- For a loan without a due date left, the payment form suggested one month of interest. It now suggests the interest of the exact days, like the rest of the app. For a custom plan, it also fills in everything that is still owed.
- For a custom repayment larger than what is owed, the payment form suggested a total that its parts did not add up to. It now suggests what is owed.
- When you ask about one person, bill, investment or group, the assistant gets the one with exactly that name. Before, a question about "A" could be answered with the loan of Sam.
- Amounts in an account abroad were shown with your home currency, for example ₹500 as €500, and added to the totals one to one. Each amount now shows the currency of its account.
- A shared expense that you paid only for others was missing in Reports. It now shows as money paid, not as spending.
- **Account out** counted a settlement that you paid by card. It now counts only money that left your own accounts.
- After you added or changed an account, new entries started with that account. They now start with your first account.
- The details of a loan and of a repayment showed a wrong change to Personal. Borrowed or repaid principal does not change it; only interest does.
- A greeting such as "Hi" made the model answer twice, and its internal check put your words into the chat a second time. A greeting now gets one reply, and no check repeats your words. An answer whose amounts all match your records is not checked again either, so it comes faster.
- Asked what you spent, the assistant could answer with the money that left your accounts, which leaves out your share of a group expense. It now gets only the spending total.
- The assistant put an entry under the wrong account when one account's name is part of another's, such as Bank and India bank, and a group expense that someone else paid under your account. The account now comes from the entry itself.
- A photo entry in a locked month was reported as saved, although it was not. Venusta now says so.
- When the assistant changed a transfer between two currencies, the amount received was lost. It now stays, and the amounts of such a transfer change only in its editor.
- After other questions, "Which was my largest expense?" could name an investment. A search for the largest entry must now say which kind it means, and each result names the kind of its entries.
- A follow-up such as "How much does it cost?" could be answered with an unrelated amount or "I couldn't check that amount". The assistant may now repeat its last checked reply while your records are the same.
- After a long chat on your server, a switch to this phone failed with "The runtime could not complete the request" until you cleared the chat. Venusta now carries over the part of the chat that fits the phone. The server still gets the whole chat when you switch back.
- **Move account to Trash**, **Delete permanently now** and **Erase everything** stopped with a database error before the phone data was erased. They now erase it.
- An erase also removes the assistant chat. It stayed on the phone before.
- **Earlier versions** of an entry was always empty. It now shows what each edit replaced.
- After a sign-in on a new phone, a shared group could miss expenses and settlements that were added before the group last changed, such as when a member joined. They were still on the server. To get them back on a phone that misses them, sign out and sign in again.
- A group that you made and deleted before it synced left "changes could not sync: you are no longer in that group" in **Sync & backup** for good. The message no longer appears, and it goes away on a phone that already shows it.
- **Sync & backup** could stay on "Syncing…" with **Sync now** off, although the sync had finished.
- When the phone had stopped the app three times, the server refused the assistant with "Close an existing inference session before opening another" for up to 30 minutes. It now closes your longest unused chat instead. Update the server to get this.
- On this phone, a message with two entries, such as "8 on coffee and 23.50 on groceries", could show only the first card. Each entry now gets its card.
- On this phone, an answer that stops at its length limit says that it is not complete. A receipt that is too long for one model reply is read with the phone's own text recognition, instead of losing its last lines without a message.
- On a server that was restored from a backup, the permanent deletion of a person who shares a group could fail with a server error. It now works. Update the server to get this.

## 1.5.0

### Fixed

- The assistant could state a wrong total from memory, for example one that still counted an entry you had undone. An amount that is in neither your question, the current overview nor a look-up is now looked up first. If the AI still does not look it up, Venusta says that it could not check the amount.
- When a model put its tool request in a code block, repeated it, or cut it off, the chat could show the raw request. Venusta now runs the request or asks the model to repair it.
- "Numbers checked against your records" compares whole numbers. It accepted 60 when the records held 160. An answer without a number no longer shows it.
- Screen readers say the name of each box on the entry forms, such as "Amount in EUR". The amount and most detail boxes had no name.

## 1.4.1

### Fixed

- After an update from 1.3.0 or earlier, the assistant could show a raw tool request, such as `{"type":"tool_call"`, instead of an answer. Venusta kept the old default instructions as if you had written them. It now uses the current ones, and keeps only instructions that you edited.
- The server reports its real version. It always said 1.0.0. Run `uv run server/scripts/venusta.py setup` to see the new one.

## 1.4.0

Update your server first: `git pull --ff-only`, then `uv run server/scripts/venusta.py setup`. A chat that you move to a 1.3.0 server cannot keep its conversation.

On-device AI needs [Nimbus AI](https://github.com/mugilnimbus/Nimbus_Mobile_AI_Runtime/releases) 1.1.0 or later. Install 1.2.0 so that Venusta can wake it when Android has frozen it.

### Changed

- The assistant keeps the conversation when you switch between this phone and your server, change the location in Settings, or Nimbus AI loads another model. Venusta keeps the chat and opens it on the new place with the whole conversation ([ADR 0014](docs/adr/0014-the-app-keeps-the-chat.md)). Only **Clear** starts an empty chat.
- The assistant reads the notes of your entries, loans and bills, on this phone and on your server. It can say what an expense was for ([ADR 0015](docs/adr/0015-the-assistant-reads-notes.md)).
- The server accepts an opening request that carries earlier replies and tool turns, up to 256 KB.
- Invoice scanning reads up to 100 PDF pages (was 3). A longer PDF is read as its first 99 pages and its last.
- An invoice with more than 200 items, the most one entry can hold, joins the last items into one line per category. The server used to refuse such an entry.
- A total that is missing, or that only one of two reads could find, must be confirmed in the review before the invoice is saved.
- Nine new expense categories: Eating out, Alcohol, Household, Personal care, Subscriptions, Education, Kids, Pets and Gifts. Food now means groceries.
- When the AI finds no category that fits, on an invoice or in the chat, Venusta asks at once: add the new category, or choose an existing one. Nothing is saved before the answer. An accepted category is then offered everywhere.
- A till receipt with member prices is read as the amount paid. A reduction printed under an item comes off that item, and "Total (without saving)" is no longer taken as the total.
- An item sold by weight keeps its name ("Bananas loose") when the weight and price are on the next line.
- The screen stays on while an invoice is read or the assistant answers.
- With local vision AI, the phone's own text recognition always reads the invoice too, in the Scan screen as well as in the chat.
- Venusta sends Nimbus AI an upright, smaller copy of the photo, so a photo over 12 MB can be read.

### Fixed

- A chat that the engine closed (a restart or an expiry) opens again with its conversation, instead of failing the message.
- On this phone, a timeout or an unreachable Nimbus AI now says so, instead of naming the server.
- A message no longer fails with "took too long" when Android has frozen Nimbus AI in the background, which can happen as soon as Venusta opens. Venusta checks before each message, and again while an answer stays silent, and wakes Nimbus AI when it does not answer.
- On this phone, the assistant sizes tool results to the context Nimbus AI gives each chat, and asks Nimbus AI to hold back only its own reply limit, so a chat fills more slowly.
- The first message after Nimbus AI is updated or restarted no longer fails with "isn't answering". Venusta starts Nimbus AI's endpoint and opens the chat again with the whole conversation.
- Home, the activity list, investments and the monthly cycle move to the new day by themselves. An app left open or in the background overnight kept showing yesterday's date and totals.
- The chat header shows a readable model name, such as Gemma 4 E4B.
- Back while an invoice is being read no longer leaves the app unresponsive.
- On some phones, Android froze Nimbus AI again right after Venusta woke it, so a scan could take minutes. Venusta now wakes it without opening a Nimbus AI screen. This needs the Nimbus AI version with the wake service; with an older one, Venusta wakes it as before.
- When the phone closes Nimbus AI while it works on a message, as it can when memory runs short, Venusta starts it and asks again once. The message used to fail with "The model stream ended before completion".
- A receipt time that text recognition reads with a letter, such as "1l:05", is read as 11:05.
- The assistant finds your biggest expense. It could only see the ten newest entries, and guessed.
- The assistant answers "How much did I spend this month?" when the phone's model sends the month and exact dates together. It used to ask you for the dates.
- The assistant asks when a loan will be repaid, instead of failing with "exceeded the safe tool-call limit".
- The assistant no longer turns a loan around, such as "A owes you" when you owe A.
- The assistant finds the balance of an account that it first looked up as a credit card. It used to say that the account does not exist.
- "Paid back 100 to A" is a loan payment. The assistant could take the person for one of your accounts.
- The assistant asks for a missing amount. The phone's model could put a made-up amount on the card.
- "Split with Alex" includes you in the split. The phone's model could leave you out.
- The assistant finds loan due dates and next payments more often, and tells borrowed from lent money better.
- A scan is no longer lost when Android closes Venusta while the camera or the file picker is open.
- A scan that was stopped by locking the phone continues after unlocking.
- An American invoice (`Austin TX`, `USD`) reads 12/08/2026 as 8 December, and a European, British or Indian one as 12 August. The review asks only when the invoice does not say.
- A tilted, sideways or upside-down invoice photo is turned upright before it is read. Prices used to move to the wrong item.
- A long receipt is read in overlapping pieces, so its small print stays sharp.
- Spaces that text recognition puts inside dates and amounts, Indian and Swiss thousands, and a tax letter after the price (`1,29 A`) are read correctly.
- Street, page and card numbers, and the net amount, are no longer taken as items.
- A photo over 5 MB is attached to its entry as a smaller copy. It used to be left out.
- An invoice with a discount can be saved. The discount is spread over the items, with a note.
- Categories for long invoices are matched in parts of 20 items, with an enforced reply format. The suggestions of a long invoice used to be lost when the reply was cut off.

## 1.3.0

Update your server first: `git pull --ff-only`, then `uv run server/scripts/venusta.py setup`. The 1.3.0 app names server chats in a way that a 1.2.3 server does not know, so its server assistant fails until the server is updated. A 1.2.3 app keeps working with the new server.

On-device AI needs [Nimbus AI 1.1.0](https://github.com/mugilnimbus/Nimbus_Mobile_AI_Runtime/releases) or later.

### Added

- The assistant uses one OpenAI Responses client for this phone and for your server ([ADR 0013](docs/adr/0013-one-llm-api-for-every-engine.md)). Only the address and the token change, so a better engine in Nimbus AI or on the server needs no Venusta update.
- On this phone, the assistant uses native tool calls through Nimbus AI's local endpoint. On the first message, Nimbus AI asks you to allow Venusta. Venusta and Nimbus AI no longer need the same signing key.
- The server accepts standard Responses chats: `previous_response_id`, and `DELETE /v1/responses/{id}`. App version 1.2.3 and earlier keep working with the server.
- `venusta.py start` and `venusta.py stop` bring the server up and down. Stop includes the server AI, speech and Tailscale containers, which `docker compose stop` left running.

### Fixed

- Every command in the README and the self-hosting guide runs from the repository folder, one command per copyable block.

### Changed

- The assistant settings no longer set the model, context, sampling, multi-token prediction or thinking. Nimbus AI and the server dashboard set them, where the model runs.
- The README covers installing the app, the server and Tailscale. Building from source, checks and releases moved to [Building and development](docs/DEVELOPMENT.md).

### Removed

- The Nimbus AI Binder client, its contract package in `android/third_party/`, and the reply-schema format for the phone's assistant.

## 1.2.3

Version 1.2.2 was skipped; 1.2.3 follows 1.2.1.

### Added

- Voice input can use your server: a Whisper large-v3-turbo speech service runs beside the server AI on your GPU, and the assistant's microphone uses it whenever the assistant uses your server. Audio goes only to your server and is never stored. Setup downloads the speech model with server AI.
- **Edit** on every change card except deletes: it opens the record's normal editor with the proposed values.

### Fixed

- During long dictation on the phone, earlier words could disappear from the message bar when Android's recognizer restarted its preview. They are now kept, and the text above the waveform scrolls to the newest words.

## 1.2.1

The first version published as a GitHub Release. It holds every 1.2.0 change.

### Added

- A signed APK on GitHub Releases, with its SHA-256 checksum. Pushing a version tag builds, tests, signs and publishes it.
- The README shows the server benchmark (llama.cpp, native tool calling, Gemma 4 26B, 12B and E4B) beside the LM Studio one.

### Fixed

- A build on a new computer stopped at dependency verification: four library metadata files had no recorded checksum.

## 1.2.0

### Added

- The app is named Venusta, with a new icon from NASA's Magellan image of Venus.
- A new look: frosted glass over a soft glow, in Night (dark) or Pearl (light), with six glow colours. Venus gold is the default.
- One glass dock replaces the tab bar and the floating buttons. Tap its left button for sections, swipe it to change section, tap or swipe up for the assistant, and use its camera and plus buttons to add entries. Settings hides the dock. The dock and the chat bar float over the screen, so content scrolls behind them, and they glow in your glow colour. The screen redraws only when something changes, so the display follows the phone's refresh-rate setting. On phones with adaptive refresh (Android 15 and later), Venusta asks for about 30 Hz in the assistant chat, 60 Hz for normal changes and the highest rate while scrolling.
- Add an expense or income from the assistant chat, for example "Spent 250 on lunch from Cash". The assistant prepares a card; nothing is saved until you tap Save.
- Money borrowed or lent in the assistant chat, for example "Got 400 from A, repay in 6 months", becomes a loan card, not income.
- After you save an entry from the chat, the chat says what was saved and where, with an Edit button that opens it.
- The assistant starts each chat with a short ledger overview: accounts and balances, loans, investments, groups and categories, all calculated by the app.
- Attach an invoice photo in the assistant chat. Finance reads it, shows the entry on a card, and opens the full review when any detail is uncertain.
- Invoice photos are read twice, by the vision model and by OCR, when the AI runtime is installed. The card shows when both reads found the same total.
- One message can hold several entries ("tea 2 and cake 4"); each gets its own card.
- Assistant cards for transfers, loan payments, investments, shared expenses, settlements, scheduled payments and budgets.
- Edit or delete any saved entry from the chat. The card shows each field as it is and as it will be; a delete is red and needs a tap.
- The assistant changes basic settings at once: name, currency, colour, light or dark mode, month start day, receipt scanner and Home panels. Security settings stay in Settings.
- Undo for every assistant change, kept with the chat message until the chat is cleared. Undo refuses when the record was changed again since.
- A saved entry shows in the chat as a card read from the ledger, with Edit.
- A ring in the chat header shows how full the model's context is; tap it for the session telemetry. Settings can hide it.
- The Venusta logo on the Home header, and a one-colour notification icon.
- Save an encrypted backup straight to the phone's storage with **Save to phone**, or share it to OneDrive, Google Drive or another app.
- `scripts/check.py` runs every check: Android unit tests, lint and APK, server tests and jar, documentation links.
- `docs/ARCHITECTURE.md` (main parts, runtime, test strategy) and `docs/API.md` (every server operation and who may call it).
- The self-hosting guide shows how to share expenses in a group.
- `server/scripts/venusta.py` sets up and runs the server on Windows and Linux: `setup`, `status`, `address`, `dashboard`, `add-model`, `backup`, `copy-backup`, `restore-drill`. It builds the server in a JDK 17 container when the computer has no JDK 17.
- The server AI model leaves the GPU after 2 idle minutes: the server stops the model worker, so the engine holds no GPU memory. The next request loads it again. Setup or the dashboard setting **Unload after idle** changes the time, and 0 keeps it loaded.
- `venusta.py restore` replaces the live server database with a backup. It asks you to type RESTORE, saves a safety backup first, and restores in one transaction, so a failed restore changes nothing.
- `scripts/setup.py` prepares a new computer for development: it checks git and JDK 17, finds the Android SDK, and publishes the Nimbus AI contract.
- CI on Linux and Windows that you start from the GitHub Actions tab, and monthly Dependabot updates for Gradle, Docker and GitHub Actions.
- The architecture model (`docs/architecture/index.html`): every part, line, journey and data item, with a checker.
- Requirements as user stories with Given/When/Then acceptance criteria, and decision records 0001 to 0009 for the product and architecture decisions.
- A double-entry ledger (ADR 0010): accounts in any currency, transfers between currencies with the amount received, monthly totals for each account, opening balances from a tracking start date, balance checks against a statement, month locks, edit history for each record, and a monthly statement for each account.
- Share a group with a friend on your server or on their own server (ADR 0011). A friend with no account on the group's server scans the group QR and makes a group-only account there. Their own records stay on their phone and their own server. **Settings → Sync & backup → Group servers** lists these servers, with **Leave**.
- The self-hosting guide explains the three ways to invite a friend, and how to share the server in Tailscale.
- The dashboard shows server health: requests, errors and p95 time for sign-in, sync and server AI, and the backup state. `/metrics` gives the same numbers in Prometheus format, and `venusta.py status` prints them.
- A missed server backup shows in the dashboard and as a notification on the server owner's phone.
- Every server response has a request ID. The phone shows it for a server error, and the server logs carry it.
- The assistant keeps an encrypted trace of each turn on the phone: model, prompt version, settings, tools, tokens, time, and whether you saved, undid or corrected the result. Clearing the chat deletes it. Settings shows tokens per turn and the correction rate.
- The assistant eval has pass thresholds for each model; a run that misses one fails. `bench/run.py` runs it on every model and writes the results.
- JSON fixtures in `docs/protocol/` that the phone and server tests both read, so the two sides cannot drift apart.
- The assistant eval scores conversations: corrections, follow-up questions, answers to the assistant's questions, saved entries, topic changes, typos, other languages and refused requests. 71 cases, 92 scored turns.
- The assistant eval can run through a real Venusta server with the phone's own client (`bench/server_login.py`, `bench/run.py --server-session`).
- `docs/ASSISTANT_TOOLS.md` lists every assistant tool, its arguments, what Venusta checks and the error codes.
- An image eval reads 12 made-up receipts and screenshots with the phone's own transcription prompt, parser and category match, and checks the card and its warnings.
- `venusta.py setup --host-tailscale` serves the API through the computer's own Tailscale on HTTPS port 8599 (`--https-port` to change it). It follows network changes; the Tailscale container can go offline for minutes after the computer changes from cable to Wi-Fi.
- The self-hosting guide explains that Android Private DNS blocks Tailscale names, and how to keep a filtering DNS provider.
- Guided server setup. `setup` asks each choice: phone access, server AI, GPU, model, thinking, idle time and backup days. It shows a summary before it changes anything. An option gives each choice for scripts.
- Setup downloads Gemma 4 E4B, 12B or 26B A4B and checks each file against its SHA-256 checksum. A stopped download continues. Only GGUF model files work.
- Setup pulls and starts only the containers that you choose. Without server AI, no inference image is pulled. Without the Tailscale container, no Tailscale image is pulled.
- With two or more GPUs, setup asks whether the server model splits across all GPUs or uses one.
- The owner dashboard's **Server setup** plans changes that need Docker, and says what each change does. Setup applies the plan.
- The dashboard asks before it changes the model or the engine settings, and says what the change does.
- Thinking for the server model: on or off, in setup or the dashboard. It is on by default. A separate thinking budget (2048 tokens) limits the thinking; the answer limit stays 384 tokens.
- Thinking for the phone model: **Thinking on this phone** in the assistant settings.
- Server chats use the model's native tool calling. The system prompt holds rules only; the tools go to the model engine, which writes them in the model's own format; the ledger overview is the chat's first message.
- Phone chats send a JSON schema of the assistant's three replies (tool call, final, clarification). Nimbus AI writes only replies of that shape. A tool call can name only a tool of the chat's tool set.
- The assistant opens as an aurora ripple from the message bar and folds back into it on close. A light travels around the message bar while the assistant listens or thinks, and swells with your voice.
- While the assistant works, the chat shows what it is doing: **Loading the model**, **Thinking**, **Searching your entries**, **Preparing the entry** or **Writing**. This replaces the fixed "Working privately".
- When your server has unloaded its model after a quiet spell, the assistant waits for it to load and then answers, instead of asking you to try again.
- Voice input in the assistant chat. Tap the microphone and speak: the words appear live in the message bar, and you edit and send them. A live waveform follows your voice syllable by syllable. Speech is recognised on the phone only, by Android's on-device recognizer; no audio leaves the phone or is stored.
- Switch between **This phone** and **Your server** from the assistant chat header. A switch starts a new, empty chat. If the chat has messages, the app asks first: the messages and any unsaved cards are cleared.
- The phone model gets a smaller tool set: add entries, find activity and get details. To change or delete a saved entry, a budget or a setting, it says that the server assistant or the app can do it.

### Changed

- On this phone, the assistant and invoice reading use the model chosen in Nimbus AI: Gemma 4 E2B or Gemma 4 E4B. They no longer ask for E2B by name.
- The assistant header shows where it runs: "Your server" or "This phone · Gemma 4 E2B". It replaces "Private · numbers calculated by Venusta". In Automatic mode it shows when a chat fell back to the phone.
- The chat label "Calculated by Venusta" is now "Numbers checked against your records". It shows only on the model's answers whose numbers all came from your ledger, not on messages the app writes itself. The Home card heading is now "TODAY".
- The owner dashboard icon is the Venus logo.
- The GitHub repository is `mugilnimbus/Venusta`. Old `Nimbus_Finance` links and clone addresses lead to it.
- The on-device AI app is named Nimbus AI everywhere in Venusta. Its Android ID and contract package do not change.
- The README installs the app from source, with every command, and lists what to know before use.
- Decisions are architecture decision records in `docs/adr/`. Requirements are numbered in `docs/REQUIREMENTS.md`.
- The Android app ID is `com.venusta.app`, so Venusta installs as a new app. Move data with an encrypted backup: older `.nimbusbackup` files still restore.
- New backups are `.venustabackup` files.
- Server, Docker and setting names use Venusta. An existing server starts with a new, empty database volume; restore it from a backup.
- Home shows your available balance, one "Today" summary calculated by the app, and your three latest entries. The other Home panels follow your Home layout settings.
- Rows show a category icon; spending is shown in plain text and income in green.
- Finance app, server and docs are one public repository under Apache-2.0. The on-device AI runtime has its own repository.
- Release APKs are GitHub Release files, not tracked files.
- The default server model is Gemma 4 E4B (`google/gemma-4-E4B-it-qat-q4_0-gguf:Q4_0`), and the dashboard suggests it for download. With thinking off, it passed 34 of 37 eval cases, and Gemma 4 E2B passed 17 to 20. On the phone, Nimbus AI still runs Gemma 4 E2B, because it is the only model that Nimbus AI supports.
- Every entry editor uses one layout: the amount on top, then rows for category, account, date and the rest. Category and account open a searchable picker with recent choices first. Clear has a five-second Undo instead of a confirmation.
- The Add sheet has three quick tiles (expense or income, scan a receipt, move money) and grouped rows below.
- The Home spending donut is replaced by a stacked bar with the top five categories in aligned rows.
- Bottom sheets close with a downward swipe or Back, and an editor keeps its draft when closed.
- Activity searches match an exact amount, so "2.40" finds an entry whose note is in another language.
- An entry from the chat with no account named goes to the main Bank account, not the first account in the list.
- On the private server, session telemetry shows "Private server model".
- The assistant's default context is 8,192 tokens.
- A sync change the server refuses is held aside and shown; other changes and new records from the server still sync.

### Fixed

- The group list showed a second minus sign, as in "You owe -€20.00". It now shows "You owe €20.00".
- A new shared entry no longer saves as Food by default. Until you pick a category, it follows the title: "Electricity" becomes Bills.
- A correction such as "No, make it 15" made the assistant look for a saved entry. The assistant now learns what happens to each card: the add tool says the card is proposed and not saved, and the next message says when the user saved, cancelled or undid it, or when a photo made a card. The system prompt no longer lists unsaved cards.
- Scanning a server QR while signed in said "This QR is for a new account" even when the QR had no invite. The message now says whether the phone is already on that server or must sign out to switch.
- On the phone, a correction of a card ("No, make it 15", "That was yesterday") changes the card. Before, Gemma 4 E4B called `edit_entry` and looked for a saved entry.
- The server measured the chat in characters, 4 for each token. Text with many numbers uses about 2, so a long chat could pass the context: the engine refused it, or cut the answer without a warning. The server now uses the engine's own token count.
- The server asked llama.cpp for JSON replies with `text.format`, which llama.cpp's Responses endpoint ignores. No reply format was enforced. The server now sends the reply schema as `response_format`, which works with thinking on and off.
- A server chat with an answer limit over 1024 tokens could not open, so thinking with setup's 2048-token limit failed.
- After setup chose the Tailscale container in its questions, it did not wait for the phone server address. It now does, as with `--tailscale`.
- When the assistant couldn't reach your server, the chat showed Android's "No address associated with hostname". It now says why in plain words and how to fix it, such as turning Tailscale on or switching to **This phone**.
- Assistant replies showed Markdown as raw symbols, such as "* **Bank:**". The chat now shows bold, italic, code, headings and bullet lists; a link shows only its text.
- A payment or bank screenshot reads the one amount on its own line ("€45.00", "-€18.20"). A masked card number ("Visa ***** 4821") and the year in a date are no longer read as the amount.
- A screenshot with a "+" amount or "Payment received" is an income card. The model can no longer change it to an expense.
- The merchant is the payee shown after "to" or "from", not a screen heading such as "Payment successful" or a date line.
- German receipts: "Summe" is the total, and "Bar" (cash given) and "Rückgeld" (change) are no longer items. A date with dots, such as 11.12.2026, is read day first.
- A photo card uses the account on the payment line: Cash for "CASH" or "BAR", and an account named Visa for "VISA". Before, it always used the first account.
- A fresh clone builds: the Nimbus AI contract is in `android/third_party/` (Issue #10).
- The dashboard and owner routes answer only the server owner's Tailscale login. Friends who share the server get 404 (Issue #5).
- Rate limits count each Tailscale user or address, not the Tailscale proxy as one caller (Issue #4).
- The private server trims assistant chat history by whole exchanges. Before, it removed two items at a time, so a reply with more or fewer than one output item could be separated from its request. The model is now told how many earlier exchanges were removed.
- The assistant eval turns model thinking off in LM Studio too (`reasoning_effort: none`). Before, Gemma 4 E2B thought anyway, its reasoning used the whole output limit, and its empty replies counted as JSON repairs.
- The ledger overview that the assistant receives says how many accounts, loans, investments, groups or categories it left out, so the model does not take a short list as the whole ledger.
- The assistant reads a tool call that the model wraps in an extra `tool_call` object, instead of asking the model to repeat it. On Gemma 4 E4B this cut repair turns from 24 to 4 in the eval.
- Device tests skip, with the reason, when Nimbus AI, a model, a server account or restored data is missing (Issue #11). `check.py` now builds them, so a change cannot break them unseen.

**Invoice scanning**

- A loyalty-points or savings line no longer replaces the invoice total; a zero total is ignored.
- A quantity before a price ("Coffee 2 3.50") no longer joins the price.
- A three-letter word before a price ("Green tea 300") stays in the item name.
- Phone, order and card numbers are no longer read as items.
- Dates are read strictly; year-first dates work; an ambiguous day and month, a future date, and a foreign currency are flagged.
- A printed date, time and payment method win over the model's values.
- The model can no longer preselect Income; it can only suggest it.
- Expense lines offer expense categories only, and switching to Income offers income categories.
- A double tap on Save no longer saves the invoice twice; a failed image attachment is shown after saving.

**App**

- Floating buttons no longer cover amounts or the Mark paid button.
- Editing a scheduled payment's start date or interval keeps paid occurrences paid.
- A save while local data is locked for recovery no longer closes the app.
- A double tap on Send in the assistant no longer sends the message twice.
- Two parallel token refreshes no longer sign the phone out.
- A change still waiting to sync is no longer overwritten by an older change from the server.
- "Spent 12 on lunch with cash" no longer gets a "recorded" reply without a card.
- A transfer shows its amount in Activity and on Home.
- The assistant renews an expired sign-in instead of failing with "A valid access token is required".
- The invoice scanner stays open while a scan runs.
- Changes from your other phones and group members arrive when you return to the app, and every minute while it is open. Before, they arrived only after a restart or a change of your own.
- A new shared entry is paid by you by default, not by the group's first member.
- "1 members" and "1 entries" read "1 member" and "1 entry".
- The restore hint names `.nimbusbackup` files again.

**Server**

- One invalid change in a sync batch is refused alone, with `INVALID_CHANGE`, instead of failing the whole request.
- Changes commit in sequence order, so a phone cannot skip a change made at the same time on another phone.
- Sync and bootstrap pages are limited in size as well as in count.
- Request bodies are limited before they are read: 24 MB for sync push, 64 KB for every other route.
- A replayed change ID only matches the same user's earlier change.
- Accepting a group invitation no longer demotes a group admin.
- Login takes the same time for an unknown user as for a wrong password.
- The group-invitation rate limit no longer resets with each new guess.
- An unreachable private model returns 503; a stalled model stream ends after 2 minutes with an error event.
- The inference status check starts loading the selected model, so the assistant no longer stays at "preparing" after the model was unloaded.
- The restore drill uses the project's own PostgreSQL image, so it needs no image download.

### Removed

- The old detailed architecture notes (`docs/project/`, and the older pages in `docs/architecture/`). The architecture model, the requirements and the decision records replace them.
- The PowerShell setup scripts that `venusta.py` replaces: `setup-server.ps1`, `server-status.ps1`, `get-server-address.ps1`, `open-dashboard.ps1`, `create-backup.ps1`, `copy-verified-backup.ps1`, `restore-drill.ps1`.
- The assistant no longer offers `propose_entry`; the `add_*` tools replace it. Calls to the old name still work.

## 1.0.0

First release for users.

### Added

**Finance app**

- Track income and expenses without an internet connection.
- Organize accounts, budgets, shared group expenses, loans, scheduled payments and investments.
- Review finances in reports and save encrypted backups.
- Sync records through your own server.
- Ask an AI assistant about your records, on the phone or on your server.

**Server**

- Run your own server for sync and AI assistance.
- Manage the server and AI models through an owner dashboard.
- Keep encrypted server backups and connect phones through Tailscale.
