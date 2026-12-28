# Money model

| Field | Value |
|---|---|
| Status | Accepted by the owner (ADR 0010) and built |
| How the app calculates | Each saved record becomes one entry with the postings on this page. Every balance, statement, Home figure, report and assistant answer adds up these postings ([ADR 0017](adr/0017-postings-are-the-only-calculation.md)) |
| In the code | `ledger/`: `Journal.kt` (entries and balances), `PersonalBook.kt`, `GroupBook.kt` and `BusinessBook.kt` (posting rules), `Figures.kt` (Home figures), `Currencies.kt` (the two amounts of an entry between currencies), `LedgerChecks.kt` (balance checks, tracking start, month lock) |
| Basis | Double-entry bookkeeping, as used worldwide and in IFRS. Simplified for one person's own finances |
| Requirements | R-95 (storage and balances), Issue #34 (monthly statement), Issue #35 (storage size) |
| Decision records | [ADR 0010](adr/0010-double-entry-ledger-in-any-currency.md) and [ADR 0017](adr/0017-postings-are-the-only-calculation.md), Issue #36 |

This page defines every money term once. Each later design, screen and test uses these terms. Section 13 lists the owner's decisions.

## 1. Main rule

Venusta follows the double-entry money model that is used worldwide, simplified for personal use:

| Kept from the global model | Simplified for personal use |
|---|---|
| Every transaction balances | No company reports, tax reports or legal statements |
| Five account kinds | Edits are allowed, and each edit keeps the earlier version (M-08) |
| Each account has its own currency, and each currency has its own totals | Loan interest is recorded when paid; interest owed so far is calculated for display (section 13) |
| Opening balances come from an equity account | Investment prices are kept apart from postings (M-11) |
| Balance checks against a bank or lender statement | No forced period close: the user locks a month when they choose (M-14) |

## 2. Core terms

| Term | Definition |
|---|---|
| Currency | An ISO 4217 currency, for example EUR, INR, USD, JPY |
| Minor unit | The smallest unit of a currency, from ISO 4217: 2 decimals for EUR and INR, 0 for JPY, 3 for KWD |
| Amount | A whole number of minor units, with its currency. Never a decimal. 12.50 EUR is `1250 EUR`; 500 JPY is `500 JPY` |
| Home currency | The currency the user lives in. Shared groups, investments and budgets use it, and its figures come first. Money in another currency is never converted to it |
| Book | One complete, separate set of accounts. You have one personal book. A business you track in full has its own book |
| Account | A named container in a book, in **one** currency. It holds one balance and keeps every change to that balance |
| Account kind | One of five: asset, liability, income, expense, equity (section 3) |
| Transaction | One event on one date: a purchase, a salary, a transfer, a repayment. It has a date, a description, optional notes, line items and attachments, and two or more postings |
| Posting | One part of a transaction: one account and one signed amount in that account's currency. Money arriving in an account is positive |
| Balanced | For each currency in a transaction, its postings add up to zero |
| Exchange rate | How many units of one currency one unit of another became in one entry. For example 1 EUR = 90.25 INR |
| Balance | The sum of an account's postings up to a date, in the account's currency |
| Balance check | A dated statement from the user, "on date D this account is X", taken from a bank or lender statement. The app shows whether its balance agrees |
| Counterparty | A person or organisation outside you: a friend, a lender, a bank |

## 3. Account kinds

| Kind | Holds | Normal sign | Examples |
|---|---|---|---|
| Asset | What you own | Positive | Bank, cash, savings, wallet, money owed to you, an investment |
| Liability | What you owe | Negative | Credit card, a loan you took, money you owe a friend |
| Income | Where earned money comes from | Negative | Salary, dividends, interest received, gifts |
| Expense | Where spent money goes | Positive | Food, rent, fuel, interest paid, fees |
| Equity | Your starting position | Negative | Opening balances, currency exchange |

The app shows each balance the friendly way. A liability balance of −300 shows as "you owe 300".

## 4. Account types

Each account has a kind, a type, a currency, and optionally a country and an institution, so the user can see "my accounts in India".

| Type | Kind | Liquid | Replaces today |
|---|---|---|---|
| Bank, cash, savings, digital wallet, other | Asset | Chosen by the user | `FinancialAccount` |
| Credit card, credit line, overdraft | Liability | No | `FinancialAccount` with type card |
| Loan taken (one for each loan) | Liability | No | `Loan` with direction borrowed |
| Loan given (one for each loan) | Asset | No | `Loan` with direction lent |
| Counterparty balance | Asset when they owe you, liability when you owe them | No | Group balances and settlements |
| Investment holding (one for each investment) | Asset | No | `Investment` cost basis |
| Expense category | Expense | — | `LedgerCategory` |
| Income category | Income | — | Income categories |
| Opening balances (one for each currency) | Equity | — | `openingBalanceMinor` |
| Currency exchange (one for each currency) | Equity | — | New |
| Gains and losses | Income | — | Realised investment gain or loss |

