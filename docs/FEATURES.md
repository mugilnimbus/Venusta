# Features

This guide covers the Venusta Android app, the optional Nimbus AI app, and the Docker server of the same Venusta version. Finance assistant inference can run on device or through the authenticated private server; all Finance reads and calculations still execute on the phone.

## Investments and startups

Open the **Investments** card on Home, or choose **Add → Investment or startup**. A passive investment is intended for shares or a stake you mainly value and receive payouts from. A startup/small-business workspace also creates a separate Business bank account and supports company operations.

- **Capital contributed** moves money out of the chosen personal account and adds the same amount to remaining cost basis. It changes Overall cash but is not spending.
- **Business income/expense**, asset purchases/sales, business borrowing/payments, and business transfers stay in the company ledger. They do not silently become personal Income or Overall cash.
- **Dividend received** and **Salary received** move money to a personal account and count as earned income.
- **Capital returned** moves money back while reducing the disposed cost basis, avoiding artificial income.
- **Investment sold** moves proceeds to personal cash; enter the disposed cost basis so only the realised gain or loss reaches personal reports.
- **Investment fee** is the only direct investment type counted in Home Spent. A realised sale loss appears in reports but is not mislabeled as monthly spending.

Each investment detail shows paid-in capital, remaining cost basis, current stake value, capital distributions, owner pay, total return, ROI and MOIC. Total return is current value + capital distributions + dividends − paid-in capital; owner salary is displayed separately as compensation. Startup details additionally show business account balances, operating profit, assets and business liabilities. Set **From** and **To** dates for an exact P&L, cash-flow and category report, then export that period as CSV. Choose whether startup ledger amounts are the whole company or already your ownership share. A manual valuation is always the value of *your stake*, not the whole company; a later partial or full disposal reduces that valuation proportionally. Entries accept the same three offline attachments used elsewhere.

Deleting an investment is deliberately destructive: the confirmation removes the workspace, accounts, entries, valuations, attachments, Activity rows, report/balance effects and synchronized private copies together. Archive it instead when you only want to hide an inactive holding.

## Understanding Home

**Overall balance** is liquid money currently available to use: money actually received minus money actually paid. A shared expense paid by you reduces it by the full payment. Receivables and liabilities are not added to this cash total a second time.

**Personal** is your net worth: everything you own minus everything you owe. It adds every asset account, shared-group balances, money you lent and the current value of investments, then subtracts liability accounts such as cards and borrowed principal plus accrued interest. Borrowing or lending moves value between cash and a loan, so it does not change Personal. Borrowing 500.00 displays +500.00 Overall and 0.00 Personal; spending that 500.00 then displays -500.00 Personal. **Owed to you** contains positive shared-group and lending receivables only and never hides them by subtracting a separate debt.

Example: starting at 85.00, paying a 15.00 group expense split equally with one friend produces:

- Overall balance: 70.00
- Owed to you: 7.50
- After the friend settles 7.50: overall balance 77.50 and group position 0.00

**Income** is the all-time total of all earned-income forms through today. **Spent** and budget progress cover the current monthly cycle through today. Choose their reset day from 1–31 under Settings → Cycle & reminders; short months use their final day. Spent is your real economic cost, not simply the cash that left an account. **Account out** is shown separately and totals gross debits from owned asset accounts; it can include transfers, the reimbursable part of shared payments, loan principal, lending and investment contributions. For example, 50.00 personal spending plus your 15.00 share of a 30.00 group dinner displays 65.00 Spent, while 80.00 left the paying accounts. Both figures are correct and the remaining 15.00 is Owed to you.

**This cycle** is the practical cash plan. **Paid so far** includes external cash already posted from asset accounts and excludes transfers between the user's own asset accounts. **Still due** includes every unmatched outgoing loan instalment and active scheduled-payment occurrence due no later than cycle end, including arrears, plus the user's unsettled shared-group payable. **Expected total outgo** is Paid so far + Still due, and **Available after commitments** is Overall − Still due. A full EMI enters Paid/Still due; only its interest enters Spent. Marking a schedule paid moves the same occurrence from due to paid, and Undo/deleting its linked transaction reopens it. Credit-card or other account balances remain visible in Cards and liabilities; add an explicit schedule when a card payment should enter this cycle's requirement.

Home shows three figures at the top: **Overall**, **Personal** and **Owed to you**. **This cycle** shows **Spent** and **Still due**; **Show breakdown** adds Expected outgo, Paid so far, After commitments, Account out and all-time Income. Tap any figure to see what it means, its exact calculation rule and its parts.

