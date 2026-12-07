# TDM Nexus — reviewed client answers

Engineering revision: 6 December 2026. Describe deployed capabilities only after the updated backend and migration have been installed. These answers distinguish normal processing from optional features.

## Database size and performance

TDM Nexus processes data in batches and provides streaming and recovery paths. The saved qualification evidence covers **500 TB logical workload planning/checkpoint recovery** and a **5 TB logical CDC delta**, with a **256 MiB physical streamed sample** in the general scale report. It is not a measured 5 TB or 500 TB database masking throughput result. Physical throughput and elapsed time require a benchmark on the client's database, network and workload.

Evidence: `docs/testing/evidence/operation-500tb/latest-report.json` and `docs/testing/evidence/operation-500tb-cdc/latest-report.json`. Do not use the in-memory sample rate as a database throughput SLA.

## Application data storage

Normal source-to-target processing does not require a full copy of the application database in the TDM Nexus control database. The tool does persist configuration, metadata, classification findings, redacted samples and operational/audit records. Optional capsules, snapshots, exports and staging can store application data in the configured database or on the installed server/storage. Retention, access and encryption must be agreed for the selected features. It would be inaccurate to say that no application data is ever stored.

## Data source configuration and schema scope

Connections accept server/database details through JDBC configuration. Users can optionally specify **Schema scope** when creating or editing a connection. Managed schema selection then defaults to that schema and rejects a different explicit schema through the shared metadata resolver. Leaving it empty retains existing multi-schema behaviour. API clients send `schemaScope`; omitting it on update preserves the previous setting, while null clears it.

This is an application selection constraint, not a SQL security sandbox. Database grants must restrict the account to the permitted schema for strict isolation, including custom SQL, views and stored procedures. No DBA/SYS account is required as a universal prerequisite; grants depend on read-only discovery versus target loading/in-place operations and connector.

## Indian name masking

First, middle, last and full-name masks offer Indian Latin catalogue selection. Expanded version 2 is opt-in; existing configurations retain their existing dictionary mappings. The expanded catalogue includes fictional compound names and surnames, not a verified population register or a promise of uniqueness. Hindi and paired Latin person-identity modes remain available with their existing shared identity configuration. Select matching locale, seed, logical domains and person context for related columns.

The versioned catalogues must not be edited in place: a dictionary or parameter change can alter deterministic mappings. Surname-first, single-name and initials conventions should be validated against client requirements.

## Length preservation

Use FORMAT_PRESERVE/CHARACTER_MAP or a reviewed custom rule where preserving character shape/length is required. Semantic name, company and email substitution can change length. The shared masking preview shows original and masked character counts. The Java provisioning target guard rejects overlong bounded text with a target-column diagnostic rather than silently truncating it. This prevents that guard from silently changing a masked identity or causing collisions by clipping.

Character counts and Oracle/database byte-length semantics are different; the database remains authoritative for byte constraints. CLOB/XML and unbounded text are not clipped by this guard. This change is deliberately stricter: jobs that previously succeeded by losing text must select a suitable rule or increase target capacity. It is not a universal fit-to-length mode for every receiver or generator.

IBM describes explicit length-preserving modes and datatype-dependent length behaviour, not a universal mandate to truncate silently: [DATA_MASK](https://www.ibm.com/docs/en/ias?topic=functions-data-mask), [Optim datatype/length guidance](https://www.ibm.com/support/pages/optim-odpp-data-masking-function-may-return-result-invalid-length).

## Unmasking

TDM Nexus does not currently provide a general reversible-token vault/unmask API. Its HMAC TOKENIZE function is not reversible tokenization. Backup or capsule restoration is a separate privileged operation, not unmasking.

K2View advertises controlled reversible tokenization/pseudonymization in addition to masking. Its documented consistency mapping can use hashed originals; that hash mapping alone is not a reverse lookup of cleartext. A comparable Nexus reversible vault would require an explicit design covering encrypted originals, keys, authorization, audit and retention. No new reversible vault was added in this change.

Sources: [K2View masking product](https://www.k2view.com/solutions/data-masking-tools/), [K2View masking and consistency flow](https://support.k2view.com/Academy/articles/41_masking/02_data_masking_flow.html).

## Company names and uniqueness

COMPANY now offers a versioned expanded fictional catalogue. Original catalogue behaviour remains the default for saved rules. Repeated source values with identical masking configuration map consistently. A larger dictionary reduces repetition pressure but does not guarantee that distinct inputs have distinct outputs or that invented names cannot coincide with a real company. Unique target columns require a reviewed allocation/mapping strategy and constraint validation.

Company rules also offer **Normalize common company suffixes**, disabled by default. This versioned option makes `Capgemini LTD`, `Capgemini Ltd.` and `Capgemini Limited` use the same canonical input. It handles Unicode compatibility forms, spacing, optional comma before a legal suffix, Pvt/Private Ltd, Co/Company Ltd, Inc/Incorporated, Corp/Corporation and dotted LLC/LLP. Legal forms and base-name punctuation remain significant; it does not match arbitrary aliases, misspellings, parents or subsidiaries. The source value is not rewritten: normalization only selects the masking input identity. Use the same option/catalogue/seed/domain across related rules. Enabling it can change prior mappings and does not add collision-free allocation. API configuration: COMPANY `param1=CATALOG_V2;NORMALIZE=LEGAL_V1` (or `LEGACY;NORMALIZE=LEGAL_V1`); `param2` remains output case.

## Scan history and audit

Completed, failed and cancelled scan summaries are now persisted in the control database, with owner/admin access checks, job ID, scope, timestamps, counts and skipped-column metadata. They remain readable after service recreation/restart. Raw exception messages are excluded from the archived summary to avoid storing SQL or source values there. Archive failures are logged and audited rather than silently treated as successful persistence.

Live progress still resides in memory; a process crash before a terminal summary is saved does not produce a complete archived scan summary. Existing lifecycle audit events provide separate evidence. This is not an immutable historical copy of every classification decision. The run diagnostics retention policy does not automatically apply to every store, including this scan-summary table; agree archival/retention per feature.

## Application security

Implemented controls include salted PBKDF2 password hashing, hashed opaque session tokens, HttpOnly/SameSite cookies, Secure cookies under HTTPS configuration, role/group permissions and object-scope checks. Sessions have a configurable lifetime (default 12 hours); lifetime is not a true inactivity timeout.

Client-specific controls can be scoped and implemented. Current gaps include email-OTP MFA, explicit concurrent-session control, true inactivity expiry and application-level encryption of stored datasource credentials. Production deployment also requires TLS/certificate configuration, secret management, database/storage encryption, backups, least-privilege accounts and security acceptance testing. Do not claim those deployment controls are already supplied merely because the application supports HTTPS operation.
