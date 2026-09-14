"""Lesson 2: send one input to an LLM and print its text output."""

import os


PROMPT = (
    "Explain the observe-think-act loop in exactly one sentence "
    "for a beginner."
)


def call_groq():
    """Call a model through Groq's Chat Completions API."""
    try:
        from groq import Groq
    except ModuleNotFoundError as error:
        raise SystemExit(
            "The Groq SDK is not installed. Run: "
            "python -m pip install -r requirements.txt"
        ) from error

    model = os.getenv("GROQ_MODEL", "openai/gpt-oss-20b")
    client = Groq()
    response = client.chat.completions.create(
        model=model,
        messages=[{"role": "user", "content": PROMPT}],
    )
    return "Groq", model, response.choices[0].message.content


def call_openai():
    """Call a model through OpenAI's Responses API."""
    try:
        from openai import OpenAI
    except ModuleNotFoundError as error:
        raise SystemExit(
            "The OpenAI SDK is not installed. Run: "
            "python -m pip install -r requirements.txt"
        ) from error

    model = os.getenv("OPENAI_MODEL", "gpt-5.6")
    client = OpenAI()
    response = client.responses.create(model=model, input=PROMPT)
    return "OpenAI", model, response.output_text


def main():
    """Prefer Groq when configured, otherwise use OpenAI."""
    if os.getenv("GROQ_API_KEY"):
        provider, model, output = call_groq()
    elif os.getenv("OPENAI_API_KEY"):
        provider, model, output = call_openai()
    else:
        raise SystemExit(
            "No API key is set. Define GROQ_API_KEY or OPENAI_API_KEY as an "
            "environment variable; never paste a key into this file."
        )

    print(f"PROVIDER: {provider}")
    print(f"MODEL: {model}\n")
    print("INPUT")
    print(PROMPT)
    print("\nOUTPUT")
    print(output)


if __name__ == "__main__":
    main()
