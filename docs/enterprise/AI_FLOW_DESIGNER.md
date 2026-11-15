# Design with AI (API Flow Studio and Agent Studio)

"Design with AI" is a chat panel in both studios. You describe the workflow you need, attach
supporting documents, and get a proposed workflow with the reasons behind it. The proposal opens
on the canvas as an **unsaved draft**. Nothing is saved, published or run until you click
**Save draft**, **Validate** and **Publish** as usual.

## Where to find it

- **Design with AI** button in the header of API Flow Studio and Agent Studio.
- **New flow → Start with AI** in API Flow Studio.
- **Design with AI** on the empty studio page.

The panel stays open beside the canvas, so you can look at the result and ask for changes.

## What it decides

For each proposal the designer explains its choices under "Why it looks like this":

| Topic | What is decided |
|---|---|
| Workflow kind | AGENT, GENERATE or MINE (Agent Studio always uses AGENT) |
| Agents | How many, and whether an agent is a step or a specialist that another agent delegates to |
| System prompt | Fixed instructions for each agent |
| User prompt / input mapping | Which run inputs and earlier step outputs each agent receives (`{{input.x}}`, `{{steps.agent.field}}`) |
| Outputs | Typed fields each agent returns (`needsReview` is always added) and the workflow output columns |
| Memory | Whether an agent remembers earlier turns (0 to 6) |
| Tools | HTTP endpoints from your API description, document search, Find Entity Architecture, Run Saved Flow |
| Entity Architecture | Whether to link one of the architectures you can access |
| Loops and conditions | Planner/reviewer loops with feedback, simple branches |
| Writes | Write tools are added only when the request asks to create or change data |

Open questions the designer cannot settle are listed under "Please confirm".

## Designer options

| Option | What happens |
|---|---|
| **No AI** | Builds a simple starter draft from uploaded OpenAPI, Swagger or Postman files and keywords in your request. Nothing leaves the server. Always starts a new draft. |
| **OpenAI / Groq session key** | Your key is used for this one request and is not stored. You must allow sending the request and document excerpts to the provider. |
| **Configured model** | A model configured on the server by an administrator (same list as AI preparation steps). Hosted models need the same consent. |

Under **Workflow options** you can choose the model the generated agents will use (default Groq
`openai/gpt-oss-20b`), the API connection, and an Entity Architecture. You enter the agents' keys
later, when you run the workflow.

## Documents

Up to 6 files per request, 4 MB each: PDF, Word (.docx), text, Markdown, CSV, JSON, XML, YAML.

- OpenAPI 3, Swagger 2 and Postman collections are read on the server into an endpoint list
  (method, path, parameters, request and response field names). The designer refers to endpoints
  by ID, so paths and fields come from your file, not from the model's reading of it.
- Other documents are sent as excerpts (about 14,000 characters in total).
- Scanned PDFs need OCR first. Embedded attachments inside PDF or Word files are not opened.
- Files are not stored. The browser keeps the extracted text or endpoint list until you close the page.

## What is sent to a hosted model

Before anything is sent, the server replaces email addresses, card-like numbers, SSN-like values,
`password: ...` / `api_key=...` style assignments and random-looking tokens. Saved flow IDs are
sent as aliases (F1, F2, ...). Long URL paths are kept but split with spaces for transport; the
server removes the spaces again. The panel shows how many values were removed. If something that
looks like a secret is still present, the request is refused.

The model receives: your request, the last few chat turns, the open workflow (when you choose to
change it), document excerpts and endpoint lists, connection names, Entity Architecture names, and
reusable saved flow names.

## How a proposal is checked

1. The model returns a small design spec (agents, tools, steps, mappings).
2. The server turns it into a flow definition: one model node per agent, memory and tool nodes,
   typed attachments, graph edges and canvas positions. Limits are enforced here (8 agents,
   6 tools per agent, 12 steps, delegation 3 levels, one loop) and anything it had to change is
   listed under "adjustments".
3. The normal flow validator runs. If it finds a problem, the model gets one chance to correct the
   design. The panel shows **Checks passed** or the remaining issue.

A proposal with issues can still be opened and fixed on the canvas.

## Changing an existing workflow

Turn on **Change the open workflow** (it turns on automatically after you open a proposal). The
open workflow is sent with your message and the proposal replaces it on the canvas, keeping its ID
and version so **Save draft** updates the same workflow. Your saved version is unchanged until you
save. No-AI mode does not edit existing workflows.

## Permissions

Designing requires `datascope.manage`. Configured models also need `datascope.read`. Every
proposal is written to the audit log as `API_FLOW_AI_DESIGN` (mode, provider, studio, number of
documents and agents, whether checks passed); request text, documents and keys are not logged.

## API

| Method | Path | Purpose |
|---|---|---|
| GET | `/api/api-flows/design-assistant/models` | Designer options |
| POST | `/api/api-flows/design-assistant/documents` | Read one uploaded file (multipart `file`) |
| POST | `/api/api-flows/design-assistant/propose` | Return a proposal; never saves |

## Limits to know

- Groq free-tier keys have low tokens-per-minute limits. Large endpoint lists plus long documents
  can exceed them; use fewer documents or a paid key if the provider returns a rate-limit error.
- The no-AI starter guesses from names. Check paths, bodies, pagination settings and output fields.
- The designer only uses endpoints, connections, architectures and saved flows it was given. If
  your API is not described in the documents, it asks instead of inventing endpoints.
