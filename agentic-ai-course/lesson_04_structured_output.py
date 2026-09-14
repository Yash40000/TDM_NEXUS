"""Lesson 4: make an LLM decision safe for Python to consume."""

import json
import os

from groq import Groq


MODEL = os.getenv("GROQ_MODEL", "openai/gpt-oss-20b")

# This observation is the current state seen by the agent.
WORLD_STATE = {
    "has_water": True,
    "water_is_hot": False,
    "tea_is_ready": False,
}

# JSON Schema defines the exact response shape that Python will receive.
ACTION_SCHEMA = {
    "type": "object",
    "properties": {
        "action": {
            "type": "string",
            "enum": ["fill_kettle", "boil_water", "steep_tea", "finish"],
        },
        "reason": {"type": "string"},
        "goal_complete": {"type": "boolean"},
    },
    "required": ["action", "reason", "goal_complete"],
    "additionalProperties": False,
}

SYSTEM_INSTRUCTION = """You select the next action for a tea-making agent.
Follow these rules in order:
1. If has_water is false, choose fill_kettle.
2. Otherwise, if water_is_hot is false, choose boil_water.
3. Otherwise, if tea_is_ready is false, choose steep_tea.
4. Otherwise, choose finish.
Set goal_complete to true only when the action is finish.
Give a brief reason."""


def main() -> None:
    if not os.getenv("GROQ_API_KEY"):
        raise SystemExit(
            "GROQ_API_KEY is missing. Set it in this PowerShell window, then rerun."
        )

    client = Groq()
    response = client.chat.completions.create(
        model=MODEL,
        messages=[
            {"role": "system", "content": SYSTEM_INSTRUCTION},
            {"role": "user", "content": json.dumps(WORLD_STATE)},
        ],
        response_format={
            "type": "json_schema",
            "json_schema": {
                "name": "agent_decision",
                "strict": True,
                "schema": ACTION_SCHEMA,
            },
        },
    )

    # The API returns JSON text; json.loads converts it to a Python dictionary.
    raw_json = response.choices[0].message.content or "{}"
    decision = json.loads(raw_json)

    print("WORLD STATE")
    print(json.dumps(WORLD_STATE, indent=2))
    print("\nSTRUCTURED DECISION")
    print(json.dumps(decision, indent=2))
    print(f"\nPYTHON CAN USE: decision['action'] == {decision['action']!r}")


if __name__ == "__main__":
    main()
