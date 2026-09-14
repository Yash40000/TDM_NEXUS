# Flow Studio: clearer setup, per-agent prompts, workflow user input

## User journey

1. Choose API workflow or Multi-agent workflow. Name it in a compact, opaque dialog and continue to the canvas. This creates a local draft, not a published or executable flow.
2. In an agent workflow, configure Start → User inputs to define the form shown to the person running the workflow. The default `message` field is the main question. Additional text, number, boolean or structured fields are workflow-specific.
3. Configure each AI agent independently:
   - **Prompts**: agent label, System prompt, User prompt, optional context, execution/write limits.
   - **Model**: that agent's provider and model ID. No credentials are saved here.
   - **Tools**: optional, explicitly configured model-callable HTTP capabilities.
   - **Input data**: available workflow inputs and guaranteed earlier outputs.
   - **Result**: declared output fields and recorded evidence. `needsReview` remains mandatory.
4. Add more agents from the node palette. Connect them in the graph to establish execution order. In the receiving agent, select **Use data** beside User prompt and choose the preceding agent's output, for example `{{steps.agent.answer}}`. Connections alone do not implicitly expose every prior result.
5. Configure Output to map the final agent's result, or selected outputs from several agents, to the delivered fields.
6. Save, validate, publish, and choose Run / Test on Start or the toolbar. The agent workflow presents its own value-entry form; the person running it does not edit field names, types, API parameters or mappings.
7. Request approval. Once approved, provide the separate launch-only provider key for each agent. Existing consent, privacy scanning, RBAC, write restrictions and no-replay rules remain in force.

Example: User input → Requirements analyst → Test case planner → Result. The analyst receives `{{input.message}}`; the planner receives `{{steps.agent.answer}}`. Each has different system instructions and can use a different model/provider.

## Compatibility and boundaries

- The saved schema is unchanged. System prompt edits the existing `step.prompt`; User prompt edits `step.input.message`. Existing non-message mappings remain additional context, and existing structured message mappings are preserved.
- The backend already sends fixed designer instructions in the **system** role and resolved message/context fields as JSON in the **user** role. User values are not promoted into system instructions. The exported Python runner uses the same separation, so no backend restart or export schema migration is required by this UI change.
- One run processes one workflow request through multiple bounded agents. This is not a restriction to one agent. Graph routing is not a claim of parallel agent scheduling, shared chat memory, persistent multi-turn chat, or autonomous agent creation.
- Model calls and tools retain the existing per-agent and per-run budgets; human-review outcomes stop downstream execution. Approval is not bypassed by the simplified naming dialog.
- A CSS compiler transformation made `light-dark()` backgrounds invalid in editor drawers. Explicit theme tokens now make the settings, node, agent and run surfaces opaque in both light and dark themes.

## Design reference

n8n's [Tools Agent documentation](https://docs.n8n.io/integrations/builtin/cluster-nodes/root-nodes/n8n-nodes-langchain.agent/tools-agent) separates System Message from a user prompt supplied as static text or dynamic data. Its [Chat Trigger documentation](https://docs.n8n.io/integrations/builtin/core-nodes/n8n-nodes-langchain.chattrigger) describes a dedicated user-facing entry point. These informed prompt separation and workflow-specific input UX; this update does not implement n8n's full trigger, chat, memory, streaming or integration catalog.

## Verification

- Browser regression coverage includes compact creation, opaque light/dark surfaces, narrow viewports, per-agent prompts, workflow-defined run fields, credential handling, API creation, and a two-agent handoff with final output mapping.
- Backend regression coverage checks actual graph-order execution with independent providers/system prompts, resolved previous-agent data in the user role, and stopping downstream execution on human review.
- Hosted model responses in these regressions are mocked. No real provider key, paid model call, customer data or production API write is needed.
- Verified backend result: **32/32 passed** (`FlowAgentServiceTest` and `FlowStudioServiceTest`), including independent system/user-role messages, per-agent providers, graph-order handoff, approval, credential disposal and review stopping. Main backend classes were unchanged.
- Browser results: **21/22 passed** in the full suite. The two-agent scenario timed out when the test attempted to click Mantine's hidden radio input for Advanced JSON; the handoff itself had already succeeded. The test now uses the visible output-mapping fields and **passed on its focused rerun**. All 22 scenarios are verified across those runs.
- Screenshots were inspected for the opaque creation dialog, prompt editor, dark/narrow layout and workflow-specific user-input form. Frontend HTTP 200 and backend health UP were verified; services were left running without a restart.
- Final frontend TypeScript check (`tsconfig.codex-check.json`) and scoped ESLint both passed.