**Upcoming payments** appears immediately below the balance when enabled. It combines overdue/next loan repayments with active subscriptions and scheduled payments. If tomorrow's outgoing total is larger than Overall, Home displays a warning. Open Settings from Home's top-right button, then open **Appearance & Home** to independently hide upcoming payments, investments, account balances, cards/liabilities, loans, subscriptions, budgets, or the spending chart without deleting data.

The Home spending chart uses the same spending definition: one stacked bar, then the top five categories with amount and share, and the rest as Other. Tap it to open all categories, tap one category to expand it, and inspect every included transaction or invoice item. **Available by account** shows how Overall is distributed across your own named bank, cash, savings, card, wallet, and other accounts. The Loans card separately explains liabilities, receivables, accrued interest, and their effect on Personal.

## Adding an entry

Tap **Add** on Home or Activity. Three quick tiles sit on top:

- **Expense or income** for a normal entry.
- **Scan an invoice** for private image/PDF reading and one itemized parent payment.
- **Move money** for a withdrawal, deposit, or another internal transfer.

Below them, grouped rows:

| Group | Rows |
|---|---|
| Share | Shared group (shared expense or income); Expense set (a private named collection) |
| Plan ahead | Loan or financed purchase; Subscription or scheduled payment |
| Build wealth | Investment or startup |

Every editor uses the same layout: the amount on top, then rows such as Category, Account and Date. Category and account rows open a searchable picker with recent choices first. **Clear** empties the form with a five-second Undo. Swipe the sheet down or press Back to close it; the draft is kept until you save or clear it.

All current editors provide a full date picker, so entries and loans can be recorded for any past or future date rather than only Today or Yesterday. A normal personal transaction can optionally store a time, payment method, and item allocations; item totals must exactly equal the one parent transaction total.

## Scanning an invoice privately

Tap **Add → Scan an invoice**, then take a photograph or choose an existing image/PDF. PDFs are rendered locally, up to 100 pages. A longer PDF is read as its first 99 pages and its last, which holds the total, and the review says which pages were skipped. Add an optional note such as “yearly work subscription”; it is bounded local context and cannot replace printed amounts. While it reads, the page names the current step. **Scanned before** on the same page lists earlier photos with shop, date and total; tap one to open, save or delete it. **Enhanced on-device OCR** turns a tilted, sideways or upside-down photo upright, reads a long receipt in overlapping pieces, compares original and contrast-enhanced passes, and joins split description/price columns using image positions. **Send image to local vision AI** gives Nimbus AI one-time access to the photo and needs a Gemma 4 model with vision. When it fails, OCR reads the photo and the review says so. OCR always reads too, and you confirm the total yourself when it is missing or only one of the two reads found it. A PDF with several pages is read with OCR; the model then only suggests categories. Nothing is sent to the private server or an AI cloud.

The scanner deliberately prefers built-in, custom-budget, previously confirmed and standard income categories. If none fits, the separate local model proposes a new category and Venusta asks at once: **Add** it, or **Choose existing**. One answer covers all similar items of the invoice. The invoice cannot be saved before the answer; the model never creates categories or writes the ledger itself. The chat asks the same question on its card. A category you accept joins the category list.

Review merchant, date, optional time, payment method, suggested record type, account, every item, amount and category. The screen shows source, confidence and reason. Save remains disabled until positive item amounts equal the printed total exactly. A reduction printed under an item comes off that item, and a discount on the whole invoice is spread over the items, with a note. A total before savings is never used as the amount paid. One entry holds up to 200 items; a longer invoice joins its last items into one line per category. Loans, subscriptions, transfers and ambiguous “Other” documents cannot be silently posted as normal expenses; confirm Expense/Income or use the dedicated Add flow so their different accounting is preserved.

Saving creates one normal parent transaction in one atomic update. The parent alone changes the selected account and appears once in Activity. Its item allocations sum exactly to the parent, drive category reports/budgets/CSV, and appear when the activity is opened. They never change the balance a second time. The source image/PDF and scan note are attached to that one payment.

Bundled OCR and deterministic matching require no additional app. To improve ambiguous items on a capable phone, install the separate Nimbus AI APK and download or import a compatible `.litertlm` model there. LiteRT-LM and model storage remain outside Finance; the runtime tries GPU acceleration and retries on CPU. Removing the runtime never removes invoice transactions or disables OCR.

Tap any Activity row to open the entry. The top shows the title, the amount, the kind and the date. Below it are only the facts of this entry, such as the category, the account, the rate between two currencies, or who paid. A loan, a loan payment and an investment also have **Today**: what is owed or what it is worth now. A message appears only when something is missing, such as the amount in another currency. **Delete** and **Edit** are at the bottom. Deleting a shared entry or a settlement also removes it for the other members after synchronization.