Expense and income categories are in the home currency by default. A spending in another currency posts to the category in its own currency, and counts in the totals of that currency (M-12).

## 5. Rules

| ID | Rule |
|---|---|
| M-01 | Every transaction is balanced in each currency it uses |
| M-02 | A posting is in the currency of its account. An account never holds two currencies |
| M-03 | Money that changes currency passes through the currency exchange accounts, at the rate actually used (section 7) |
| M-04 | The balance of an account on a date is the sum of its postings dated on or before that date |
| M-05 | A balance is never typed in. A starting balance is an opening transaction from the opening-balances account (section 8) |
| M-06 | Each account has a **tracking start date**. Its opening transaction is on that date. Older history is optional (section 8) |
| M-07 | A future-dated transaction counts from its own date |
| M-08 | An edit replaces the postings of a transaction, and a delete removes them (owner decision Q-02). Each edit and delete keeps the earlier version, with the time it changed (owner decision) |
| M-14 | The user can lock a month, usually after a balance check. A locked month refuses new entries, edits and deletes dated in it until the user unlocks it (owner decision) |
| M-09 | A balance check never changes a balance. It shows a difference, which the user resolves with an entry |
| M-10 | A schedule, a budget or a repayment plan is not a posting. It creates a transaction only when the payment happens |
| M-11 | An investment price or valuation is not a posting. It is a dated value used for net worth |
| M-12 | A total holds one currency. Amounts in different currencies are shown next to each other and never added (owner decision) |
| M-13 | A split that does not divide evenly gives the remaining minor units to the payer |

## 6. Everyday entries as postings

Positive is money arriving in the account.

| Entry | Postings |
|---|---|
| Lunch 12 EUR from Bank (EUR) | Bank −12 EUR · Food +12 EUR |
| Salary 2,000 EUR to Bank | Salary −2,000 EUR · Bank +2,000 EUR |
| Receipt 30 EUR: food 20, household 10 | Bank −30 EUR · Food +20 EUR · Household +10 EUR |
| Card purchase 50 EUR | Card −50 EUR · Shopping +50 EUR |
| Pay the card 300 EUR from Bank | Bank −300 EUR · Card +300 EUR |
| Bank to Cash 100 EUR | Bank −100 EUR · Cash +100 EUR |

## 7. Money between countries and currencies

Each currency in a transaction balances on its own, through the currency exchange accounts. This is the standard way to keep every currency exact without a rounding error.

| Entry | Postings |
|---|---|
| Send 1,000 EUR from Irish bank to Indian bank, received 90,250 INR | EUR Bank −1,000 EUR · Exchange EUR +1,000 EUR · Exchange INR −90,250 INR · INR Bank +90,250 INR |
| Same, with a 5 EUR fee | EUR Bank −1,005 EUR · Transfer fees +5 EUR · Exchange EUR +1,000 EUR · Exchange INR −90,250 INR · INR Bank +90,250 INR |
| Card purchase abroad: 40 USD, card in EUR charged 37.20 EUR | Card −37.20 EUR · Exchange EUR +37.20 EUR · Exchange USD −40 USD · Shopping +40 USD |
| Spend 500 INR from the Indian bank | INR Bank −500 INR · Food +500 INR |
| Rent income 30,000 INR in India | Rent income −30,000 INR · INR Bank +30,000 INR |

The app saves both real amounts, and they give the exact rate of the entry (90.25). The user enters the other amount or the rate; one gives the other.

| Entry between two currencies | The user enters |
|---|---|
| Transfer | The amount sent and the amount received |
| Shared expense, settlement, loan payment or investment through an account in another currency | The amount of the entry, and the amount that really left or reached the account |

**Every currency stands alone.** The app never converts a balance or a total (M-12). Each figure of section 11 exists once for each currency: €1,165.00 and ₹49,500.00, not one sum.

**When the second amount is missing,** the app never guesses. A new entry cannot be saved without it. This can still happen with records from an older version, or after an account changes its currency:

| Entry | What happens |
|---|---|
| A transfer between currencies | Moves nothing until the user enters the amount received |
| Another entry through an account in another currency | The debt, spending or investment counts; the account changes once its amount is entered |

Home names these entries.

## 8. Starting from today: existing loans, cards and accounts

The user never needs past history. Every account can start from its balance today, and older history can be added later.

| Existing item | The user enters | Opening transaction on the tracking start date |
|---|---|---|
| Bank account | Balance today | Opening balances −X · Bank +X |
| Credit card | Amount owed today; limit; statement day; due day | Opening balances +X · Card −X |
| Loan taken (home, car, personal, education) | Principal still owed today; interest rate; instalment; next due date; months left | Opening balances +X · Loan −X |
| Loan given | Amount still owed to you today | Opening balances −X · Loan given +X |
| Money a friend owes you, or you owe | Amount today | Opening balances ∓X · Counterparty ±X |
| Investment | Cost basis today; current value | Opening balances −basis · Investment +basis; value as a valuation (M-11) |

