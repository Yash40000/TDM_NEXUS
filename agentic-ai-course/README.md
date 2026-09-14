# Agentic AI Course

## Lesson 1: From language model to agent loop

### Objective

By the end of this lesson, you will be able to explain the difference between an LLM, a chatbot, a workflow, and an agent, and recognize the three repeating parts of a basic agent loop: **observe, think, act**.

### The four ideas

- **LLM (large language model):** A system that predicts useful text from the text it receives. By itself, it has no chat screen, long-term memory, goal loop, or tools.
- **Chatbot:** A conversational application around a model. It usually adds a user interface and message history, but it may only answer once per message.
- **Workflow:** A program with a path chosen in advance: do A, then B, then C. The inputs can vary, but the program controls the sequence.
- **Agent:** A system given a goal that repeatedly observes its situation, decides what to do next, and acts. Its next step depends on what it observes, so the whole path does not need to be fixed beforehand.

An agent does not have to use an LLM. In this first simulator, ordinary Python rules make the decisions. Later, a real model can replace those rules while the loop stays recognizable.

```text
goal -> observe -> think -> act
          ^                  |
          |__________________|
                 repeat
```

### Practical implementation

Open `lesson_01_agent_loop.py`. Its goal is to make tea. On every loop it:

1. **Observes** a small dictionary representing the world.
2. **Thinks** by selecting one action from deterministic rules.
3. **Acts** by changing the world through a tiny tool function.
4. Repeats until the goal is complete.

### Exercise

Run the simulator and trace how each action changes the next observation.

From this folder, run:

```powershell
python lesson_01_agent_loop.py
```

If `python` is not on PATH in this workspace, the verified local command is:

```powershell
& "C:\Users\yashp\AppData\Local\Programs\Python\Python311\python.exe" lesson_01_agent_loop.py
```

### Expected output

```text
Goal: Make a cup of tea

Step 1
  OBSERVE: water=False, hot=False, tea=False
  THINK:   I need water first.
  ACT:     fill_kettle

Step 2
  OBSERVE: water=True, hot=False, tea=False
  THINK:   The water needs to be hot.
  ACT:     boil_water

Step 3
  OBSERVE: water=True, hot=True, tea=False
  THINK:   The hot water is ready for tea.
  ACT:     steep_tea

Step 4
  OBSERVE: water=True, hot=True, tea=True
  THINK:   The goal is complete.
  ACT:     finish

Result: Tea is ready!
```

### Checkpoint

In one sentence: what makes this program an agent rather than a fixed workflow?

---

## Lesson 2: One LLM call is input to output

### Objective

By the end of this lesson, you will understand what happens in one LLM API call and why a single call is not yet an agent.

### Short explanation

At its simplest, an LLM behaves like a function:

```text
text input -> model -> text output
```

Your Python program sends an input to an API. The model generates a response, and the API returns it to the program. The model only has the context supplied to that request; it does not automatically gain a goal, tools, or an observe-think-act loop.

Unlike the deterministic rules from Lesson 1, model generation is probabilistic. Repeating the same input can produce different wording while preserving the same meaning.

### Practical implementation

`lesson_02_first_llm_call.py` uses whichever provider key is available. It prefers Groq so a Groq key can run the exercise without OpenAI API credit:

1. Groq: `Groq()` reads `GROQ_API_KEY`, `client.chat.completions.create(...)` sends the input, and `response.choices[0].message.content` gives the text.
2. OpenAI: `OpenAI()` reads `OPENAI_API_KEY`, `client.responses.create(...)` sends the input, and `response.output_text` gives the text.

