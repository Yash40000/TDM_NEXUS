# Self Service AI testing modes

## Per-case execution (compiler v2)

Requirement Studio now separates the data operation for each test case. `EXTRACT` selects existing
records using an approved typed root filter and root-record count. `GENERATE` runs the published
Entity Architecture generators with an approved exact row count per included table. Generation
also requires `synthetic.run`; users cannot redefine column generators or privacy rules here.

Apply migration `V103__requirement_generation_fulfillments.sql` through the normal backend Flyway
startup before using generation fulfillment. It retains existing extraction attempts and adds the
`SYNTHETIC` operation to the fulfillment constraint. No service restart is performed by the tests.

The requester reviews the architecture, operation, criteria, count, format, and blockers for every
case before independent approval. In **Run & download**, choose the test case, compile its governed
plan, and explicitly launch it. Downloads and previous attempts belong to that approved revision;
an older completed artifact must not appear as a result for a newly edited contract.

Generation uses published scalar rules only. New case-specific value, negative, distribution,
temporal, or structured-payload constraints require reviewed generator support; an AI suggestion
does not establish that those constraints have been executed. Database/API receivers and XML/XSD
delivery remain outside this requirement-download workflow.

For UI regression tests, `frontend/playwright.workflow-quality.config.ts` requires an already
running isolated frontend at `FORGETDM_UI_TEST_URL` (default `http://127.0.0.1:3013`). It never starts
or stops services. Its tests mock API responses, so passing them is not live database or hosted-AI
execution evidence.

Requirement Studio is safe by default. Its analysis selector offers three boundaries:

1. **Deterministic compiler** - the default. No model is called and no requirement content leaves ForgeTDM.
2. **Local/private model** - calls only the exact configured loopback or private-network model. It does not use the internet, but inference consumes server CPU/RAM.
3. **Hosted test AI** - an explicit testing-only path. It is available only when an administrator enables the server boundary, configures an allowlisted provider, and the user consents for that individual analysis.

No mode provisions data, changes Entity Architecture, or bypasses the existing policy and approval compiler. Model output is treated as an untrusted draft and is revalidated by the same deterministic guardrails.

## Hosted GPT-OSS 20B through Groq

The hosted test profile is pinned to `openai/gpt-oss-20b`. Configure secrets in the backend process environment; never paste a key into Requirement Studio, commit it, or put it in a browser setting.

PowerShell example for the person who starts the backend:

```powershell
$env:GROQ_API_KEY = "<your Groq key>"
$env:GROQ_MODEL = "openai/gpt-oss-20b"
$env:FORGETDM_REQUIREMENTS_HOSTED_AI_ENABLED = "true"
$env:FORGETDM_REQUIREMENTS_HOSTED_AI_ALLOWLIST = "groq"
$env:FORGETDM_REQUIREMENTS_HOSTED_AI_ORIGIN_ALLOWLIST = "https://api.groq.com"
$env:FORGETDM_REQUIREMENTS_HOSTED_AI_MODEL_ALLOWLIST = "groq:openai/gpt-oss-20b"
```

Restart the backend after changing its environment. Until both the key and server opt-in are present, hosted analysis remains unavailable.

Hosted analysis is deliberately limited:

- only manually entered requirement snapshots are eligible;
- hosted Requirement AI is restricted to administrators during this testing phase;
- the exact configured provider, model, and HTTPS origin must match the server allowlists;
- the user must consent for every analysis or clarification;
- analyze consent is bound to the exact immutable revision and source-content hash reviewed by the user;
- obvious credentials, tokens, email values, SSNs, card-number-like values, and high-entropy secrets are blocked before egress;
- audit evidence stores mode, provider/model, consent, outcome, and a payload hash, never the API key, endpoint response, or requirement body;
- a provider/schema failure is shown as deterministic fallback evidence, not as successful model assistance.

Use only synthetic, non-sensitive test requirements. A user checkbox is not permission to send production data or regulated content.

## Offline GPT-OSS 20B through Ollama

The same open-weight model can run without internet access after its weights are downloaded:

```powershell
ollama pull gpt-oss:20b
$env:OLLAMA_MODEL = "gpt-oss:20b"
```

Start Ollama and restart the ForgeTDM backend only when the host has enough resources and the operator has approved doing so. The model package is large and OpenAI describes the 20B model as requiring about 16 GB of memory, so hosted inference is usually a better choice for a low-CPU test workstation.

The model is open-weight and is not supplied through a ChatGPT or Codex subscription. Groq requires its own account/API key; local Ollama requires no key.

## User workflow

1. Open **Self Service > Requirement Studio**.
2. Enter a synthetic requirement without real values or credentials.
3. Choose an **Analysis method**. Deterministic remains selected unless the user changes it.
4. For hosted testing, read the egress notice and check the consent box.
5. Analyze the requirement and review **Actual revision** and **Agent role evidence**. These show whether the hosted/local model was actually used, partially fell back, or was not used.
6. Resolve questions and review the immutable contract under the existing approval guardrails.

Provider references:

- OpenAI GPT-OSS overview: https://openai.com/index/introducing-gpt-oss/
- Ollama model: https://ollama.com/library/gpt-oss:20b
- Groq model: https://console.groq.com/docs/model/openai/gpt-oss-20b
- Groq structured outputs: https://console.groq.com/docs/structured-outputs
