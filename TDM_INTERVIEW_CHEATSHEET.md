# TDM Interview Cheat Sheet

*Personal interview preparation. Not project documentation.*

**How to use this:** the one-liners are what you actually say out loud. The detail underneath is for when they follow up. Three habits win more points than any single fact:

1. **Lead with a one-line framework** ("I'd split this into discovery, extract, mask, load, validate") — then fill it in. You have the content; signposting makes you *sound* senior.
2. **Name the concrete mechanism** — "deterministic masking with a shared seed", "FPE for keys", "CDC delta", not "we make it consistent".
3. **Close with how you'd prove it** — validation + a metric. This is the single most common gap.

---

# PART 1 — TEST ENVIRONMENTS & STRATEGY

## 1.1 Building a new SIT environment from scratch

**Q: You need to stand up a new integration test environment. What's your approach?**

Framework: **scope → discover → design → build → validate → hand over.**

- **Scope**: which applications are in scope, what business flows must work end to end, who signs off.
- **Architecture**: get the technical flow — sources, targets, file interfaces, APIs, middleware. You cannot subset what you can't map.
- **Entity + topology**: define the business entity (customer, policy, trade) and how it spans systems. Build a referential map including cross-application integration keys.
- **Classify**: run PII discovery on every source; produce the field-level inventory and get it reviewed.
- **Choose the data strategy** — usually **mixed**: masked production subset for breadth and realism, synthetic for scenarios production doesn't contain (new features, edge cases, negative paths).
- **Build**: subset from driver/anchor tables outward along extract paths, mask deterministically with one shared key, load parents before children, re-enable constraints.
- **Validate**: RI checks, cross-system join test, masking leak scan, smoke test the business flows.
- **Govern**: blueprint documented, business approval, handover with a data sheet.

**First question you ask the requester:** *"What business flows must work, and do we have the technical data flow documented?"*

**One-liner:** *"Scope the flows, map the entity across systems, classify the PII, then build a mixed set — masked subset for realism, synthetic for what production doesn't have — masked with one shared key so it joins across all systems, and prove it with an RI + leak scan before handover."*

---

## 1.2 Full copy vs subset

**Q: Would you take a full production copy or a subset?**

| | Full copy | Subset |
|---|---|---|
| Fidelity | Highest — real skew, real mess | Depends on subset design |
| Storage / cost | Expensive (unless virtualized) | 1–10% of production |
| Refresh time | Long | Fast |
| PII surface | Maximum | Reduced |
| Best for | Performance testing, migration testing | Functional, integration, regression |

**Full copy** → use virtualization so you get full-size, thin clones. Take a **point-in-time / coordinated** cut so multi-source state is consistent.

**Subset** → needs: driver (anchor) table with the filter, extract paths walking the FK graph, cross-application integration keys, deterministic masking with a consistent seed so RI holds across apps as well as within them, then a smoke test.

**One-liner:** *"Subset for functional and regression — it's cheaper, faster to refresh and reduces the PII surface — but full volume for performance and migration testing, because those depend on production's real distribution. Either way, coordinated point-in-time extraction and one shared masking key."*

---

## 1.3 Triaging "the test data is wrong"

**Q: A tester says the data is wrong. Walk me through it.**

1. Get specifics: scenario, query, filter, expected vs actual. "Data is wrong" is not a defect report.
2. Does the source record exist at all, in this environment and in the source?
3. Check the masking report: was a rule applied to that column, and is it consistent with related columns?
4. Check lineage/topology: where should the value have come from, and did that hop run?
5. Check timing: was the record added after the last extract? Is a batch pending?
6. Run the extract/ETL check for that entity.
7. Decide the fix: re-mask, re-provision, fix the rule, or refresh — with the app team's agreement and a stated timeline and impact.
8. Feed it back into coverage so it doesn't recur.

**One-liner:** *"Reproduce it with the actual query first, then work the chain — does the record exist, was a rule applied, did the lineage hop run, is a batch pending — and fix at the right layer rather than patching the row."*

---

## 1.4 Schema drift and multi-team sharing

**Q: A new build adds columns and a table; three teams are overwriting each other. Handle both.**

