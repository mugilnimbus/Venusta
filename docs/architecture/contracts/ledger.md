# Ledger

**Owns:** every calculation of money: balances, loans, investments, budgets, and spending by category.
**Does not own:** saving records, or showing them.

Code: `android/app/src/main/java/com/venusta/app/ledger`. The rules behind the numbers are in [MONEY_MODEL.md](../../MONEY_MODEL.md).

## Public interface

Every function reads its input and changes nothing. `book` is a `PersonalBook`. Amounts are whole hundredths of a currency (`Long`).

### Books and balances

| Function | Input | Output | Errors |
|---|---|---|---|
| `PersonalBook(state)` | All records | The user's double-entry book: `journal`, `home`, `currencies`, `incomplete` | `IllegalArgumentException` when the postings of an entry do not add up to zero |
| `book.balance(account, day)` | ID or name of an account, a day | The balance at the end of that day. A card shows what is owed | — |
| `Figures(book, today, currency)` | A day and one currency | The Home totals: `available`, `netWorth`, `debt`, `owedToUser`, `cycle`, `cashRequirement` | — |
| `GroupBook(group, currency)` | One shared group | What each member owes | — |
| `accountStatement(book, accountId, month)` | An account and a month | Opening balance, entries, closing balance | `null` for an unknown account |
| `financeActivity(book)`, `activityDetails(activity, book, today)` | The book; one entry | The entries, newest first; the amount and the facts of one entry | — |

### Spending and budgets

| Function | Input | Output | Errors |
|---|---|---|---|
| `entries.totalsByCategory(category, amount)` | Entries of one currency, how to read the category and the amount of one | One `CategoryTotal` for each category, the largest first. Amounts of zero or less are left out. A blank name becomes "Uncategorised" | `ArithmeticException` when a total is too large |
| `budgetUse(budgets, spending)` | The budgets, and the category totals of the current cycle in the home currency | One `BudgetUse` for each budget, by category name, with `spentMinor` | — |

### Loans and planned payments

| Function | Input | Output | Errors |
|---|---|---|---|
| `loanOutstandingPrincipal(loan, state, asOf)` | A loan and a day | The principal still owed, never below zero | — |
| `loanAccruedInterest(loan, state, asOf)` | A loan and a day | Interest by the day up to `asOf`, less the interest already paid | — |
| `loanBalanceWithAccruedInterest(loan, state, asOf)` | A loan and a day | The two numbers above, added | — |
| `loanStanding(loan, state, asOf)` | A loan and a day | What is owed with interest, never below zero, and by whom. A running account turns around when a friend paid back too much | — |
| `loanPlan(loan, state)`, `agreedLoanPlan(loan)` | A loan | Every payment with its date, principal, interest and the amount left: paid and still due; or as agreed | An empty list for a running account |
| `loanStatement(book, loan)` | A loan | Each entry of the loan with what is owed after it, the oldest first | — |
| `splitLoanPayment(loan, state, amount, on)` | An amount that was paid | Interest first, then principal | More than what is owed counts as interest |
| `calculatedLoanPayment(loan)`, `monthsToRepay(loan)` | The terms | The payment for the months; the months for the payment | `null` when the payment never repays the loan |
| `loanProblem(loan)`, `smallestLoanPayment(loan, saved)` | The terms | What is wrong, in words; the smallest payment that covers the interest | `null` when the loan can be saved |
| `runningAccount(state, person, currency)` | A name | The one running account with that person | `null` when there is none |
| `nextLoanDue(loan, state)` | A loan | The first unpaid due date | `null` when no due date is left |
| `expectedLoanPayment(loan, state, due)` | A loan and a due date | The amount of that payment | — |
| `proposedLoanPayment(loan, state, on)` | A loan and the day that the interest runs to | `ProposedLoanPayment`: `principalMinor`, `interestMinor`, and `amountMinor`, which is always their sum | — |
| `plannedLoanPayments(loan, state, end)`, `historicalLoanPayments(loan, count, today)` | A loan and a last day; a number of paid instalments | The instalments that are still due; the ones paid before the loan was recorded | — |
| `upcomingPayments(state, today)`, `tomorrowOutgoing(payments, currency, today)` | All records | The next payment of each loan and schedule; what leaves tomorrow | — |
| `nextScheduledDue(payment)`, `completeScheduledOccurrence`, `reopenScheduledOccurrence`, `rebaseScheduledCompletions` | A schedule | Its next date; the schedule with a date paid, unpaid, or moved | `null` when the schedule is not active |
| `monthlyCycle(today, startDay)` | A day, and the day the cycle starts on | The first and the last day of the cycle | — |