## The assistant

Ask about your money in plain words, or tell the assistant what to record or change. Finance calculates every amount; the model only chooses tools and writes the reply.

| You say | What happens |
|---|---|
| "Spent 12 on lunch with cash" | An expense card; tap **Save** |
| "Got 400 from A, repay in 6 months" | A loan card, not income |
| "Add a 30 pizza in Flatmates, I paid, split with Alex" | A shared-expense card showing each person's share |
| "The lunch on 10 December was 28, not 32" | An edit card: each changed field, old value struck through; tap **Save change** |
| "Delete the shoes purchase" | A delete card in red; tap **Delete** |
| "Set a food budget of 300 a month" | A budget card |
| "Switch to dark mode" or "Hide the loans panel" | Changes at once |
| "Turn off the app lock" | Refused: security settings stay in Settings |

- Nothing in the ledger changes until you tap its card.
- A photo that you send shows in the chat, and in the list of **Add → Scan an invoice**. It is encrypted in the private storage of Venusta until you delete it from that list or erase the app data. Clearing the chat does not delete it. It is not attached to the entry and never goes to the server.
- Tap a photo or a chart to open it on the whole screen. Its corner button saves it in Pictures/Venusta (Android 10 or later).
- Every assistant change shows **Undo** in the chat. Undo works until you clear the chat, also after a restart. It refuses when the record was changed again since.
- The assistant may change your name, currency, colour, light or dark mode, month start day, receipt scanner and Home panels. Sign-in, server, sync, backups, app lock and erasing data stay with you.
- A loan's amounts and dates change only in the Loans editor; the assistant changes its person and note.
- The model reads your notes, on this phone and on your server, so it can say what an entry was for ([ADR 0015](adr/0015-the-assistant-reads-notes.md)). To find an entry by its note in another language, name its amount, such as "the 2.40 transport entry".

### Speaking instead of typing

Tap the microphone in the message bar. Your words appear in the bar as you speak, after anything you already typed.

| Step | What happens |
|---|---|
| Tap the microphone | The app asks for the microphone the first time. Listening starts; a waveform and a light around the bar follow your voice |
| Speak | The words appear as you speak, in your phone's language. With your server they come every second or two, and earlier words can still be corrected |
| Pause to think | Listening goes on. It ends after about 8 seconds with no new words |
| Tap stop | Listening ends. The text stays in the bar for you to change |
| Tap ↑ while listening | Listening ends and the message is sent |
| Tap **Send** | The message goes to the assistant. Nothing else sends by itself |
| Tap ✕ while listening | The words are discarded; the bar shows what it held before |

