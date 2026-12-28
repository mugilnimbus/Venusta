# Assistant tools

The Venusta assistant uses 16 tools to read the ledger and prepare changes. Venusta calculates every amount. The model only chooses a tool and its arguments.

| Tool kind | Tools | What happens |
|---|---|---|
| Add | `add_expense`, `add_income`, `add_transfer`, `add_loan`, `add_loan_payment`, `add_investment`, `add_shared_expense`, `add_settlement`, `add_schedule`, `set_budget` | Venusta checks the values and shows a card. Nothing is saved until the user taps Save. |
| Change | `edit_entry`, `delete_entry` | Venusta shows a before → after card. The user confirms it. |
| Read | `find_activity`, `get_details` | Venusta returns calculated values. The model copies them. |
| Chart | `show_chart` | Venusta draws a chart in the chat, with values from the records. |
| Setting | `change_setting` | Venusta applies a basic setting at once. The chat offers Undo. |

Each place where the model runs gets its own tool set:

| Where | Tools | Why |
|---|---|---|
| This phone (Nimbus AI) | Add tools except `set_budget`, `find_activity`, `get_details`, `show_chart` | A small model with a short context adds entries and looks things up |
| Your server | All 16 tools | A larger model with a longer context also changes saved entries, budgets and settings |

On the phone, the system prompt lists only the phone's tools, and it tells the model to say that the server assistant or the app can make other changes. A call to a server-only tool returns `NOT_ON_THIS_PHONE`.

Source, in `android/app/src/main/java/com/venusta/app/assistant/`: `AssistantToolDefinitions.kt` (what the model sees), `FinanceAssistantTools.kt` (runs a tool), `AssistantPrompt.kt` (rules and overview) and `AssistantTurnRunner.kt` (one turn).

## One turn

```text
user message ─▶ turn request ─▶ model ─┬─ tool_call ─▶ Venusta runs the tool ─▶ result ─▶ model (again)
                                       ├─ final ────────▶ answer in the chat
                                       └─ clarification ▶ question in the chat
```

The chat uses the model's native tool calling (ADR 0012):

| Prompt part, from the top | Content |
|---|---|
| System prompt | Rules only. No tools |
| Tools | Each tool's name, description and argument schema, in the engine's `tools` field. The model's chat template writes them |
| Ledger overview | Accounts, loans, investments and categories. For the server it is the first message. On the phone it is the end of the system prompt, because Nimbus AI can leave out the first message of a long chat |
| The chat | Turns, native tool calls, tool results (`function_call_output`) and answers |

The model calls a tool natively, or replies in plain text. A text reply that ends with a question asks the user; any other text answers. The tools are fixed for an engine's chat. Venusta keeps the conversation itself, so a switch between phone and server opens a new chat there with the whole conversation ([ADR 0014](adr/0014-the-app-keeps-the-chat.md)).

On the phone, the parts and the native tool calls are the same. Venusta sends the whole chat to Nimbus AI with each request ([ADR 0016](adr/0016-the-phone-uses-the-nimbus-ai-sdk.md)).

A small model sometimes writes a tool call as text. Venusta then runs it, or asks the model once to repair it. The chat never shows it.

Each turn request is one JSON object:

