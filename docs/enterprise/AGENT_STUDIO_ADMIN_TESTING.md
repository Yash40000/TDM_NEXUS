# Agent Studio admin testing

Admin Run/Test opens one **Run agent workflow** panel with workflow inputs, provider
keys and the data-sharing notice. There is no separate **Request a governed run**
panel or checker approval. The backend still freezes the workflow version and
inputs, records the run, checks permissions and enforces tool-write settings,
bounds and human-review interrupts.

`FORGETDM_FLOW_AGENT_ADMIN_APPROVAL_REQUIRED=false` enables this behavior (the
testing default). Set it to `true` and restart the backend to restore separate
admin approval. Non-admin users and non-agent/API workflows retain their approval
rules regardless of this setting.

For admin direct runs, enter one key per provider. The default checked **Reuse
provider keys while this Studio page is open** option retains it in React page
memory and supplies it to agents using that exact provider ID on later launches.
It is never stored in localStorage/sessionStorage, the query cache, flow JSON,
run requests, database records or exported code. The launch endpoint still
receives per-agent keys only for execution and clears its credentials afterward.

**Clear keys**, refresh, leaving Studio, logout or an authenticated-user change
clears this page-level cache. A failed launch request also clears it rather than
automatically replaying uncertain writes. Unchecking reuse disables retention.
This is testing-session convenience, not a persistent credential vault. Existing
non-direct approved-run drawers retain the prior one-launch-only behavior.

Data-sharing consent is explicit, separate from approval, and remembered for the
open workflow while testing. Loading/publishing another workflow snapshot resets
it. Changing credentials or repeating a run never grants new tool permissions.

Verification: 34 focused backend tests (FlowStudioServiceTest and
FlowSessionCredentialsTest); frontend TypeScript; mocked browser checks for
admin direct launch, repeated key reuse, explicit consent, no credential-bearing
storage/non-launch requests, and existing governed launch behavior. No real paid
model call is required for these regression checks.