### Investments

| Function | Input | Output | Errors |
|---|---|---|---|
| `investmentSummary(book, investment, asOf)`, `investmentSummaries(book, asOf)` | One investment, or all | Value, cost, return and business figures | — |
| `summaries.totals()` | A list of summaries | `InvestmentTotals`: `currentValueMinor`, `costBasisMinor`, `paidInCapitalMinor`, `totalReturnMinor` | — |
| `businessBook(book, investmentId)` | One business | The book of that business | — |
| `investmentCsv(state, investmentId, start, end)` | A business and a period | Its entries as CSV | — |

### Records, checks and amounts

| Function | Input | Output | Errors |
|---|---|---|---|
| `LedgerRecords`, `RecordChange` | The records before and after an edit | What changed, and how to undo it | — |
| `balanceCheckResult`, `moveTrackingStart`, `openingFromCheck` | A balance check | The difference; the records with a corrected opening | `null` when the correction is not possible |
| `lockedMonthChange(before, after)` | Records before and after | The first change in a locked month | `null` when there is none |
| `state.availableExpenseCategories()`, `state.newCategories(item)`, `state.categoryHistoryExamples(limit)` | All records | The categories to offer; the new ones an entry adds; examples for invoices | — |
| `money(minor, currency, signed)`, `minorInput(minor)`, `parseMinor(text)` | An amount, or typed text | Text for the screen; text for an edit field; an amount | `null` for text that is not an amount with two decimals at most |
| `homeCurrency`, `accountCurrency`, `referenceCurrency`, `accountAmount`, `transferReceivedMinor`, `exchangeRate`, `atRate`, `parseRate`, `moneyInEach` | Records or amounts | Currencies, and the real amounts of an entry between two of them | `null` when the user has not entered the real amount |

## For the front end

| Operation | Screen | The screen needs |
|---|---|---|
| `Figures`, `totalsByCategory`, `budgetUse`, `summaries.totals()` | Home | Every number for one day, one set for each currency |
| `totalsByCategory` | Reports, category list | The entries behind each total |
| `proposedLoanPayment`, `loanOutstandingPrincipal`, `nextLoanDue` | Loan payment form | Values to start with; the user can change them |
| `summaries.totals()`, `investmentSummary`, `businessBook` | Invest | The totals and one investment |

## Examples

Money in these examples is in the home currency.

| Call | Result |
|---|---|
| `totalsByCategory` of Food 8.20, Travel 6.50, Food 1.80 | Food 10.00, then Travel 6.50 |
| `budgetUse` of the budget "Food", with spending "food" 10.00 and "Food" 5.00 | 15.00 spent |
| `proposedLoanPayment` 73 days after a loan of 1,000.00 at 10 percent, monthly payment 100.00 | Principal 80.00, interest 20.00, amount 100.00 |
| The same loan with a custom plan and no due date left | Principal 1,000.00, interest 20.00, amount 1,020.00 |
| `summaries.totals()` of an empty list | Zero for each total |

## Rules

| # | Always true |
|---|---|
| 1 | Money is a whole number of hundredths, never a decimal number |
| 2 | The postings of an entry add up to zero in each currency |
| 3 | Amounts in two currencies are never added |
| 4 | Loan interest follows the terms of the loan. `LoanTerms` is the only place that calculates it |
| 5 | A sum that is too large fails. It never gives a wrong amount |

## Data it owns

None. `records` holds the records, and `storage` saves them.

## Uses

| Component | Function | For |
|---|---|---|
| `records` | `FinanceState` and the record types | Input |
