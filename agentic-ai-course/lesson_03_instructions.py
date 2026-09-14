"""Lesson 3: control an LLM with system instructions and user input."""

import os

from groq import Groq


MODEL = os.getenv("GROQ_MODEL", "openai/gpt-oss-20b")



USER_INPUT = "Explain embeddings in exactly two sentences."
SYSTEM_INSTRUCTION = (
    "You are a senior ML engineer. "
    "Use technical vocabulary and no analogies."
)


def main():
    if not os.getenv("GROQ_API_KEY"):
        raise SystemExit("GROQ_API_KEY is not set in this terminal.")

    client = Groq()
    messages = [
        {"role": "system", "content": SYSTEM_INSTRUCTION},
        {"role": "user", "content": USER_INPUT},
    ]

    response = client.chat.completions.create(
        model=MODEL,
        messages=messages,
    )

    print("SYSTEM INSTRUCTION")
    print(SYSTEM_INSTRUCTION)
    print("\nUSER INPUT")
    print(USER_INPUT)
    print("\nASSISTANT OUTPUT")
    print(response.choices[0].message.content)


if __name__ == "__main__":
    main()