**Schema drift:**
- Detect it, don't discover it: scheduled **metadata/schema-parity check** between production and the test environment.
- Bring the environment to schema parity first (DDL is dev/DBA's job; the parity *check* is yours).
- **Re-run classification on the delta** — new columns are the sneakiest place PII appears.
- Update the subset and masking rules for the new objects; re-baseline the blueprint.
- Check whether the new table inherits data from an already-masked system (lineage), then populate per current subsetting rules.

**Multi-team sharing**, best to worst:
1. **Isolation** — a virtual database per team (best when available).
2. **Partitioning** — give each team its own key range / schema / tenant so collision is physically impossible.
3. **Self-service on demand** — each team provisions its own set.
4. **Reservation** — teams request, TDM reserves data + environment. Works, but serialises teams and can bottleneck.

Plus: a **refresh calendar** communicated in advance, so a refresh never wipes a team mid-cycle.

**One-liner:** *"Drift is a detection problem — scheduled schema parity plus re-classifying the delta, then update the subset and mask rules. For sharing, isolation scales and reservation doesn't: I'd give each team its own key range or virtual copy so collision is impossible, with reservation as the fallback."*

---

## 1.5 Turning TDM into a repeatable capability (the leadership question)

**Q: Make this a service for the whole org — and prove its value in a year.**

**Put in place:**
- Reusable, versioned build process (blueprints/recipes, not one-off scripts)
- Automation: discovery, masking, provisioning, validation, refresh
- Self-service catalogue, with every request **saved and reusable**
- Scheduled + on-demand refresh, with a published calendar
- Periodic health check and schema-parity check
- Approval, audit and rerun checklists; maker-checker on sensitive actions
- Automated data validation gates in the pipeline

**Prove it with numbers — this is the half most candidates miss:**

| Metric | Why leadership cares |
|---|---|
| **Time-to-data** (request → usable) | The headline. Days → minutes. |
| Self-service rate / deflection | % fulfilled with no TDM engineer involved |
| Environment readiness | % of time environments are usable vs blocked on data |
| Scenario coverage | % of test scenarios with data available on demand |
| Data-caused test failures | Should fall towards zero |
| Compliance | Zero real-PII-in-non-prod incidents; % fields masked; audit pass rate |
| Reuse rate | How often saved requests are re-run |
| Storage / cost saved | Subsetting + virtualization vs full copies |

**One-liner:** *"Standardise and automate the build so it's reusable, make it self-service so requests become assets, add health and parity checks so problems surface before teams hit them — and instrument it, so in a year I can show time-to-data went from days to minutes, X% of requests are self-served, and there were zero PII incidents."*

---

# PART 2 — TESTING SCENARIOS

## 2.1 Flaky tests blamed on data

**Q: 60 of 400 regression tests fail intermittently and it's always a data problem.**

**Start from the 60, not the 400.** Pull the failure messages and **cluster** them — five root causes will explain most of it.

**"Intermittent" is the diagnostic clue.** RI and coverage gaps fail *consistently*. Intermittent means the data is **changing between runs**:

- **Shared mutable data** — test A updates what test B asserts on. #1 cause.
- **Consumed data** — one-shot records (unused voucher, unclosed account). Passes once, fails on re-run.
- **Dates ageing out** — a record seeded "35 days overdue" is 215 days overdue six months later, hitting a different fee tier. Looks random; isn't.
- **Timing** — an async job or batch that has or hasn't run yet.

**The architectural fix:** stop sharing permanent fixtures. Each test **provisions its own data at setup and cleans up after**. Where it can't, give it reserved data or its own key range. Add a **pre-flight data health check** so a missing prerequisite fails fast with *"data prerequisite missing: X"* instead of 60 ambiguous assertion failures. Reset to gold copy so state can't drift.

**One-liner:** *"Cluster the 60 failures first. Intermittent means the data is changing between runs, so I'd look at shared mutable records, consumed one-shot data and dates ageing out — and fix it architecturally by having each test create and tear down its own data, with a pre-flight health gate so data problems announce themselves instead of masquerading as defects."*

---

## 2.2 Data for a brand-new feature (nothing in production)

**Q: New "dormant account reactivation" flow. No production data exists, and no real data allowed.**

**Synthetic generation** — and lead with the compliance benefit: no PII means no masking burden, no approval gate, and it can be shared freely.

- Generate from the **business rules**, not the schema. "Dormant" is a *state*: no transactions for 24 months, non-zero balance, valid KYC, dormancy flag. Get the criteria from the BA/product owner.
- It's never one row — you need a coherent **entity**: customer + account + transaction history *with the right gap* + related records, RI intact.
- **Stronger technique: condition-forcing.** Take existing synthetic customers, backdate the last transaction, then let the **real dormancy batch job** set the flag. The state is then trustworthy *by construction*, and you've tested the transition, not just the end state.

**Trustworthiness (the half people skip):**
- Automated rule validation — assert every record meets the definition
- Profile match against the closest production analogue (distribution, format, cardinality)
- Coverage matrix shared with the test team — which scenarios have data
- Reproducible seed + generation rules in version control
- Two sign-offs: BA on the data spec, app team on a smoke test
- After go-live, compare real dormant accounts to the synthetic ones and refine

**One-liner:** *"Synthetic, generated from the business rules that define the state rather than from the schema — and where possible I'd force the condition and let the real batch job create the state, so it's trustworthy by construction. Then I'd validate every record against the rule, profile-match it to production, and get the BA to sign off the spec."*

---

## 2.3 Test data in a nightly CI pipeline

**Q: 400 tests, nightly, shared SIT, must be repeatable. Be concrete.**

**Weekly (on refresh):** refresh from gold copy → re-run masking + leak scan → **date-shift** so relative ages stay true → schema re-baseline + re-classify delta → publish a tagged snapshot → broadcast the window.

**Nightly, before tests:**
1. **Pre-flight data health check** (5 min): schema parity, reference rows present, driver-table counts, connectivity. Fail loudly with the missing prerequisite named.
2. **Provision this run's data** via the self-service API, tagged with the build ID (`nightly-4471`).
3. **Isolate it** — own key range / tenant / schema.
4. **Seed deterministic reference data** from a fixed seed.

**During:** each test creates and cleans up what it mutates; only immutable reference data is shared.

**After:** tear down everything tagged with the build ID. Publish a data report alongside the test report.

**Weekly:** reset to the tagged gold copy so state can't drift indefinitely.

**Repeatability comes from:** fresh data per run + fixed seed + **dates relative to run time** + isolation by partitioning (not etiquette) + no cross-test dependencies + data spec versioned with the code.

**Worked example:** stop using hardcoded `L-90012`. At 21:00 the pipeline asks for *"50 customers each with a loan 35 days overdue, tagged nightly-4471"*, gets `C-900001`–`C-900050` with last-payment dates set **35 days before tonight**. Tests use those IDs. At 23:30 everything tagged `nightly-4471` is deleted. Customer IDs 900000–999999 belong to the nightly pack; Payments has 800000–899999; Cards has 700000–799999 — so no team has to *remember* not to collide.

**One-liner:** *"Data becomes a pipeline stage: pre-flight health gate, provision fresh data tagged to the build ID, run, tear down by tag. Repeatability comes from creating known state with a fixed seed and relative dates, and isolation from owning a key range rather than trusting other teams."*

---

## 2.4 Performance test data (and why it's different)

**Q: Functional passes on 50 customers. Perf team needs 40M customers, 2 years of history, 5,000 TPS.**

**The difference:** functional needs *the right record*; performance needs *the right shape at the right size*.

**Uniform data gives fake results.** Generate 40M customers with exactly 50 transactions each and every statement query returns 50 rows in 40ms. Production has ~5% of customers holding ~90% of volume — one corporate account with 412,000 transactions takes 94 seconds and exhausts the connection pool. **Your test could not have failed.**

| | SIT (generated flat) | Production |
|---|---|---|
| Median txns/customer | 300 | 47 |
| 99th percentile | 300 | 18,400 |
| Maximum | 300 | 412,000 |
| Accounts >10,000 txns | **0** | 61,000 |

**Also cardinality:** masking `branch_code` down to 5 distinct values makes the optimizer ignore the index and full-scan. Production, with 4,000 values, does an index seek. You're measuring a database that doesn't exist.

**Where the volume comes from:**
- **Full masked production copy** — best fidelity (real skew); virtualization makes it affordable
- **Synthetic to a measured profile** — profile production's histogram first, generate to match
- **Data multiplication** — clone 1M masked customers 40× with new keys; fast, but creates artificial uniformity that flatters cache hit rates

**Then:** bulk load (drop indexes/FKs, direct path, rebuild) → **gather optimizer statistics** (skipping this invalidates whole test cycles) → **snapshot it** so later runs restore in minutes instead of reloading for hours → **restore before every run**, because a perf run mutates data and run 2 isn't comparable to run 1.

**Honest caveat:** if test has 8 CPUs and production has 64, the absolute numbers don't transfer no matter how good the data is.

**One-liner:** *"Functional needs the right record, performance needs the right shape. I'd profile production's distribution first — uniform data hides the whale accounts that actually break you — build the volume once with a bulk loader, gather stats, snapshot it, and restore before every run."*

---

## 2.5 The cache trap (know this cold)

**Q: Your 5,000 TPS test returns p95 = 12ms against a 200ms target. Why is that bad news?**

Because it's a **false negative**. If every virtual user authenticates as `customer_1001`, that customer's rows and index pages sit in RAM after the first request. For the remaining 18 million requests the database **never touches disk**. You measured memory.

- Memory is ~100–1,000× faster than disk. That's the whole effect.
- Production has 2 million distinct accounts and a cache holding maybe 5,000 — so ~99.75% of real requests *do* go to disk, which is exactly the work you skipped.
- **Counter-intuitive tell:** adding more load makes the fake result *better*, because more users hit the same cached rows. If latency improves as load increases, you're measuring a cache.
- It stacks across four layers: app cache (Redis) → query plan cache → DB buffer cache → OS/SSD cache. Several multipliers, not one.

**How to spot it in five minutes:** result beats target by 20× · disk I/O near zero during the run · buffer cache hit ratio pinned at ~100%.

**Fix, in data terms:** millions of **distinct** inputs; **production's actual hot/cold skew** (not perfectly random either — that swings too far and makes you look worse than reality); and a dataset **genuinely larger than server RAM**, or the whole database lives in memory permanently and disk never matters.

**One-liner:** *"12ms against a 200ms target is a red flag, not a win — if every user hits the same customer, that row is in RAM after the first request and I'm measuring memory. The fix is millions of distinct inputs in production's real hot/cold distribution, with a dataset bigger than the server's memory."*

---

## 2.6 Reproducing a production defect without production data

**Q: Sev-2 shows `NaN` on one customer's statement. Dev wants the customer's data. Compliance says no.**

**Don't move the record — move the characteristics.**

Get the stack trace and failing SQL, then profile the failing record against a normal one:

| Field | Failing | Typical |
|---|---|---|
| `loan_status` | ACTIVE | ACTIVE |
| `outstanding_balance` | **0.00** | 14,500.00 |
| `last_payment_date` | yesterday | 30 days ago |

Trigger identified: **"active loan with a zero balance"** → division by zero. Five words. You never needed the customer.

Then generate a **synthetic twin** with those exact conditions and hand over `L-900001`.

**The senior point — masking can destroy the bug.** If you had taken a masked extract, `NUMERIC_NOISE` on `outstanding_balance` turns `0.00` into `847.32`, the bug vanishes, and the dev closes it "cannot reproduce". So if a real extract is genuinely needed, you must know **which value triggers the defect and exclude it from masking**, under an approved expiring exception — otherwise the exercise produces a false negative and is worse than useless.

**Close the loop:** add the case to the permanent regression pack with synthetic data; add zero/negative/boundary values to the standard edge-case catalogue for every monetary field.

**One-liner:** *"I move the customer's characteristics, not their data, and build a synthetic record with the same conditions. And critically — if we ever do extract the real record, I need to know which value triggers the defect, because masking a zero balance into a non-zero one makes the bug disappear."*

---

## 2.7 Developers want the masked database on their laptops

**Q: Devs are blocked waiting for the weekly refresh and want a local copy.**

**Say yes to the need, no to the mechanism.** Their real problem is wait time; the laptop copy is just the only fix they could think of.

- **Default to synthetic, not masked.** Masked production is still derived from real people — residual re-identification risk, still personal data in most readings, and on an unmanaged laptop there's no audit, no expiry, it syncs to personal cloud and survives the leaver process.
- **They need ~200 rows, not 40 million** — a thin, referentially-complete slice covering the main states.
- **Data as code:** seed data / recipes in the repo, versioned with the schema. `docker compose up` → local DB seeded in 30 seconds. No ticket. New feature needs new data → that requirement ships **on the same branch as the code**, so data and schema can't drift.
- **Local container per developer**, not a shared dev DB — no collisions, and broken state is fixed by destroying the container.
- **For the genuine exceptions: bring the developer to the data.** Ephemeral virtual database inside the perimeter, over VPN, time-boxed and audited. Data never lands on the laptop.
- Bonus: local, CI and pipeline all seed from the same versioned dataset → *"works on my machine"* mostly disappears.

**One-liner:** *"Their problem is wait time, so I give them something faster than a copy: synthetic seed data in the repo, local database up in thirty seconds, no ticket. Synthetic because masked production on an unmanaged laptop is still personal data with no audit and no expiry — and for the rare case needing real volume, I bring the developer to the data with a time-boxed environment."*

---

## 2.8 UAT: business users demand real customers

**Q: They control go-live and say masked data is unusable gibberish.**

**Concede the valid half: the data is bad.** If it renders as `XXXXX`, `TKN_8fa2b1`, `123 Fake Street`, they genuinely cannot tell a data problem from a defect. That's a **masking quality defect you own.**

- **Fix realism**: names from real name pools, addresses in real postcodes, checksum-valid IBANs/cards, plausible balances, **consistently shifted dates** so a 30-day-overdue loan is still 30 days overdue.
- **Stop over-masking.** Product code, branch, region, tier, currency, channel are **not PII**. Scramble `region` and they can't validate the regional fee rule. Mask what identifies a person; keep business meaning.
- **Replace recognition with documentation — the real unlock.** A UAT data sheet:

| Test customer | Profile | Expected result |
|---|---|---|
| TDM-001 Priya Raman | HNW, 3 accounts, £2m | Fee waived, priority routing |
| TDM-002 Daniel Osei | Dormant 26 months, £340 | Reactivation + KYC re-check |
| TDM-003 Amara Nwosu | Mortgage, 45 days arrears | Tier-2 fee £75, letter generated |

They no longer need to recognise anyone — they have a character *and the answer key*.

- **Build to their script**: provision data matching each UAT case, or let them request it in business language via self-service. Their real daily pain is *"I spent forty minutes hunting for a customer who fits."*
- **Determinism** so TDM-001 is the same person after every refresh — otherwise their scripts are worthless.
- **Governed door open**: a real case goes through the exception register — minimal scope, separate approver, expiry, audited, view-only inside the perimeter.

**One-liner:** *"Half their complaint is valid — unusable data is a masking quality bug I own. So I fix realism, stop over-masking non-PII business fields, and give them a data sheet of named test customers with documented profiles and expected outcomes. That replaces 'I recognise this customer' with something better: 'I know what this customer should do.'"*

---

## 2.9 Migration testing (data is the thing under test)

**Q: Core banking migration, 30 years of history, 40M customers, 8-hour window.**

**The inversion:** everywhere else data is the *input*; here the data **is what's being tested** and the migration logic is the "feature".

- **Synthetic cannot prove a migration.** The risk is 30 years of accumulated mess you can't invent because you don't know it yet. This needs a **full-volume masked production copy**. Subset for the fast dev loop; full volume for every rehearsal and the final proof.
- **Profiling the source *is* your test design:**

| Profiling finds | Test case |
|---|---|
| 14 date formats across eras | Does each convert? |
| 3,200 accounts with no customer | Orphans: reject or placeholder? |
| Accented / non-Latin names | EBCDIC → UTF-8 survives? |
| 180 negative balances | Does the new platform reject them? |
| Status codes A/C/D/X + blanks | Are X and blank even mapped? |
| One customer, 412,000 transactions | Loader timeout? |

- **Reconciliation is the test type**, four layers: row counts per table/entity · **control totals to the penny** (catches truncation, rounding, sign flips) · record-level hash comparison · RI in the target.
- **Rejects must reconcile**: 40,000,000 in = 39,999,988 loaded + 12 rejected, each with a reason code.
- **THE TRAP:** mask source and target **independently** and nothing reconciles — `Priya Raman` becomes a different person on each side. **Both sides must be masked deterministically from the same key, one central vault.** Decide this before the first extract.
- **Freeze both sides at the same instant** (coordinated point-in-time), or counts never match because four hours of business happened.
- **Rehearse from a restored snapshot** every time, so runs are comparable — and **time every rehearsal**, because the window is itself an acceptance criterion.
- **Test the rollback.** Untested rollback is not a rollback plan.

**One-liner:** *"In a migration the data is the thing under test, so synthetic proves nothing — the risk is 30 years of legacy mess I discover by profiling the source, and that profiling becomes my test cases. The tests are reconciliation: counts, control totals to the penny, record-level hashes, and rejects that balance. The critical decision is masking both sides deterministically from the same key — mask them independently and reconciliation is impossible."*

---

## 2.10 The migration doesn't fit the window

**Q: Rehearsal takes 11 hours, window is 8, logic is correct.**

**Decompose first** — you can't optimise an aggregate:

| Stage | Time |
|---|---|
| Extract | 1h 30m |
| Transform | 1h |
| **Load** | **5h 30m** |
| Index rebuild + stats | 2h |
| Reconciliation | 1h |

Load + index = 68%. Everything else is noise.

**The big win — move work out of the window:**
- **Most of that data is immutable.** A 2011 transaction will never change. Pre-migrate history days/weeks early; on the night migrate only what's still moving.
- **Better: pre-load everything, then CDC the delta.** Load 40M a week early, capture changes with CDC, and on the night **apply 200,000 changes instead of 40 million inserts**. Bonus: you've been proving the load works for a week instead of betting on one Saturday.

**Then mechanics:** parallel loaders partitioned by key range · drop indexes/FKs, disable triggers, direct-path load, minimal logging, rebuild after · rebuild indexes in parallel, sample stats.

**Then scope:** does the new platform need 30 years *live*, or 7 live + archive? Migrating 23 years nobody queries is pure window cost.

**Then shape:** phased migration by region/product across several weekends, or a parallel run with CDC sync and gradual traffic switch (no big-bang window at all).

**Never fill the window:** 4h migration · 1h critical validation · 1h contingency · 2h rollback capacity. And a **pre-agreed point of no return** — *"not past stage 3 by 02:00, we abort"* — decided in daylight, not at 3am.

**Validation must fit too:** counts + control totals in the window for the go/no-go; deep field-level reconciliation after go-live.

**One-liner:** *"Decompose the 11 hours first — it's usually load and index rebuild. Then the fix isn't tuning, it's moving work out of the window: history is immutable, so pre-migrate it and use CDC to apply only the delta on the night. After that, parallel loaders and proper bulk loading. And never plan to fill the window — keep contingency and rollback time, with a pre-agreed point of no return."*

---

## 2.11 API vs UI vs batch — different data, not more data

**Q: Same feature tested three ways. How do the data needs differ?**

**UI (30 tests, 40 min) — few records, each complete**
- Expensive per test → fewest records, but **fully populated**: a null optional field renders a blank panel or a spurious validation error.
- **The UI's constraints bind your data**: field lengths, format masks, dropdowns. A 60-char masked name in a 40-char field fails on data, not code. Masked values must exist in the reference list.
- **You need test *users*** with the right roles — routinely forgotten.
- **Consumable data hurts most here** — closing an account uses it up.
- Layout edge cases are genuinely valuable: very long names, apostrophes, accents, £9,999,999.99.

**API (400 tests, 3 min, parallel) — volume, isolation, payloads**
- Much of the "test data" is **request payload**, not database rows: missing mandatory fields, wrong types, null vs absent, invalid enum, 10,000-char strings, boundaries.
- **Parallelism makes isolation mandatory** — each test provisions and deletes its own record.
- **Authorisation tests need data you don't own** — an account belonging to another customer/tenant, to prove A can't touch B's. Deliberate data requirement people forget.
- Idempotency / duplicate-request tests need a fresh record per attempt.
- Cheapest setup path: the API is its own data factory.

**Batch — the data is a file**
- Fixed-width / CSV / copybook layout, with **header + trailer, record count in the trailer, sequence numbers, checksums**. A trailer saying 500 over 499 records is a mandatory negative test.
- **Data must align with the run date** — the job selects `where closure_date = today`. Wrong dates → processes zero rows → "passes" having done nothing.
- **Rejects tested explicitly**: 500 in → 497 processed + 3 rejected, reject file readable and reconciling.
- **State carries across cycles** — day 1 closes it, day 2 must not re-close. Needs a day-0 snapshot and replay.
- **Restart/recovery**: kill mid-run, restart, no duplicates and no skips.

**The practical trick:** **set up at the lowest layer, assert at the layer under test.** Never click through twelve UI screens to reach the thirteenth — call the API to create the account, use the UI only for the journey. Turns a 40-minute pack into 12 and removes most of its flakiness.

**One-liner:** *"The layer changes what the data is. UI needs a handful of fully-populated records plus login users, and suffers most from consumable data. API needs volume, parallel isolation, and payload variants — plus records owned by another user for authorisation tests. Batch isn't rows at all, it's files with control counts, dated to the run date, with reject files that reconcile. And I'd set data up via API even for UI tests."*

---

# PART 3 — RAPID-FIRE DEFINITIONS

| Term | Crisp answer |
|---|---|
| **Subsetting** | A referentially-complete slice of production, driven by a filter — small enough to be usable, with parent/child relationships intact. |
| **Deterministic masking** | Same input + same secret key → same masked output everywhere, irreversibly. This is what preserves RI across systems. |
| **Referential integrity** | Every foreign key still points to a valid parent after masking/subsetting — within an app *and* across apps. |
| **Synthetic data** | Artificially generated (no production origin), structurally/statistically realistic, covering positive + negative + edge cases, RI intact. |
| **Masking vs subsetting** | Masking changes *values* (de-identify for compliance); subsetting changes *volume*. Orthogonal — usually do both. |
| **Static vs dynamic masking** | Static **persists** a masked copy (what TDM does). Dynamic masks **at query time by role** — the real value stays in the DB. |
| **Data virtualization (VDB)** | Near-instant, space-efficient copy from a snapshot via copy-on-write; bookmark, refresh, rewind, reset. Full-size to the tester, minimal storage. |
| **Point-in-time / coordinated extraction** | Capturing multiple sources at the same logical instant so cross-system state is consistent — no mid-transaction skew. |
| **Data reservation** | Locking a specific data set or environment slice to a team/run so nothing else consumes or mutates it. |
| **Data pool** | A shared inventory of ready-to-use data. Pool = supply; reservation = exclusive claim on part of it. |
| **PII discovery / classification** | Scanning schemas + data (name, pattern, content sampling) to label sensitive fields — produces the catalogue that drives masking coverage. |
| **Maker-checker (four-eyes)** | Segregation of duties: whoever creates/requests cannot approve. A second authorised party signs off. |
| **FPE** | Format-preserving encryption — output keeps format, length and charset, and is **bijective**, so it's collision-free and safe for primary keys and checksum fields. |
| **Schema drift** | Source structure changes (new columns/tables, type changes) that break subset rules, masking coverage or RI if not detected. |
| **Driver / anchor table** | The table the subset starts from; the filter is applied here and extraction walks FKs outward. |
| **Data lineage** | End-to-end trace of where a data element originates, how it transforms, and every system it flows through. |
| **Gold copy** | The authoritative, masked, validated baseline everyone provisions or refreshes from — the known-good reset point. |
| **Data aging / date shifting** | Shifting all dates by a consistent offset so temporal relationships hold (birth < account-open < transaction; 30 days overdue stays 30 days overdue). |
| **Sensitive-but-not-PII** | Salaries, balances, pricing, trade secrets, MNPI, API keys — confidential without identifying a person, still needs protection. |
| **Test data coverage** | Do you have data for every scenario — positive, negative, edge, and each business variation. **Measured as** % of scenarios with data available on demand. |

---

# PART 4 — TOOLS

## 4.1 Delphix — data virtualization

| Concept | What it is |
|---|---|
| **dSource** | The ingested copy of the source inside the engine; kept current by pulling changed blocks + logs |
| **VDB** | Virtual database — a writable thin clone sharing blocks with the dSource via copy-on-write |
| **TimeFlow** | The timeline of a dSource/VDB: snapshots plus the transaction logs between them |
| **LogSync** | Continuous transaction-log capture, so you can provision to **any point in time**, not just snapshot boundaries |
| **Bookmark** | A named, shareable, retention-pinned pointer to a specific point on a timeline; can span multiple sources for a consistent multi-DB set |
| **Self-service** | Branch / reset / refresh / restore for developers without a DBA |

**Mechanics:** built on a ZFS-derived copy-on-write filesystem. Snapshot = freeze block pointers (instant, ~zero space). Provision = **writable clone** of those blocks, exported to a target host and started as a real database instance. Rewind = re-clone from an earlier snapshot, then **replay logs** forward to the exact SCN/LSN, then engine recovery to a consistent open. Nothing is copied — that's why 10TB provisions in minutes.

**Strengths:** provisioning speed, storage savings, arbitrary PITR, developer self-service.
**Limits:** needs its own engine/appliance and control of the filesystem — managed cloud DBs (RDS, Azure SQL) don't fit the block-level model, which forces a logical approach.

**Is it replicable?** Yes — Delphix *is* built on open-source ZFS, so the CoW snapshot/clone primitive is available to anyone. The moat isn't the storage trick; it's breadth of engine support, arbitrary PITR across all of them, and a decade of operational hardening.

## 4.2 IBM InfoSphere Optim — the classic subsetting engine

| Concept | What it is |
|---|---|
| **Access Definition** | Defines the extract: start table, related tables, relationships, row filters |
| **Extract / Insert / Load / Convert** | The processing steps — extract to file, then load or transform into the target |
| **Compare** | Source-to-target comparison for validation |
| **Optim Data Privacy** | The masking component |
| **Archive** | Move historical data out of production (its other big use case) |

**Strengths:** enormous engine breadth **including mainframe** (DB2 z/OS, IMS, VSAM), very mature RI-aware subsetting, archiving.
**Limits:** heavier, more batch/traditional, weaker on self-service and modern CI integration.

## 4.3 Broadcom (CA) Test Data Manager

| Concept | What it is |
|---|---|
| **Datamaker** | Design and generate test data |
| **Test Data Warehouse** | Versioned, reusable, publishable data sets |
| **Find & Reserve** | Self-service portal — testers search for data matching a scenario and **reserve** it |
| **Javelin** | Orchestration / workflow |

**Strengths:** synthetic generation, self-service reservation, and **data coverage analytics** — telling you which scenarios you *don't* have data for.
**Limits:** licensing and setup weight.

## 4.4 GenRocket — real-time synthetic generation

| Concept | What it is |
|---|---|
| **Domain** | The data model / business area |
| **Generator** | Produces values for an attribute (with rules, ranges, patterns) |
| **Receiver** | Output format + destination (CSV, JSON, XML, SQL, Kafka, files) |
| **Scenario** | A runnable configuration; **Test Data Cases** give self-service |

**Strengths:** speed and volume of generation, precise **edge-case control**, no PII at all, designed to be called from CI.
**Limits:** it's a generator — not the tool for subsetting or masking existing production data.

## 4.5 K2View — entity-based

| Concept | What it is |
|---|---|
| **Micro-Database** | One encrypted micro-DB **per business entity** (per customer), assembled from all source systems |
| **Logical Unit (LU)** | The entity schema definition |
| **Fabric** | The platform that ingests, stores and serves entities |

**Strengths:** cross-system entity completeness and **RI by design** (the entity is the unit, so it can't be half-provisioned), masking in motion, and it's a natural fit for entity-level provisioning and right-to-be-forgotten.
**Limits:** requires modelling every entity up front; a different mental model to table-based tooling.

## 4.6 Others worth one line

- **Informatica TDM** — subsetting, masking, generation; Persistent + Dynamic Data Masking; strong in Informatica shops.
- **Tonic.ai** — developer-focused synthetic data, strong on modern stacks.
- **Redgate SQL Provision / Clone** — SQL Server-centric cloning + masking.
- **DATPROF** — subsetting, masking, privacy; lighter-weight.
- **Curiosity Software** — model-based test design driving test data.
- **Accelario / Delphix alternatives** — virtualization + masking.

## 4.7 Tool comparison — which for which problem

| Problem | Reach for |
|---|---|
| Provision many full-size copies fast, cheaply | Virtualization (Delphix-style) |
| Rewind an environment to a point in time | Virtualization + log sync |
| RI-safe subset across many engines incl. mainframe | Optim |
| Self-service "find me data matching this scenario" | CA/Broadcom TDM (Find & Reserve) |
| Edge cases / negative data / new feature with no prod data | GenRocket (or any generator) |
| Entity-complete data across 15 systems | K2View-style entity approach |
| Local developer data, no PII, in CI | Synthetic generation + data-as-code |

## 4.8 Tool interview questions

**Q: How would you evaluate and choose a TDM tool?**
Evaluation criteria, in priority order: **source/target coverage** (do they support your engines, including mainframe if relevant) · **masking breadth + determinism across engines** · **subsetting with cross-system RI** · **synthetic generation capability** · **self-service and API-first** (can CI call it) · **discovery/classification quality** · **governance**: RBAC, audit, maker-checker · **performance at your volumes** · **total cost incl. storage** · **skills and support**. Then run a **timeboxed PoC on your two hardest sources**, not a vendor demo on theirs.

**Q: How do you deliver TDM with no tool at all?**
Scripted and version-controlled: SQL/ETL for RI-aware extract, a deterministic masking library with the key in a vault, generators for synthetic, Flyway/Liquibase for schema, containers for local data, a pipeline stage for provisioning + validation, and a documented catalogue. Slower to build, but the *practice* matters more than the product.

**Q: Build vs buy?**
Buy for breadth (many engines, mainframe, PITR) and for governance you'd otherwise have to build. Build when your estate is narrow, your needs are specific, or you need deep integration with your own platform. The moat in commercial tools is engine breadth and operational hardening, not the core algorithms.

**Q: What's the risk of tool lock-in?**
Masking config, subset definitions and generation rules become proprietary artifacts. Mitigate by keeping the **masking key and the rule definitions** exportable and documented, and by holding the classification catalogue in your own store.

---

# PART 5 — CI/CD

**Q: Where does TDM fit in a CI/CD pipeline?**

As explicit stages with their own gates:

```
commit
 └─ build + unit tests            → synthetic fixtures from the repo (no external data)
 └─ schema migration (Flyway)     → versioned DDL applied to an ephemeral DB
 └─ data seed                     → deterministic seed set, fixed seed
 └─ integration / API tests       → each test provisions + tears down its own data
 └─ DATA HEALTH GATE              → schema parity, reference data present, RI spot-check
 └─ deploy to SIT
 └─ provision test data (tagged with build ID)
 └─ regression suite
 └─ COMPLIANCE GATE               → masking coverage + leak scan + cardinality check
 └─ teardown by tag
 └─ publish test report + data report
```

**Q: How do you version test data?**
Data spec lives **with the code**: seed files or generation recipes in the repo, versioned alongside the schema migrations. A branch that changes the schema ships the data change too. For large sets, version the *recipe* plus a fixed **seed**, not the rows. Tag gold-copy snapshots with a version and reference that tag from the pipeline.

**Q: How do you handle schema migrations and data together?**
Schema via Flyway/Liquibase; the seed/fixture set is migrated in the same PR. CI proves it by building a database from scratch (migrations + seed) on every commit — which also continuously tests your migration path.

**Q: Ephemeral environment per pull request?**
Yes, where feasible — it's the cleanest answer to isolation. Container or virtual DB per PR, seeded from the versioned dataset, destroyed on merge. Where a full ephemeral environment isn't possible, fall back to **key-range partitioning** in a shared environment.

**Q: Should a data quality failure break the build?**
Yes for **hard** failures — unmasked PII detected, RI broken, a classified PII field with no masking rule. Those are release-blocking, and treating them as warnings is how they become permanent. Warn (don't block) on drift and coverage gaps, but track them and report the trend.

**Q: Where do masking keys and DB credentials live in a pipeline?**
In a secrets manager / vault, injected at runtime as environment variables — never in the repo, never in build logs, never in a config file. The masking key in particular must be **centrally held and shared**, because determinism across systems depends on every job using the same key. Rotate it deliberately, knowing a rotation invalidates cross-system consistency with previously masked data.

**Q: How do you keep pipeline runs fast when data setup is slow?**
Snapshot/restore instead of rebuild · seed the minimum for the layer being tested · parallelise provisioning · cache the container image with the seeded DB · push data creation down to the API layer.

**Q: How do you know the data stage is healthy over time?**
Track **data-caused pipeline failures** as its own metric, separate from code failures, plus provisioning duration and health-gate failure rate. If data-caused failures aren't trending down, the strategy isn't working.

---

# PART 6 — AUTOMATION

**Q: How do you automate test data provisioning end to end?**

Five capabilities, in build order:

1. **API-first provisioning** — everything the UI can do, a pipeline can call. Without this, nothing else is automatable.
2. **Data as code** — recipes/fixtures in version control, reviewable, reproducible from a fixed seed.
3. **Self-service catalogue** — requests in business language, saved and reusable, so demand doesn't queue behind an engineer.
4. **Automated validation** — RI, masking coverage, leak, cardinality, format checks run automatically after every provision.
5. **Automated lifecycle** — scheduled refresh, expiry, and **teardown by tag** so nothing orphans.

**Q: How does an individual automated test actually get its data?** Patterns, best to worst:

| Pattern | Verdict |
|---|---|
| Test calls a factory/builder to create exactly what it needs, then tears down | **Best** — isolated, parallel-safe, self-documenting |
| Test calls a TDM self-service API for a scenario ("dormant account") | **Good** — thin tests, reusable definitions |
| Test claims from a pre-provisioned pool, releases after | **Acceptable** — needs reservation; watch for exhaustion |
| Test uses hardcoded IDs seeded manually | **Bad** — the flaky-test root cause |
| Test depends on an earlier test's data | **Worst** — order-dependent, unparallelisable |

**Q: Automation anti-patterns to call out**
- Hardcoded IDs (`customer_1001`) and shared mutable fixtures
- Absolute dates in fixtures — always compute relative to run time
- `sleep(30)` waiting for a batch — poll for the actual state change
- No teardown → environment drifts until someone rebuilds it by hand
- Tests that only pass in a fixed order
- Assertions that silently pass when the data is missing (assert your *precondition* explicitly)
- Provisioning through the UI for speed reasons ("automate the setup, not the setup's UI")

**Q: What do you automate on the governance side?**
- **Discovery/classification** on a schedule, and always on the delta after a schema change
- **Masking coverage check** — every classified PII field has a rule; fail if not
- **Leak scan** after every refresh — pattern scan for real-looking identifiers, plus hashed comparison against source
- **Cardinality/uniqueness gate** — catches masking that collapsed a column (the cross-tenant-bug enabler)
- **Schema parity check** between production and each environment
- **Exception expiry** — approved deviations lapse automatically and become findings
- **Audit trail** — every provision, mask, refresh and approval recorded immutably

**Q: How do you automate validation that masking actually worked?**
Four checks, and run them as a gate not a report: **leak** (no masked value equals a live source value; no value still validates as a real-world identifier) · **format** (Luhn, IBAN mod-97, regex contracts still pass) · **RI** (one source value maps to exactly one masked value everywhere) · **cardinality** (distinct counts didn't collapse; keys didn't collide). Store the result as dated evidence — that's what an auditor wants, not a screenshot.

**Q: How would you automate a refresh?**
Scheduled job: quiesce → snapshot the current state (rollback point) → refresh from source or gold copy → apply masking → **date-shift** → re-run classification on the delta → run the validation gate → publish a tagged snapshot → notify teams → release reservations. If the gate fails, roll back to the pre-refresh snapshot rather than leaving a half-masked environment live.

**Q: What can't (or shouldn't) be automated?**
Approving an exception (four-eyes needs a human), the decision to use real production data, the go/no-go on a migration window, and the business judgement in UAT. Automate the mechanics, keep the accountability human.

---

# PART 7 — GENERATIVE AI AND TDM

This is the section interviewers are adding in 2025–26, and most candidates have no structured answer. There are **two separate topics** and conflating them is the classic mistake:

- **A. GenAI *as a tool* for doing TDM** — using LLMs to generate, classify, and design test data.
- **B. TDM *for* AI systems** — providing test data to test an application that itself contains an LLM.

## 7.1 GenAI as a tool for TDM — where it genuinely helps

| Use case | Why it works |
|---|---|
| **Natural-language test data requests** | *"I need a customer with a $100 DDA and a delinquent mortgage"* → parsed into a structured provisioning plan. Removes the single biggest tester friction: not knowing the schema. |
| **Unstructured PII discovery** | Free-text fields — call notes, complaint letters, chat logs, scanned documents — where a column-level regex can't help. NER finds an SSN embedded in prose. This is the strongest technical use case. |
| **Classification assistance** | Suggesting the PII type and masking function for a newly discovered column, using the column name, sample values *and* surrounding table context. Still needs human confirmation. |
| **Realistic unstructured content** | Generating plausible complaint letters, adviser notes, product descriptions, chat transcripts — genuinely hard to do with rule-based generators. |
| **Coverage gap analysis** | Reading acceptance criteria / user stories and proposing the positive, negative and boundary cases you have no data for. |
| **Rule and script authoring** | Drafting subset filters, masking rules, generation recipes, and reconciliation SQL from a plain-English description. |
| **Explaining failures** | Turning a validation finding into a plain-language cause plus a proposed fix. |
| **Relationship inference** | Suggesting implicit relationships where FKs were never declared — very common in legacy schemas. |

## 7.2 Where GenAI must NOT be used — say this unprompted

This is what separates a considered answer from a hype answer.

1. **Never send production data to an external LLM.** Prompting a hosted model with real customer rows is an unapproved data transfer to a third-party processor — a reportable incident in most regimes, regardless of the vendor's retention promise. If a model is involved anywhere near real data, it must be **self-hosted / in-tenant**, with no training on your inputs.
2. **Never use an LLM as the masking function.** Masking must be **deterministic and repeatable** — same input, same output, every time, in every system. An LLM is probabilistic; it will mask the same SSN differently on two runs and destroy referential integrity. Use FPE or a keyed deterministic algorithm; the LLM has no role in the transform itself.
3. **Never trust generated data without validating it.** LLM output is *plausible*, not *valid*. It will happily produce an IBAN that fails mod-97, a card that fails Luhn, a state/ZIP mismatch, or a date of birth after the account-open date. Every generated record goes through the same rule validation as anything else.
4. **Don't let it silently break RI.** Generated child records with invented parent keys are the classic failure. Generation must be constrained by the schema and the relationship graph.
5. **Careful with memorisation.** A model fine-tuned on production data can regurgitate real records. If you fine-tune anything, fine-tune on **masked or synthetic** data, and test for leakage.
6. **Non-determinism breaks CI.** If a nightly pipeline asks an LLM to generate data, the dataset differs every night and your failures aren't reproducible. Use it to author the **recipe** once; run the deterministic recipe in the pipeline.
7. **It doesn't know your business rules.** "Dormant" means something specific in your bank. The model will guess, confidently.

**The pattern that resolves all of this:** use the LLM at **design time**, and a deterministic engine at **run time**. The model helps you author the rule, interpret the request, or classify the column — a human approves it — and then plain code executes it identically every time.

## 7.3 Likely interview questions and answers

**Q: How would you use GenAI in test data management?**
*"At design time, not run time. Three places I'd use it: interpreting a tester's plain-English request into a structured provisioning plan; discovering PII in unstructured text where column-level rules can't reach; and generating realistic unstructured content like complaint letters. What I wouldn't do is use it as the masking function — masking has to be deterministic for RI to survive, and an LLM is probabilistic — or send any real data to a hosted model. The pattern is: model proposes, human approves, deterministic code executes."*

**Q: Can GenAI replace synthetic data generators?**
Not for structured relational data. Rule-based generators win on **determinism, volume, referential integrity and cost** — millions of rows, reproducible from a seed, guaranteed to satisfy constraints. LLMs win where the content is **unstructured and needs to read naturally**. The sensible architecture is hybrid: deterministic generator for the relational skeleton, LLM for the free-text fields hanging off it.

**Q: What are the risks of using GenAI for masking?**
Non-determinism (breaks cross-system RI), no format guarantees (fails checksums and validations), potential memorisation of training data, no auditability of *why* a value was produced, cost and latency at volume, and — if hosted — an unapproved transfer of personal data. Masking needs to be provable to an auditor; "the model decided" is not provable.

**Q: Is synthetic data from an LLM safe from a privacy point of view?**
Not automatically. Two things must be true: the model must not have been trained or fine-tuned on the real data (or you risk regurgitation), and the output must be tested for **re-identification** — that no generated record is close enough to a real individual to identify them. Synthetic is only privacy-safe when you can *demonstrate* no linkage back, which means testing for it, not assuming it.

**Q: How does GenAI change the TDM role?**
It moves the work up a level. Less time hand-writing masking rules and hunting for records; more time on **governance, validation and design** — deciding what's correct, proving it, and owning the controls. The scarce skill becomes judgement about data correctness and compliance, not SQL throughput. Worth adding honestly: it also raises the risk surface, because it's now trivially easy for a well-meaning tester to paste production rows into a chat window — which makes **education and preventive controls** part of the job.

**Q: How would you govern GenAI use in a TDM function?**
Written policy on what may and may not be sent to a model · self-hosted or in-tenant models for anything touching real data · **human-in-the-loop approval** on any generated rule or classification before it takes effect · validation gates on all generated data · audit trail recording that a value was AI-proposed and who approved it · and no fine-tuning on unmasked data.

## 7.4 TDM *for* testing AI systems — the harder, newer question

**Q: The application you're testing now contains an LLM feature. How does test data change?**

This is genuinely different, and worth having an answer for:

- **Non-deterministic output breaks conventional assertions.** You can't assert exact string equality. Testing shifts to **properties**: does it cite a real account, does it refuse out-of-scope requests, is the tone compliant, does it stay within policy. Data needs an expected *property*, not an expected *string*.
- **You need adversarial test data** — prompt-injection strings embedded in ordinary-looking data fields, because the model may read a customer's "notes" field and follow instructions in it. So your test data now includes deliberately malicious content in *data* fields, which is a new category.
- **PII leakage testing** becomes a data-design problem: seed a known synthetic identifier and test whether the model can be induced to reveal it.
- **Bias and fairness testing** needs deliberately **balanced** data across protected characteristics — the opposite of production's natural skew, and a genuinely new requirement for a TDM function.
- **Golden datasets with human-rated expected answers** replace exact-match fixtures, and they need versioning and periodic re-rating.
- **RAG systems need test data in the vector store too** — the retrieval corpus is now test data you must provision, mask and version, not just the relational tables.

**One-liner:** *"For AI features, test data stops having a single expected value and starts having expected properties — so I'd provide golden datasets with human-rated answers, deliberately balanced data for bias testing, seeded synthetic identifiers to test for leakage, and adversarial content embedded in ordinary data fields to test prompt injection. And the retrieval corpus becomes test data I have to provision and version like anything else."*

## 7.5 The two sentences to have ready

1. *"GenAI belongs at design time, not run time — model proposes, human approves, deterministic code executes. Masking can never be probabilistic or referential integrity dies."*
2. *"No real data goes to a hosted model. If a model touches production data it's self-hosted, in-tenant, and not training on our inputs."*

---

# PART 8 — CLOSING MOVES

## The 90-second "walk me through your TDM experience"

> *"I've worked on TDM for banking data across [engines]. My focus has been three things: making test data safe, making it available without a ticket, and being able to prove both.*
>
> *On the safety side — PII discovery and classification, deterministic masking with a shared key so referential integrity survives across systems, FPE where the field is a key or a fixed-width format, and independent validation afterwards: leak scans, cardinality checks, and evidence stored for audit.*
>
> *On availability — subsetting from driver tables with RI intact, synthetic generation for scenarios production doesn't contain, and self-service so testers request in business language rather than raising a ticket.*
>
> *On proof — I care about time-to-data as the headline metric, plus data-caused test failures, coverage, and zero PII incidents. The thing I'd most want to bring here is treating test data as a pipeline stage with its own gates, rather than something you fix when a test goes red."*

## Questions to ask them

- How is test data provisioned today, and what's the typical wait?
- How many environments, and how are they shared between teams?
- Where does masking happen — on extract, or after load?
- Is there a classification catalogue, and how current is it?
- What proportion of test failures turn out to be data?
- How is a right-to-be-forgotten request handled for non-production today?
- Is TDM a service other teams consume, or a team that does the work for them?

## Traps to avoid in the room

- Saying "we mask it" without saying **deterministically, with a shared key**
- Forgetting **FPE** when the field is a primary key or fixed-width
- Treating masked data as automatically safe to put anywhere (laptops, personal cloud)
- Answering "how do you build it" and never "how do you prove it"
- Confusing **static** (persisted copy) with **dynamic** (query-time by role) masking
- Reaching for volume when the question is about **distribution** (performance)
- Reaching for synthetic when the question is about **migration** (needs real mess)
- Proposing reservation when **isolation** scales better
- Forgetting that masking can **destroy the defect** you're trying to reproduce
- Never mentioning a metric

## The five sentences worth memorising

1. *"Deterministic masking with one shared, vault-held key is what makes referential integrity survive across systems."*
2. *"FPE for keys and fixed-width fields — it's bijective, so it's format-preserving and collision-free."*
3. *"Functional testing needs the right record; performance testing needs the right shape at the right size."*
4. *"A test that passes on unrealistic data isn't a pass, it's a false negative — my first job is making the test capable of failing."*
5. *"Time-to-data is the metric I'd report to leadership: request to usable data, days down to minutes."*