The patterns follow the [Groq text-generation documentation](https://console.groq.com/docs/text-chat) and [official OpenAI developer quickstart](https://platform.openai.com/overview).

### Exercise

First install the SDK from this folder:

```powershell
python -m pip install -r requirements.txt
```

Set one provider key only in the current terminal session. Do not put it in this folder or in chat. For Groq:

```powershell
$courseApiKey = Read-Host "Groq API key" -AsSecureString
$env:GROQ_API_KEY = [System.Net.NetworkCredential]::new("", $courseApiKey).Password
```

Or, for OpenAI:

```powershell
$courseApiKey = Read-Host "OpenAI API key" -AsSecureString
$env:OPENAI_API_KEY = [System.Net.NetworkCredential]::new("", $courseApiKey).Password
```

Then run:

```powershell
python lesson_02_first_llm_call.py
```

If `python` is not on PATH in this workspace, substitute:

```powershell
& "C:\Users\yashp\AppData\Local\Programs\Python\Python311\python.exe" lesson_02_first_llm_call.py
```

### Expected output

The exact answer may vary, but the shape will be:

```text
PROVIDER: Groq
MODEL: openai/gpt-oss-20b

INPUT
Explain the observe-think-act loop in exactly one sentence for a beginner.

OUTPUT
<one model-generated sentence>
```

### Checkpoint

Why might two calls with the same input produce different wording?

---

## Lesson 3: System instructions versus user input

### Objective

By the end of this lesson, you will know how a GenAI application separates persistent model behavior from the current user task.

### Short explanation

Chat-style model APIs accept messages with roles:

- `system`: high-level behavior, expertise, tone, and non-negotiable rules.
- `user`: the current request or data to process.
- `assistant`: a model response, also used when sending conversation history.

The complete list of messages is the model's context for this call. Separating roles makes prompts easier to maintain than combining every rule and request into one string.

### Practical implementation

`lesson_03_instructions.py` sends two messages to Groq:

```python
messages = [
    {"role": "system", "content": SYSTEM_INSTRUCTION},
    {"role": "user", "content": USER_INPUT},
]
```

The system instruction asks for beginner-friendly language and an analogy. The user input asks for exactly two sentences about embeddings. This follows the [Groq role-channel documentation](https://console.groq.com/docs/prompting).

### Exercise

1. Run the original version and read its answer:

```powershell
& $coursePython .\lesson_03_instructions.py
```

2. Change only `SYSTEM_INSTRUCTION` to:

```python
SYSTEM_INSTRUCTION = (
    "You are a senior ML engineer. "
    "Use technical vocabulary and no analogies."
)
```

3. Leave `USER_INPUT` unchanged and run the program again.

### Expected output

The first answer should be beginner-friendly and use an analogy. The second should use more technical language without an analogy. Exact wording will vary.

### Checkpoint

Which message role should contain stable behavior, and which should contain the current task?

---

## Lesson 4: Structured output for reliable decisions

### Objective

By the end of this lesson, you will be able to make a model return an agent decision with a predictable shape that Python can safely inspect.

### Short explanation

Free-form model text is designed for people. Agent code instead needs stable fields and types, such as an `action` string and a `goal_complete` boolean. A JSON Schema is a contract describing those fields, their types, and their allowed values.

Groq's strict structured-output mode constrains the model response to match that contract. This guarantees the response's structure, but it does not prove that the decision is sensible; instructions, application checks, and later evals handle meaning.

### Practical implementation

`lesson_04_structured_output.py` gives the model a tea-making world state and requires exactly this decision shape:

```json
{
  "action": "fill_kettle | boil_water | steep_tea | finish",
  "reason": "string",
  "goal_complete": false
}
```

The GenAI-related Python flow is:

- `ACTION_SCHEMA` is a Python dictionary describing the API's output contract.
- `json.dumps(WORLD_STATE)` serializes the observation into JSON text for the model.
- `json.loads(raw_json)` parses the model's JSON text into a Python dictionary.
- `decision["action"]` lets agent code use the chosen action without scraping prose.

The request uses Groq's [strict structured-output API](https://console.groq.com/docs/structured-outputs).

### Exercise

1. Run the original state:

```powershell
& $coursePython .\lesson_04_structured_output.py
```

2. In `WORLD_STATE`, change only `"water_is_hot": False` to `"water_is_hot": True`.
3. Run it again and compare the two structured decisions.

### Expected output

The reason wording may vary, but the first action should be `boil_water` and the second should be `steep_tea`. Both responses must retain the same three fields and their declared types.

### Checkpoint

Why is strict structured output safer for agent code than merely asking the model to “return JSON” in a normal prompt?
