# ADR 0017: Postings are the only money calculation

| Field | Value |
|---|---|
| Status | Accepted |
| Version | Unreleased |
| Requirements | R-95, NFR-001, Issue #34 |
| Builds on | [ADR 0010](0010-double-entry-ledger-in-any-currency.md) and the [money model](../MONEY_MODEL.md). Two parts of ADR 0010 are dropped: the stored monthly totals, and totals converted to one currency |

**Decision:** Every saved record becomes one entry with postings that add up to zero in each currency. Every balance, statement, Home figure, report and assistant answer adds up these postings. No other balance rule stays in the app. Every currency has its own totals. Only an entry that moves money between two currencies has an exchange rate, which its two real amounts give.

**Reason:** Accounts, loans, groups, investments and reports each had their own rules. The same event was calculated in several places, and accounts in other currencies were added to totals one to one. A converted total would change every day although no money moved, and it would not match any bank statement.

## How it works

```text
saved records ─▶ one posting rule for each kind of record ─▶ journal ─▶ balances, statements, Home, reports, assistant
```

| Component, in `ledger/` | Responsible for |
|---|---|
| Journal | Entries, postings and accounts. Refuses an entry that does not add up to zero. Gives the balance of an account on a date |
| Personal book | The posting rule of each record: expense, income, transfer, loan, repayment, shared expense, settlement, investment, opening balance |
| Group book | The balance of every member of a shared group |
| Business book | Cash, profit, assets and debts of a startup |
| Figures | Overall, Personal, owed to you, spent and the other Home figures, once for each currency |

## What changes in the figures

| Case | Before | After |
|---|---|---|
| Accounts in one currency, no future dates | — | The same figures |
| Account in another currency | Added one to one | Has its own totals, next to those of the home currency |
| Budgets | Counted spending in every currency one to one | Count spending in the home currency |
| A repayment or group entry with a future date | Changed the debt at once, and the cash later | Changes both on its date |
| A shared expense, repayment or investment paid from an account in another currency | Took the number without conversion | Takes the amount that really left or reached the account, which the user enters |

## Options considered

| Option | Why not chosen |
|---|---|
| Convert totals to the home currency (IAS 21) | Needs a rate for every day, and the total moves without a transaction. A company needs one reporting currency; one person can read two amounts |
| Save the postings in the database | A second copy that can disagree with the records. The records already hold everything |
| Keep monthly totals for speed | Also a second copy. To be added only if a measurement on the phone shows a need |
| Send postings to the server | The server stores records and calculates no balance, so it needs no change |

## Consequences

| Effect | Detail |
|---|---|
| ✅ Benefit | One rule for each kind of record, and one way to read a balance |
| ✅ Benefit | Records, backups and the sync format stay readable. Four kinds of records get one optional field, the real amount in the account's currency |
| ⚠️ Cost | There is no single figure for all money. Exchange rates that were entered for totals are removed from the phone |
| ⚠️ Cost | The journal is built again after each change. The time is measured on the phone with a large ledger |
| ⚠️ Cost | Every figure is touched. The old and the new figures are compared on many generated ledgers before the old rules are deleted |