| Where speech is recognised | When | Where the audio goes |
|---|---|---|
| Your server (Whisper large-v3-turbo) | The assistant uses your server: **Automatic** or **Your server**, and the server answers | Only to your own server, over Tailscale. It is held in memory for the request and never stored or logged; neither is the text |
| This phone (Android's on-device recognizer) | The assistant uses **This phone**, or the server does not answer | Nowhere: it stays on the phone and is not stored |

- The bar says where your speech goes while it listens.
- If your server's speech fails during a chat, the next tap uses the phone until you close the chat.
- A phone without on-device speech recognition says so when it needs it.
- If your language pack is missing, Android downloads it; try again after a minute.

### Changing a proposed change

Every card for a new or changed record has **Edit**: entries, transfers, loans, loan payments, scheduled payments, investment entries, shared expenses, settlements and budgets. It opens the record's normal editor with the values the assistant proposed. Save there to save your version instead; the card closes and the chat offers Undo. A delete card has only **Delete** and **Cancel**.

## Loans and friends

Each loan is its own account, with a balance and a list of entries. Tap a loan on Home to open it. Borrowed money is never income, and lent money is never spending. Only interest and fees are.

### Kinds of loans

| Choose | Venusta fills in | You enter |
|---|---|---|
| Friend or family | One running account, no dates, no interest | Name, amount, and who gave the money |
| Pay back once | One payment without interest | Name, amount, due date |
| Personal loan | EMI, 36 months | Lender, amount, rate |
| Car loan | EMI, 60 months; the money goes to the seller | Lender, financed amount, down payment, rate |
| Mortgage | EMI, 300 months; rate changes | Lender, financed amount, down payment, rate |
| Credit card debt | Fixed monthly payment; unpaid interest is added | Card, amount, rate, monthly payment |
| Buy now, pay later | 3 equal parts without interest | Shop and amount |
| Other | Nothing | Everything |

An EMI is an equal monthly payment that holds interest and principal, the part that pays the loan back. Take the rate and the months from your contract. You can change every choice.

### One account for each friend

- Money you give a friend, and money they give you, goes on one account. It shows who owes whom.
- A friend can pay back more than they owe. Then you owe them the rest.
- A loan with a due date or interest is a separate account, also with the same friend.
- Shared expenses stay in **Groups**.

### Repayment

| Plan | What you pay |
|---|---|
| One-time repayment | Everything on one date |
| Custom repayments | Your own dates and amounts |
| Stable monthly repayment | A fixed amount until the loan is repaid |
| EMI with interest | The same amount every month |
| Equal principal each month | The same part of the loan every month, and less interest each time |
| Interest only, loan at the end | Only interest, and the whole loan at the end |
| EMI with a large last payment | A smaller EMI, and an agreed amount at the end |

- Leave **Monthly payment** empty and Venusta calculates it, or enter the amount from your contract.
- The form shows the number of payments, the last payment and the total interest before you save.
- A payment pays the interest first, and then the loan. Correct the two parts if your statement differs.
- For an older loan, Venusta counts the instalments that were due by today. Confirm or correct how many were really paid.

### More options

| Option | Use it when |
|---|---|
| Interest on the first amount (flat rate) | The lender charges the same interest every month, whatever you still owe |
| Days | The contract names 365 days, 360 days, or equal months (30/360) |
| Unpaid interest | The lender adds missed interest to the loan |
| Rate change | The rate changes on a date. Enter the new payment, or let Venusta calculate it |
| Fee | The lender charges a fee, on the loan or from an account |

### Older loans and purchases

Historical loan setup separates the liability from cash using three choices:

- **Track remaining debt only** is the recommended default for an older loan. The outstanding liability is added without changing current account cash.
- **Add only cash still available** adds exactly the amount of borrowed proceeds genuinely still held today; historical repayments do not remove cash a second time.
- **Import full cash history** reconstructs the original disbursement and confirmed past repayments and should be used only when the related historical spending/transfers are also imported.

The optional **Current lender balance** reconciles the calculated remaining balance as of today. Future principal payments reduce that baseline and interest accrues after the reconciliation date. Historical repayments remain visible for reporting and explanation but carry a clear no-current-cash flag unless full history was selected.

For a financed car, property, education, or product purchase, choose the purpose and enter any initial/down payment. The financed principal becomes a liability but is never deposited into Overall. A new purchase reduces only the selected account by the recorded down payment; an older purchase can track its remaining debt without replaying old cash. Venusta does not guess the current resale value of the purchased asset.

The Home Overall balance remains available cash. **Personal** is net worth: a cash loan adds the same amount to cash and to the debt, so only interest, spending and repayments that include interest change it.

## Subscriptions and scheduled payments

Choose **Subscription or scheduled payment**, then enter its expected amount, expense category, payment account, first due date, repeating interval and reminder lead time. Monthly, quarterly and yearly are shortcuts; Custom supports any number of days, weeks, months, or years.

A schedule does not reduce balances by itself. From Upcoming Payments, tap the completion icon, confirm the actual payment date, and Venusta creates one linked expense and advances the next due date. The confirmation snackbar offers **Undo**. Deleting that linked expense later from Activity also reopens the same occurrence in Upcoming Payments. Pausing or deleting the schedule keeps all expenses already recorded.

Android 13 and newer require notification permission. Enable it under Settings → Cycle & reminders. Reminders are calculated from the phone's offline database and do not require the private server to be online.

## Private expense sets versus shared groups

Open **Groups** and switch between the two tabs:

- **Shared groups** have members, invitations, equal allocations, settlements, and member-only synchronization. A signed-in phone pulls new changes when the app returns to the screen and every minute while it is open.
- **Expense sets** are private labels for related personal transactions, such as a solo trip, renovation, wedding, course, or work project.

Deleting an expense set asks what should happen. **Delete set & entries** removes every contained transaction from Activity, reports, budgets, balances, and private sync. **Keep entries** removes only the set and changes its transactions back to ordinary personal entries. Open a set and tap **Report** to jump directly to its filtered report.

## Financial accounts

Open Settings → **Profile & accounts** to add each real account separately, for example `AIB Current`, `Revolut`, `Cash wallet`, `Savings`, or a credit card. Choose asset/liability and liquid/non-liquid treatment, then select that named account when adding income, expenses, transfers, loans, repayments, or schedules. Only liquid assets enter Overall. A card purchase increases the card amount owed and Spent without pretending cash already left; paying the card moves liquid cash into liability reduction. Account names can be edited safely because entries store the stable account ID rather than the display name.

When onboarding an existing account, enable **Start from known balance**, enter the balance (or amount already owed), and choose the date. Venusta treats that amount as the balance immediately before entries on that date and ignores older entries for that account balance, preventing imported history from being counted twice.

Archive an account when it should no longer appear in new-entry forms. Archiving does not erase the account, its history, or its existing balance; it can be restored later. Venusta keeps at least one account active.

## Shared income

Choose **Shared group** from Add, then select **Income**. Select who received the money and who is entitled to share it. If one member receives 20.00 shared equally with one friend, the receiver holds 10.00 owed to the friend until it is settled.

## Images and files

While adding or editing a personal/shared entry, tap **Attach image or file**. Each entry supports up to three files of 5 MB each. A larger photo is attached as a smaller copy. Tap an attachment chip to open it or its close icon to remove it.

Attachments are stored with the offline entry and included in its private synchronization scope and backups. They increase phone database, server database, change-log, network, and backup size, so attach the smallest useful copy.

## Withdrawals and deposits

Use **Move between accounts** instead of recording fake income or spending, selecting the actual named source and destination:

- Bank to Cash is a cash withdrawal.
- Cash to Bank is a cash deposit.

The source account falls and destination account rises by the same value. Income, spending, and overall balance do not change.

## Reports and CSV

Open **Reports** and choose:

1. **Month**, **Year**, or **Custom** interval. Arrows move through earlier/later months and years; Custom accepts inclusive `YYYY-MM-DD` dates.
2. **Scope**, then All finances, Personal only, a particular shared group, or a particular private expense set.
3. **Accounts**, then one or several of your accounts, or **All accounts**.
4. **Category**, then All categories or one spending category. Category can be combined with every other filter.
5. **Export this report as CSV** to share or save exactly the rows currently included by those filters.

Reports open in **Cash flow** mode so monthly affordability is visible directly: Cash in and Cash out use external movements across liquid accounts, a real loan repayment includes its full principal plus interest, and transfers between the user's own liquid accounts are excluded. Switch to **Economic** to compare earned income with economic expense; there principal stays neutral and only loan interest is expense. All-finance economic charts use your allocated share of shared entries, while a report scoped to one shared group uses complete group amounts. Tap a metric or donut to see its calculation and category-to-transaction detail. CSV preserves cash amount, economic impacts, cash-flow category, cash-in impact and cash-out impact in separate integer-minor-unit columns.

With chosen accounts, a report has only the entries that moved money in them:

| Entry | In the report |
|---|---|
| Transfer from a chosen account to another one | Cash out |
| Transfer to a chosen account from another one | Cash in |
| Transfer between two chosen accounts | Nothing, because the money stayed in them |
| Purchase with a chosen credit card | Cash out, although no bank money moved |
| Loan that paid for a purchase, without money in an account | Not in the report |
| Shared group | Your own part, and only what you paid or received |

**Activity** has the same **Accounts** filter. It works together with the search and the other filters.

## Phone layout and Back behavior

Long filters scroll horizontally instead of wrapping. The shared icon-led page headers, descriptive section headers, bordered low-elevation cards, action tiles, consistent detail headers and categorized Add sheet use one visual hierarchy. The five phone destinations sit inside a compact floating glass overlay with a translucent body, thin theme-coloured rim, and accent glow rather than a black elevation border. Main-page content scrolls visibly behind the overlay, while extra scroll-end clearance lets the final card move fully above it. Each destination owns the same width and only the active icon receives a true circular highlight; labels remain outside the circle. Invest is a direct bottom destination; Settings opens from Home's top-right action. Settings begins with a compact category index whose headers have deliberate breathing room before their cards, then opens focused internal pages; Android Back returns to that index before leaving Settings. AI assistant controls and invoice intelligence live only under **Advanced options**. The assistant sparkle action appears on every primary destination except Settings and remains visually separated above the dock. The assistant message composer uses the same floating translucent treatment and an accent-coloured glow. The Add sheet scrolls within a safe-height container and reserves the phone navigation inset. Every bottom sheet closes with a downward swipe or Back, and an editor keeps its draft when closed; the invoice scanner stays open while a scan runs. A standard 16 dp gap separates a section title/description from its content card, including Upcoming Payments. Entry forms scroll while the labelled Save button remains fixed above the keyboard and phone navigation area, including when files are attached. Invoice capture requests camera permission before launching the camera. From Activity, Reports, Invest, Groups, or the Settings index, the Android Back button returns to Home. Back from Home closes the app normally.
