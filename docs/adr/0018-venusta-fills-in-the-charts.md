# ADR 0018: Venusta fills in the charts

| Field | Value |
|---|---|
| Status | Accepted |
| Version | Unreleased |
| Builds on | [ADR 0012](0012-internal-tool-registry.md), [ADR 0017](0017-postings-are-the-only-calculation.md) |

**Decision:** The assistant names the chart: its type, its title, and which records it shows. Venusta takes the labels and the values from the ledger and draws the chart in the chat. The model sends values only for numbers that the user typed.

**Reason:** A chart with one wrong value looks as convincing as a correct one.

Gemma 4 E4B, made-up test ledger, chart questions of the assistant eval:

| Option | Observed | Result |
|---|---|---|
| The model sends all labels and values | It gave one entry as the total of its category, and added months up wrongly | Rejected |
| The same, and Venusta refuses values that are not in its look-ups | No wrong chart in the last runs, but 8 of 9 cases passed, with up to 4 tool calls for one chart | Rejected |
| The model names the records | 9 of 9 cases passed, each chart with 1 tool call | Chosen |

| Rule | How it is enforced |
|---|---|
| Two currencies are never in one chart | Each currency gets its own chart |
| Nothing is left out silently | A pie has at most 7 parts and a bar chart 15. The smallest ones share the part "All others" |
| Typed numbers are the user's | A number that is not in the user's message is refused |
| No answer about a missing chart | An answer after a refused chart goes back to the model once. Then Venusta says that it could not draw it |
| The chart is the answer | A chart ends the turn. The model is not asked to describe it |
| A chart stays private | It is stored encrypted with its message. A picture leaves the app only when the user taps **Save to gallery** |

## Limits

| Limit | Effect |
|---|---|
| No words with a chart | A question in the same message as a chart may get no written answer. It needs its own message |
| One series for each chart | Income and spending for each month cannot be in one chart |
| At most 31 days or months | A longer time needs a shorter period, or months instead of days |
| Saving needs Android 10 | On Android 8 and 9 the button is not shown |
