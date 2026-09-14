# Entity Architecture AI design

Entry: open a saved Entity Architecture, choose **Edit**, save the draft, then **AI design**.
Choose exactly one of PII masking, Subset or Generation. There is no Hybrid mode.
Existing opposite-mode rules block analysis rather than being silently overwritten.
Unchanged passthrough fields may coexist with one transformation mode; this does
not authorize combining masking and generation.

## Preview → review → apply

1. Search and select tables (1–6 tables, maximum 60 columns per preview).
2. Describe the data requirement. Subset requires explicit literal values/dates;
   relative-date interpretation, OR groups and arbitrary WHERE SQL are not generated.
3. Search for an AI connection and choose a model. Session-key connections currently
   support OpenAI and Groq, with model suggestions or an exact compatible chat model ID.
   Server-configured local/hosted models use the existing AI integration catalog and
   its administrator allowlists. They do not require another key in this form.
   Hosted connections require consent to sharing metadata and aggregate signals.
   No provider/model is selected implicitly, and failures never switch models.
   Unsupported providers require a backend adapter/configuration, not just a UI label.
4. Forge checks architecture/source access and reads up to 100 rows per table
   locally with a 10-second sample-query timeout. No raw values leave this sampler.
5. The model chooses among implemented, compatible functions or proposes typed
   subset criteria. Functions with scripts, paths, lookups or external dependencies
   are excluded. Model-provided confidence is a review aid, not calibrated accuracy.
6. Forge validates catalog membership, parameters, illustrative outputs and column
   type/length; subset criteria use the existing bound/type-aware filter validator.
7. Review Ready, Needs review and Preserved results. Apply selected Ready entries
   to the local editable draft. Applying a masking entry also approves that PII
   classification in the architecture. Save draft and publish remain separate.

Apply rechecks the saved draft version/timestamp. A changed draft invalidates the
preview. Preview is non-mutating except its metadata-only audit event. Neither
preview nor Apply launches generation, masking, extraction, SQL writes or publishing.
The key is not saved in a flow, architecture, browser storage or audit; the form
clears it after the request, and server credential storage is closed afterwards.

## Deliberate boundaries

- Existing field rules and existing subset criteria are preserved. This iteration
  does not automatically replace manual rules or propagate changes to other entities.
- Primary/foreign keys and published relationship endpoints require coordinated
  identity-domain review. They are never changed independently by this AI designer.
- XML/JSON/structured and unsupported types require subfield/manual review.
- A capped first-row observation is not a random representative sample, a full
  PII scan, a full constraint check, or evidence that all existing data is valid.
  Profile evidence includes sampled/null/distinct counts and email-format signals;
  recommendations also use names, live types, precision, scale and key metadata.
- Illustrative generation/masking tests do not certify uniqueness, privacy coverage,
  referential integrity, CHECK constraints or target compatibility. The normal
  execution-plan validations and human review remain required.
- Subset SQL syntax and types are checked, but exact matching row counts are not
  measured by this preview. Generation volume belongs in Plan & provision.
- Model failures, incomplete/duplicate decisions, ambiguous criteria and unsupported
  recommendations cannot silently become applied rules. No automatic model retries.
- Requests have a bounded design budget and single-preview capacity. Larger
  architectures can be reviewed in selected-table batches.

Backend: `GET /api/entity-architectures/{entityId}/ai-design/models` lists secret-free
connection options; `POST /api/entity-architectures/{entityId}/ai-design/preview`
requires explicit `connectionMode`, `providerId` and `modelId`. Model IDs are syntax
checked and configured selections checked against the server catalog before sampling;
session-provider model existence and account access are checked by the provider during
the request. Strict structured output is used where the adapter supports it; otherwise
JSON output is locally validated against the same exact response contract. Invalid
or unsupported output cannot become a rule. This does not claim every model supports
every provider API. Keys are cleared when the connection changes as well as after use.
The production endpoint is exercised with real local metadata and source reads in
focused Java tests, with scripted model responses. Browser tests mock the API and
verify consent, non-mutating preview, explicit apply, key non-persistence and stale
draft protection. A hosted-provider run requires a user's session key and is not
claimed by those automated tests.
