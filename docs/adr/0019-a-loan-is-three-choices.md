# ADR 0019: A loan is three choices

| Field | Value |
|---|---|
| Status | Accepted |
| Version | Unreleased |
| Requirements | US-022, R-44, R-94 |
| Builds on | [ADR 0017](0017-postings-are-the-only-calculation.md) and the [money model](../MONEY_MODEL.md) |

**Decision:** Venusta has no separate calculation for each type of loan. A loan has three choices: how interest is counted, how it is repaid, and how the rate changes. One calculation in the ledger turns them into a payment plan. A loan type, such as car loan, only fills in the choices.

**Each loan is its own account.** It has a balance and a list of entries, like a bank account. Money between the user and a friend goes on one running account for each friend and currency.

**Reason:** Lenders combine the same few rules in many ways. A calculation for each type would repeat the same rules, and they would drift apart.

## The choices

| Choice | Options | Loans that exist today |
|---|---|---|
| Interest on | What is still owed (reducing balance), or the first amount for the whole term (flat rate) | What is still owed |
| Days | Real days / 365, real days / 360, or equal months (30/360) | Real days / 365 |
| Repayment | One payment, own dates, fixed monthly, EMI, equal principal, interest-only, balloon, or a running account without dates | Unchanged |
| Rate | One rate, and changes that each start on a date | One rate |
| Unpaid interest | Kept apart, or added to the loan on each due date | Kept apart |

EMI is an equal monthly instalment that holds interest and principal. A balloon loan has a large last payment.

## Presets

A preset only fills in the form. The user can change every choice, and enters the rate from the contract.

| Preset | Repayment | Interest | Also filled in |
|---|---|---|---|
| Car loan | EMI, 60 months | On what is owed, equal months | Down payment. The money goes to the seller, not to an account |
| Personal loan | EMI, 36 months | On what is owed, equal months | The money goes to an account |
| Mortgage | EMI, 300 months | On what is owed, equal months | Down payment, and rate changes shown in the form |
| Credit card debt | Fixed monthly. Venusta calculates the months from the payment | On what is owed, real days / 365, unpaid interest added | The card that holds the debt |
| Friend or family | Running account | None | Borrowed or lent |
| Pay back once | One payment on a date | None | Borrowed or lent |
| Buy now, pay later | Equal instalments, 3 months | None | The money goes to the seller |
| Other | Chosen by the user | Chosen by the user | Nothing |

"Credit card debt" is for a balance that is paid off over time. The amount moves from the card account to the loan, so it is never counted twice. Daily purchases stay in the card account, and the user enters card interest from the statement.

## The running account of a friend

| Rule | Detail |
|---|---|
| One for each friend | More money for the same name and currency becomes an entry on the account that exists |
| Two directions | Money in the direction of the first entry makes the account larger. Money in the other direction makes it smaller |
| The balance can turn | A friend who pays back 5.00 too much is then owed 5.00 |
| No interest, fees or dates | A loan with one of them is a separate account, also with the same friend |
| Shared group expenses | They stay in **Groups** |

## How it works

```text
loan + recorded payments ─▶ payment plan ─▶ next payment, Home, reminders, loan form, assistant
```

| Rule | Detail |
|---|---|
| One plan | Each row has a date, interest, principal, payment and the amount left. Every other loan figure reads it |
| Interest first | A repayment pays the interest up to its day, then the principal. The form and the assistant use the same split |
| Rounding | Each row is rounded to a hundredth. The last payment takes the rest, so the loan ends at exactly zero |
| Rate change | The payment is calculated again so that the last date stays. The user can enter the lender's new payment instead |
| Flat rate | The interest is split evenly over the instalments. It does not get smaller after an extra repayment |
| Fee | Either added to the loan, or paid from an account. Both count as spending in "Loan fees" on their day |
| Lender's balance | It replaces the calculated amount on its day, and the plan continues from there |

## Postings that are new

| Event | Postings |
|---|---|
| Fee of 50 added to the loan | Loan −50 · Loan fees +50 |
| Fee of 50 paid from Bank | Bank −50 · Loan fees +50 |
| Unpaid interest of 50 added to the loan | Loan −50 · Interest paid +50 |
| Card debt of 2,000 becomes a loan | Card +2,000 · Loan −2,000 |
| 30 more for a friend who owes you | Bank −30 · Friend +30 |

Interest that is added to the loan is spending on that day. For all other loans, interest is still spending on the day it is paid.

## Stored data

The loan record gets optional fields. A loan payment gets a kind: a repayment, or an advance that makes a running account larger. A record without them means the last column of the first table, so no record is converted. Rate changes and fees are lists inside the loan. The sync format gets the same fields.

## Options considered

| Option | Why not chosen |
|---|---|
| One calculation for each loan type | Seven copies of the interest rule |
| Save the calculated plan | A second copy that can disagree with the loan and its payments |
| A separate loan for each payment to a friend | Several open balances with one person, and no answer to "how much does Asha owe me?" |
| A separate sync record for each fee and rate change | A loan has few of them, and they have no meaning without it |
| Post interest every day or month for all loans | Changes the Spent figure of loans that exist today |

## Consequences

| Effect | Detail |
|---|---|
| ✅ Benefit | A new combination needs no new code |
| ✅ Benefit | The figures of existing loans stay the same. 4,000 generated loans gave the same balances, interest, next payments, reminders and postings as the old rules |
| Difference | Overdue payments no longer add up to more than what is owed. The old rules asked for too much when the lender's balance was newer than an unpaid date |
| ⚠️ Cost | The server must be updated before the app. An older server refuses a repayment plan that it does not know |
| ⚠️ Cost | Every phone of a user must be updated. An older app cannot read a new repayment plan. It ignores the other new choices, shows wrong interest, reads an advance as a repayment, and removes them when it edits the loan |
| ⚠️ Cost | A repayment recorded by the assistant now splits into interest and principal. Saved repayments keep their split |
