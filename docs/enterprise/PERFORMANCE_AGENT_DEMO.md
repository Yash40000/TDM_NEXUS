# Performance testing: six-agent demo

Install from **Agent Studio → Performance demo** (administrator), or POST
`/api/api-flows/demo/performance`. The backend must have
`FORGETDM_ARCHITECTURE_API_DEMO_ENABLED=true`. The fixture is created by normal
startup on any supported installation; no machine-specific IDs or model keys ship.
Installation saves and publishes the flow, never launches it, and preserves an
existing edited demo. Saved flows contains “Performance testing - six-agent safety
and evidence demo”.

## Responsibilities and evidence

1. Manager: interpret the requirement, define scope and assign jobs.
2. Workload planner: describe smoke and separately planned load/stress/spike/soak,
   volume and recovery scenarios. Never infer production SLOs from demo limits.
3. Safety reviewer: independently inspect request and plan; reject unsafe scope.
4. Deterministic HTTP measurement node: run the server-owned fixed smoke probe.
5. Metrics analyst: explain measured evidence and limitations, not guessed capacity.
6. Independent validator: check the evidence and the analyst's claims.
7. Report writer: deliver the outcome, limitations, owners and next approved jobs.

There are six model agents plus one non-agent measurement node. This is an explicit
typed handoff workflow, not parallel autonomous swarming or model-optional delegation.
Each required role executes in order. Each agent has one model call; the existing
run-wide budgets, session credentials, privacy screening, review interruptions and
visual execution evidence remain active. Model keys are entered through Run / Test,
not persisted in the definition. Only fictional requirements and aggregate measurements
go to the hosted model; raw card records and connection tokens do not.

## Enforced limits

The authenticated fictional bank endpoint accepts only `profile=FIXTURE_SMOKE` and
`authorized=true`. Raw declared profile and safety approval are bound directly to
the HTTP node. User URLs, request counts, target overrides and other query fields
are rejected. Destination is the running bank's own numeric-loopback origin; no
redirects, writes or arbitrary script execution. A per-bank semaphore permits one
probe at a time. Ten GET requests read one failed card each, using one active request,
at most five requests per second, a two-second request timeout and an eight-second
deadline for starting additional samples. An in-flight timeout can extend elapsed
time by at most two seconds. First failed status/contract or latency at least 1500 ms
aborts; there is no automatic retry. Cancellation of the parent does not preempt an
already-started probe, but its fixed deadline still applies.

Pass requires all ten samples, no errors and nearest-rank p95 below 1000 ms. A normal
HTTP response can contain a failed measurement: the flow asserts `passed=true`, so
models cannot turn a failed test into a completed successful run. Inspect failed
node response evidence; downstream analysis agents do not run after this hard gate.
Any agent returning `needsReview=true` stops downstream execution. Human review is
not authority to change the runner's hard limits. Output verdict and numbers bind
to the measurement, not to model prose. Evidence includes every sample's duration,
status and correctness flag; latency includes HTTP/body/contract processing, with
the cold first request included. Ten sequential local samples are **not capacity
certification, a production benchmark, or an exhaustive performance test suite**.

## Try it

The Planner and Safety reviewer now form a bounded revision workshop:
Manager → Planner → Reviewer → Plan accepted? → Measurement → Analyst → Validator → Report.
The repeat edge returns only to Planner. For this demonstration the reviewer is
instructed to request one safe refinement on round 1; subsequent rounds may accept
the revised plan. The runtime follows the actual typed `approved` value, never a
fabricated review. Reviewer summary is carried as `loop.feedback`, with
`loop.iteration` starting at 1; first-round feedback is empty. Both fields are
available in the agent input field browser inside the repeat region. The Loop node
has an optional feedback field browser so users do not need to write JSON.

Maximum three planning/review rounds, no repeated writes, and no HTTP measurement
inside the loop. Fixable plan omissions request another round (`approved=false`,
`needsReview=false`); unsafe or ambiguous scope stops immediately for human review.
Unresolved review at round 3 stops before measurement. At worst this demo makes
ten model calls (including post-measurement agents), within the existing sixteen-call
budget. Run evidence records each round and branch. Python export supports the same
feedback carry and bounded stop semantics. Tests use scripted model responses;
real provider behavior is separately verified through a user-triggered run.

Run one conversation with the default requirement and profile. Inspect each agent
and the measurement node in Visual run / Request timeline. Download the final CSV,
JSON or XLSX report from Runs & output. Try an unsafe request or change profile to
LOAD: the safety reviewer should request review; even if it approves incorrectly,
the endpoint rejects the profile. A model/network failure never means a test passed.

The existing Testing project library offers a downloadable k6 starter for separately
authorized external testing. Stress/spike/soak capacity runs, infrastructure telemetry,
distributed workers and production baselines are not implemented by this fixture.
Python export uses the existing generic runtime; its HTTP step still requires an
authorized service implementing this smoke endpoint. The ZIP does not embed the
bank server, its internal token, or a standalone k6 runner.

## Reference principles

- k6 thresholds, rather than checks alone, determine test failure:
  https://grafana.com/docs/k6/latest/using-k6/thresholds/
- Agent actions need least privilege and independent execution policy:
  https://cheatsheetseries.owasp.org/cheatsheets/AI_Agent_Security_Cheat_Sheet.html

No industry standard prescribes a universal number of agents. Roles here separate
planning, authorization, measurement and independent validation deliberately.

Tool-free Groq GPT-OSS agents send their declared scalar result fields using strict
JSON Schema output (`required` fields, no extra properties), rather than relying on
basic JSON-object mode. Tool-calling agents and other model families retain their
existing compatible contract. Forge still validates results locally and does not
retry provider failures automatically. A first-agent `json_validate_failed` error
means no downstream HTTP smoke requests ran; retain that failed run as evidence and
start a new run after updating the backend. Provider reference:
https://console.groq.com/docs/structured-outputs

## Verification of the revision loop (2026-09-13)

Published local demo version 3 preserves the original run history. Verification:
111 focused Java tests (model contract, feedback, loop limits, graph/binding guards,
and export), 28 Python runtime tests, frontend typecheck, and the live authenticated
browser demo/loop-editor check passed. Agent replies in the Java/Python tests were
scripted, not hosted-model calls. The Java integration runs exercised the actual
local fictional-bank HTTP probe; feedback revision and exhausted-loop tests prove
that HTTP runs once after acceptance or never after exhaustion, respectively.

The packaged backend's Python ZIP endpoint returned HTTP 200 with the loop bindings
and runnable resources. Its ignore-file resource is now a named template because
JAR packaging omits SCM dotfiles; the download still contains `.gitignore`.
A new live Groq run remains user-triggered in the session holding the key; no old
failed or human-review execution was silently replayed or marked successful.
