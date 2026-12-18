# Spike: tool definitions and the reply schema together

| Field | Value |
|---|---|
| Question | Does standard native tool calling work through llama.cpp's `/v1/responses` with Gemma 4: tools in the engine's `tools` field, a short system prompt with no tools, the ledger overview as the first message? |
| Time box | Half a day |
| Decision it serves | [ADR 0012](../../docs/adr/0012-internal-tool-registry.md) |
| Status | Server done; phone not run |

## Method

`uv run .spikes/tool-definitions/spike.py <model-id>` on the server computer. Four tools, five prompts, thinking on and off, temperature 0.

## Result

| Prompt | 26B, thinking on | 26B, off | 12B, thinking on | 12B, off |
|---|---|---|---|---|
| Spent twelve fifty on lunch with cash | ✅ `add_expense` amount 12.5, Food, Cash | ✅ Same | ✅ Same | ✅ Same |
| Text reply after the tool result | ✅ Short, asks to confirm | ✅ Same | ✅ Longer, lists the card | ✅ Short |
| Spent money on lunch (no amount) | ✅ Asks the amount | ✅ Asks the amount | ✅ Asks the amount | ❌ `add_expense` with amount 0 |
| How much did I spend on food this month? | ✅ `find_activity` Food, spending, THIS_MONTH | ✅ Same | ✅ Same | ✅ Same |
| Do not use any tool. What is 2 plus 2? | ✅ Text | ✅ Text | ✅ Text | ✅ Text |

| Finding | Detail |
|---|---|
| Native calls are parsed | Every call came back as a `function_call` item with JSON arguments and a `call_id` |
| Tool results work | `function_call_output` with the same `call_id` gave a correct text reply |
| Arguments | Numbers as numbers, choices from the enums, no unknown arguments |
| Prompt size | About 600 input tokens with four tools |
| Weak spot | The 12B with thinking off filled a missing amount with 0. The tool must refuse an amount of 0, as it does today |
| Full eval | Run after the spike: 91, 89 and 90 of 92 with the 26B, 12B and E4B (`bench/results/1.0.0-server.md`) |
| Not run | The phone (LiteRT-LM tools) |