| Field | Sent | Holds |
|---|---|---|
| `session_context` | Every turn | Screen, today's date, time zone, currency, pending sync count |
| `ledger_update` | When the ledger changed since the last turn | A short overview of accounts, loans, investments and categories |
| `app_events` | When the user or the app did something since the last turn | One sentence for each event, in order. See [What the model is told](#what-the-model-is-told) |
| `user_message` | Every turn | The user's text, at most 2,000 characters |

Limits for one turn:

| Limit | Value |
|---|---|
| Tool calls | 6 by default. The user can set 1 to 10 in Advanced options. |
| Size of one tool result | `((context tokens − max output tokens) × 4 − system prompt characters) ÷ 2`, kept between 2,000 and 20,000 characters |
| Largest amount | 1,000,000,000.00 |
| Entry date | Today or earlier, and not more than 10 years ago |

## What the model is told

Each event reaches the model at one fixed point. The system prompt describes only the fields, not the cases.

| Event | Caused by | The model is told | When |
|---|---|---|---|
| A card is proposed | The model, with an add or change tool | The tool result: the card is proposed and not in the ledger until the user taps Save. A new call with every value replaces it. | In the same step |
| A card is saved | The user taps Save | `app_events`: the card, and its ref in the ledger | At the start of the next turn |
| A card is cancelled | The user taps Cancel | `app_events`: the card, and that nothing was saved | At the start of the next turn |
| A card is closed | Newer cards or a photo replace it | `app_events`: the card was closed without saving | At the start of the next turn |
| A photo becomes a card | The app reads an invoice photo | `app_events`: the proposed card | At the start of the next turn |
| A change is undone | The user taps Undo | `app_events`: what was undone | At the start of the next turn |
| A setting changes | The model, with `change_setting` | The tool result: applied, with Undo | In the same step |
| The ledger changes | A save, an undo or a sync | `ledger_update`: the new overview | At the start of the next turn |

Example of a turn after the user saved a card:

```json
{"app_events":["The user saved the card (expense 12.00 Food, account Cash, 2026-12-16, note lunch). It is in the ledger now as ref r1."],
 "ledger_update":"…","user_message":"and coffee 3"}
```

## Add tools

Arguments with `?` are optional. If `account` is not sent, Venusta uses the first active account. If `date` is not sent, Venusta uses today.

On the server, the tool declaration marks `category` of `add_expense` and `add_income` as optional and tells the model to pick the closest category itself. If the model leaves it out, the tool returns a retryable error with the list of categories, and the model calls again with one. A name that clearly means an existing category becomes that category ("Groceries" is Food). Any other new name becomes a question on the card: add it, or choose an existing category. The card cannot be saved before the answer. The first `Other` for an entry is sent back once as `VAGUE_CATEGORY`, so the model sends the name the user gave or a short new one; a second `Other` is accepted.

Two more checks return an error once, so the model corrects itself before a card appears:

| Error | When | Accepted after |
|---|---|---|
| `AMOUNT_NOT_GIVEN` | An add tool has an amount, but the user's message has no digit or number word (English, German), and no earlier card had that amount | The same call again, for an amount in another language's words |
| `USER_NOT_IN_SPLIT` | The user paid a shared expense and `split_between` leaves the user out | `me` in the list, or the same list again |

| Tool | Arguments | Records |
|---|---|---|
| `add_expense` | `amount`, `category`, `account?`, `date?`, `note?` | Money spent |
| `add_income` | `amount`, `category`, `account?`, `date?`, `note?` | Money earned. Never borrowed money. |
| `add_transfer` | `amount`, `from`, `to`, `received?`, `date?`, `note?` | Money moved between the user's own accounts. `received` is what arrived, when the accounts hold different currencies |
| `add_loan` | `direction`, `person`, `amount`, `account?`, `date?`, `months?`, `due?` | A loan. `BORROWED`: the user got money to repay. `LENT`: the user gave money to get back. Without `months` and `due`, it goes on the running account with that person |
| `add_loan_payment` | `person`, `amount`, `account?`, `date?` | A payment on an existing loan, in either direction |
| `add_investment` | `name`, `amount`, `account?`, `date?` | Money put into a new or existing investment |
| `add_shared_expense` | `group`, `title`, `amount`, `paid_by?`, `split_between?`, `category?`, `date?` | An expense shared in a group. If `split_between` is not sent, all members share it. `"me"` is the user. |
| `add_settlement` | `group`, `from`, `to`, `amount`, `date?` | One group member paid another back |
| `add_schedule` | `title`, `amount`, `repeats?`, `first_due?`, `category?`, `account?` | A bill or subscription. `repeats`: `monthly`, `quarterly`, `yearly` or `weekly`. |
| `set_budget` | `category`, `amount` | A monthly spending limit for one category |

Rules that Venusta checks:

| Tool | Venusta refuses the call when |
|---|---|
| `add_expense`, `add_income` | The amount is missing, zero or too large. The category is missing. The date is in the future or more than 10 years ago. There is no active account. |
| `add_transfer` | `from` or `to` is missing, both name the same account, or the accounts hold different currencies and `received` is missing |
| `add_loan` | `direction` or `person` is missing. The due date is not after the loan date. |
| `add_loan_payment` | The loan is already paid off, or the amount is more than the amount still owed. A friend with a running account can pay back more |
| `add_investment` | The name matches more than one investment |
| `add_shared_expense` | `group` or `title` is missing |
| `add_settlement` | `from` and `to` are the same member |
| `add_schedule` | `title` is missing, or `repeats` is not one of the four values |
| `set_budget` | The category is missing, or the budget already has that amount |

## Change tools

To change or delete a saved entry, the model first finds it with `find_activity` or `get_details`. Each result gives a `ref`. The model copies that `ref`.

| Tool | Arguments | Result |
|---|---|---|
| `edit_entry` | `ref`, and only the fields that change: `amount?`, `category?`, `account?`, `date?`, `note?`, `title?`, `from?`, `to?`, `person?`, `paid_by?`, `active?` | A card with each changed field, before and after |
| `delete_entry` | `ref` | A card that asks the user to confirm. The model does not ask first. |

A `ref` starts with the kind of record:

| Prefix | Record |
|---|---|
| `personal:` | Expense or income |
| `transfer:` | Transfer between accounts |
| `loan:` | Loan |
| `loan-payment:` | Payment on a loan |
| `investment:` | Investment |
| `group:` | Shared group expense |
| `settlement:` | Group settlement |
| `schedule:` | Bill or subscription |
| `budget:` | Monthly budget |

- A transfer between two currencies keeps its amounts and accounts. `edit_entry` changes only its date and note.
- An entry split into items keeps the amount of its items. `edit_entry` refuses a new amount for it.
- A delete card warns when the delete has side effects. Examples: a scheduled payment becomes unpaid again, or a loan's payments are deleted with it.
- A card on screen that is not saved is not in the ledger. To correct it, the model calls the same add tool again with all values. The new card replaces the old one.

## Read tools

| Tool | Arguments | Returns |
|---|---|---|
| `find_activity` | `kind`, `period?`, `start?`, `end?`, `category?`, `account?`, `text?`, `group_by?`, `sort?` | Past entries and totals |
| `get_details` | `area`, `name?` | Balances, loans, cards, schedules, investments, groups, budgets or settings |

`find_activity` values:

| Argument | Values |
|---|---|
| `period` | `TODAY`, `THIS_MONTH`, `LAST_MONTH`, `LAST_30_DAYS`, `THIS_YEAR` |
| `start`, `end` | `YYYY-MM-DD`. If `end` is not sent, it is today. `end` without `start` or `period` is refused. |
| `period` with `start` or `end` | When one contains the other, the narrower one counts. A `start` of today does not narrow the period. Other combinations are refused. |
| `kind` | `spending`, `income`, `transfer`, `loan`, `investment`, `all`. A search for the largest or smallest entry without it is refused |
| `text` | Words in the note or title, or an exact amount |
| `group_by` | `category`, `account`, `month`, `day`, `year` |
| `sort` | `newest` (default), `oldest`, `largest`, `smallest` |

`find_activity` result:

| Field | Holds |
|---|---|
| `covers` | Whether the result has every kind of entry, or only the kind that was asked for |
| `count`, `entriesShown` | Entries found, and how many are listed when not all are |
| `totals` | `spent` and `earned`; `moneyIn` and `moneyOut` when they differ, except for spending or income |
| `groups` | With `group_by`: the same totals for each group |
| `entries` | `date`, `kind`, `title`, `amount`, `ref`, and the category, account, person or note when there is one |

On this phone, a result is emptied when the chat fills half of the model's context ([ADR 0016](adr/0016-the-phone-uses-the-nimbus-ai-sdk.md)).

Each entry, loan and bill has a `note` when the user wrote one. It is on one line and at most 100 characters.

An amount is in the currency of its account. A total names every currency that has an amount, such as `EUR 55.00 and INR 500.00`, and never adds two currencies. An entry between two currencies is listed once in each.

`get_details` areas:

| `area` | Returns |
|---|---|
| `status` | Balances, totals, available money and upcoming payments. `incomplete` names entries that still need the amount in the other currency |
| `loans` | Each loan, with a sentence that says who owes whom and when the next payment is |
| `cards` | Credit cards and their balances |
| `schedules` | Bills and subscriptions, with due dates |
| `investments` | Investments and their values |
| `groups` | Groups, members and who owes whom |
| `budgets` | Budgets and the amount used this month |
| `settings` | The settings that `change_setting` can change |

## Chart tool

The model names the records, and Venusta fills in the values ([ADR 0018](adr/0018-venusta-fills-in-the-charts.md)). The chart is the whole answer: it ends the turn, and the model writes nothing about it.

| Tool | Arguments | Result |
|---|---|---|
| `show_chart` | `type`, `title`, `data`, `by?`, `period?`, `start?`, `end?`, `x?`, `y?`, `currency?` | A chart in the chat for each currency, with **Save to gallery** |

| Argument | Values |
|---|---|
| `type` | `bar`, `line`, `pie`. A pie with a negative value becomes bars |
| `data` | `spending`, `income`, `income_and_spending`, `balances`, `loans`, `investments`, `own_numbers` |
| `by` | `category`, `account`, `month`, `day`, for `spending` and `income`. Without it: `month` for a line, `category` otherwise |
| `period`, `start`, `end` | As in `find_activity` |
| `x` | The names to compare, such as two accounts. Without it, all of them |
| `y`, `currency` | Only for `own_numbers`: one value for each label in `x`, from the user's message |

## Setting tool

| Tool | Arguments | Result |
|---|---|---|
| `change_setting` | `setting`, `value` | Venusta applies the setting at once. The chat shows Undo. |

| `setting` | `value` |
|---|---|
| `name`, `currency`, `color`, `mode`, `month_start`, `scan_mode` | The new value |
| A Home panel: `cash_needed`, `upcoming`, `investments`, `balances`, `credit_cards`, `loans`, `subscriptions`, `budgets`, `spending_chart` | `on` or `off` |

Venusta refuses any setting whose name contains a security word: lock, password, biometric, fingerprint, server, sync, backup, restore, import, erase, wipe, reset, sign, login, logout, account, privacy, security or cloud. Those settings stay with the user.

## Errors

A refused call returns `status: ERROR` with a code, the mistake and the correction. If the error is retryable, the model sends a corrected tool call. If not, it gives a final answer.

| Code | Meaning | Retryable |
|---|---|---|
| `MISSING_ARGUMENT` | A required argument is missing | Yes |
| `INVALID_ARGUMENT` | A value is not allowed, such as a zero amount | Yes |
| `INVALID_ENUM` | A value is not in the list, such as an unknown `kind` | Yes |
| `INCOMPLETE_DATE_RANGE` | `end` was sent without `start` | Yes |
| `FUTURE_DATE` | The date is after today | Yes |
| `OUT_OF_RANGE` | The amount or date is outside the limits | Yes |
| `AMBIGUOUS_REFERENCE` | A name matches more than one record | Yes |
| `UNKNOWN_TOOL` | The tool does not exist | Yes |
| `NOT_FOUND` | The record or account does not exist | Some cases |
| `NOT_ALLOWED` | The change is not permitted, such as a security setting | No |
| `NOT_ON_THIS_PHONE` | The tool runs only on the server assistant | No |
| `NO_CHANGE` | The value is already set | No |
| `NOTHING_OWED` | The loan is already paid off | No |
| `NOTHING_TO_CHART` | The records have no such values | No |
| `NUMBERS_NOT_GIVEN` | `own_numbers` has a number that the user did not write | Yes |
| `INTERNAL_TOOL_ERROR` | Venusta could not complete the read | No |

## Photos are not a tool

A photo of a receipt or a screenshot does not go to the chat model. Venusta reads it in its own steps:

1. The vision model writes down the text on the image.
2. Venusta reads the merchant, date, total, items and payment line from that text.
3. If the phone has text recognition, Venusta compares a second read of the total.
4. The model chooses a category for each item.
5. Venusta shows one card. Missing or unclear details show as warnings on the card.

The card's account follows the payment line: Cash for "CASH" or "BAR", and an account named after the card brand for "VISA" or "MASTERCARD". With no match, it uses the first active account.

## What the assistant cannot do

- Save anything without the user's tap on a card
- Move real money
- Sign in, change the server, sync, back up, restore, lock the app or erase data
- Change a security setting
