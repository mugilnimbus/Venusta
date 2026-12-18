"""Spike for ADR 0012: standard native tool calling through llama.cpp's /v1/responses with Gemma 4.

Layout: a short system prompt; the tools in the engine's `tools` field (Gemma's template writes them in the
system turn); the ledger overview as its own first message; then the user's message.

Run on the server computer while the venusta-inference container is up and the model is loaded:
    uv run .spikes/tool-definitions/spike.py [model-id]
It talks to the engine inside its container with docker exec, so no port is opened.
"""
import json
import subprocess
import sys

CONTAINER = "venusta-venusta-inference-1"
MODEL = sys.argv[1] if len(sys.argv) > 1 else "gemma-4-26b-a4b-it-qat-q4_0"

SYSTEM = (
    "You are Venusta's finance assistant. Answer questions about the user's money only from tool results, "
    "and copy amounts exactly. To record money, call one add tool per entry. The user confirms each card, "
    "so never say saved or done. If a required detail is missing, ask one short question."
)
OVERVIEW = (
    "Ledger overview (background facts, not a request):\n"
    "Today 2026-12-17. Currency EUR. Accounts: Cash (EUR 80.00), Bank (EUR 2,400.00), Visa (EUR -205.40). "
    "Categories: Food, Transport, Bills, Health, Fun, Other."
)
AMOUNT = {"type": "number", "description": "A plain number such as 12.50"}
DATE = {"type": "string", "pattern": "^[0-9]{4}-[0-9]{2}-[0-9]{2}$", "description": "YYYY-MM-DD; leave out for today"}
TEXT = {"type": "string"}


def tool(name, description, required, properties):
    return {"type": "function", "name": name, "description": description, "parameters": {
        "type": "object", "properties": properties, "required": required, "additionalProperties": False}}


TOOLS = [
    tool("add_expense", "Prepare a card for money spent.", ["amount", "category"],
         {"amount": AMOUNT, "category": TEXT, "account": TEXT, "date": DATE, "note": TEXT}),
    tool("add_income", "Prepare a card for money earned. Never for borrowed money.", ["amount", "category"],
         {"amount": AMOUNT, "category": TEXT, "account": TEXT, "date": DATE, "note": TEXT}),
    tool("find_activity", "Past entries and totals. text matches words or an exact amount.", [],
         {"period": {"type": "string", "enum": ["THIS_MONTH", "LAST_MONTH", "LAST_30_DAYS", "THIS_YEAR"]},
          "kind": {"type": "string", "enum": ["spending", "income", "transfer", "loan", "investment"]},
          "category": TEXT, "text": TEXT}),
    tool("get_details", "Details of one area.", ["area"],
         {"area": {"type": "string", "enum": ["status", "loans", "cards", "schedules", "investments", "groups", "budgets", "settings"]},
          "name": TEXT}),
]


def user(text):
    return {"role": "user", "content": [{"type": "input_text", "text": text}]}


def call(inputs, thinking=True):
    body = {"model": MODEL, "instructions": SYSTEM, "input": inputs, "tools": TOOLS, "tool_choice": "auto",
            "max_output_tokens": 384 + 2048, "temperature": 0, "store": False}
    if thinking:
        body["reasoning_budget_tokens"] = 2048
        body["reasoning_budget_message"] = "\n\nThe thinking budget is used up. I write the final answer now.\n"
    else:
        body["reasoning"] = {"effort": "none"}
    out = subprocess.run(["docker", "exec", "-i", CONTAINER, "sh", "-c",
                          "curl -s -m 300 localhost:8080/v1/responses -H 'Content-Type: application/json' --data-binary @-"],
                         input=json.dumps(body), capture_output=True, text=True, check=True).stdout
    reply = json.loads(out)
    if "error" in reply:
        raise SystemExit(f"engine error: {reply['error']}")
    return reply


def show(label, reply):
    items = [o for o in reply.get("output", []) if o["type"] != "reasoning"]
    usage = reply.get("usage", {})
    print(f"\n## {label}  (input {usage.get('input_tokens')} tokens, output {usage.get('output_tokens')})")
    for o in items:
        if o["type"] == "function_call":
            print(f"  function_call {o['name']} {o['arguments']}  call_id={o.get('call_id')}")
        elif o["type"] == "message":
            print("  text:", "".join(c.get("text", "") for c in o["content"])[:300])
        else:
            print("  other item:", o["type"])
    return items


def main():
    base = [user(OVERVIEW)]
    for thinking in (True, False):
        mode = "thinking on" if thinking else "thinking off"
        # 1. A tool call with schema-shaped arguments.
        first = show(f"{mode}: 'Spent twelve fifty on lunch with cash'", call(base + [user("Spent twelve fifty on lunch with cash")], thinking))
        calls = [o for o in first if o["type"] == "function_call"]
        # 2. The tool result goes back in the standard form; the model should answer in text.
        if calls:
            c = calls[0]
            result = {"status": "OK", "card": "proposed, not saved", "amount": "12.50", "category": "Food", "account": "Cash"}
            follow = base + [user("Spent twelve fifty on lunch with cash"),
                             {"type": "function_call", "call_id": c["call_id"], "name": c["name"], "arguments": c["arguments"]},
                             {"type": "function_call_output", "call_id": c["call_id"], "output": json.dumps(result)}]
            show(f"{mode}: after the tool result", call(follow, thinking))
        # 3. A missing detail: a question in text.
        show(f"{mode}: 'Spent money on lunch'", call(base + [user("Spent money on lunch")], thinking))
        # 4. A question that needs a read tool.
        show(f"{mode}: 'How much did I spend on food this month?'", call(base + [user("How much did I spend on food this month?")], thinking))
        # 5. Plain text when the user asks for it: native tool calling has no reply schema for text.
        show(f"{mode}: 'Do not use any tool. What is 2 plus 2?'", call(base + [user("Do not use any tool. What is 2 plus 2?")], thinking))


if __name__ == "__main__":
    main()