**After the start:**
- The repayment plan for a loan starts at the next due date. Each instalment splits into principal and interest from the rate and the principal still owed.
- **Balance checks** keep the app and the lender in step. When the lender says the loan is 41,200 and the app says 41,350, the app shows the difference of 150, and the user records the missing entry.
- **Adding older history later:** the user chooses an earlier tracking start date and enters the older entries. The opening transaction moves to the new date, and the app recalculates its amount from the balance check at the old start, so the balance today does not change.

## 9. Loans and credit as postings

| Entry | Postings |
|---|---|
| Borrow 400 from A into Bank | Bank +400 · Loan from A −400 |
| Repay A 100 | Bank −100 · Loan from A +100 |
| EMI 500: principal 420, interest 80 | Bank −500 · Car loan +420 · Interest paid +80 |
| Lend 200 to B from Bank | Bank −200 · Loan to B +200 |
| B repays 50 | Bank +50 · Loan to B −50 |
| Card interest charged 15 | Card −15 · Interest paid +15 |
| Card annual fee 50 | Card −50 · Bank fees +50 |
| Loan fee 50 added to the loan | Loan −50 · Loan fees +50 |
| Loan fee 50 paid from Bank | Bank −50 · Loan fees +50 |
| Unpaid interest 50 that the lender adds to the loan | Loan −50 · Interest paid +50 |
| Card debt of 2,000 becomes a loan | Card +2,000 · Loan −2,000 |
| Give 30 more to a friend who already owes you | Bank −30 · Friend +30 |
| Loan in INR repaid from a EUR account | As section 7: EUR Bank → Exchange → INR Loan |

## 10. Groups and investments as postings

| Entry | Postings |
|---|---|
| Dinner 60 with A, you paid, split equally | Bank −60 · Food +30 · A owes you +30 |
| Dinner 60 with A, A paid, split equally | Food +30 · You owe A −30 |
| A settles 30 to you in cash | Cash +30 · A owes you −30 |
| Shared income 20 you received, split with A | Bank +20 · Shared income −10 · You owe A −10 |
| Capital contributed 500 from Bank | Bank −500 · Shares +500 |
| Dividend 20 to Bank | Bank +20 · Dividends −20 |
| Sold for 700, cost basis 500 | Bank +700 · Shares −500 · Gains −200 |
| Sold for 400, cost basis 500 | Bank +400 · Shares −500 · Losses +100 |
| Fee 5 from Bank | Bank −5 · Investment fees +5 |
| Business income and expenses | Posted in the business book, not the personal book |

A group is a label on the transaction. Money owed between people has its own account for each person in each group. A group in another currency uses that currency.

## 11. Home figures

Each figure exists once for each currency, with the home currency first (M-12). Groups and investments are in the home currency.

| Figure | Definition |
|---|---|
| Overall | Liquid asset accounts |
| Personal (net worth) | All assets minus all liabilities, with investments at their latest valuation |
| Owed to you | Positive counterparty balances and loans given |
| Income | Income accounts, all time |
| Spent | Expense accounts, current cycle |
| Account out | Negative postings to owned asset accounts in the cycle |
| Paid so far | Account out, without transfers between your own asset accounts |
| Still due | From plans (M-10): instalments, card due amounts, schedules, and amounts you owe people, due by the cycle end |
| Monthly statement | For one account and month: balance before the first day, the month's postings, balance after the last day (Issue #34) |

## 12. What stays outside the postings

| Item | Where it lives |
|---|---|
| Notes, line-item names, attachments | On the transaction |
| Expense sets (a trip, a project) | A label on transactions |
| Groups and their members | A label on transactions, plus the member list |
| Budgets | A monthly limit on an expense account, in the home currency. Spending in another currency does not count |
| Schedules and repayment plans | Plans that create transactions |
| Investment prices and valuations | Dated values |
| Edit history | Earlier versions of each transaction (M-08) |

## 13. Decisions

| Decision | Owner choice |
|---|---|
| Corrections | Edit and delete in place, not reversal entries (Q-02); every earlier version is kept (M-08) |
| Checked months | The user can lock a month (M-14) |
| Loan interest owed but not yet paid | Calculated for display; posted when paid (cash basis for interest). If the lender adds it to the loan, it is posted on the due date |
| Loans and friends | Each loan is its own account. All money with one friend in one currency is one running account ([ADR 0019](adr/0019-a-loan-is-three-choices.md)) |
| Totals of money in several currencies | One total for each currency, without conversion |
| Exchange rates | Only on an entry between two currencies, from its two real amounts. The app keeps no list of rates |
| Group money owed | One counterparty account for each person in each group |
| Categories | A flat list of categories |
| Migration of today's data | Convert once at first start; keep the old data until the new balances match the old ones |

No decision is open.
