# Discovery: value-only PostgreSQL inventory

Production DiscoveryService and JDBC sampler; fictional VARCHAR fixtures, opaque c0... column names, no custom patterns or type filters. Six rows per column. Registration/persistence mocked. Disposable schema removed after scanning. A match means this fixture was recognized, not universal accuracy or validation of an issued identifier.

| Intended type / control | Actual finding | Confidence | Outcome | Evidence |
|---|---|---|---|---|
| EMAIL | EMAIL | 0.75 | EXACT | 6 of 6 non-empty sampled values match EMAIL; random sample of 6 non-null values |
| SSN | SSN | 0.75 | EXACT | 6 of 6 non-empty sampled values match SSN; random sample of 6 non-null values |
| CREDIT_CARD | CREDIT_CARD | 0.75 | EXACT | 6 of 6 non-empty sampled values match CREDIT_CARD; random sample of 6 non-null values |
| FIRST_NAME | FIRST_NAME | 0.65 | EXACT | 6 of 6 non-empty sampled values are common person names; no column-name match; confirm before approving; random sample of 6 non-null values |
| MIDDLE_NAME | FIRST_NAME | 0.65 | DIFFERENT TYPE | 6 of 6 non-empty sampled values are common person names; no column-name match; confirm before approving; random sample of 6 non-null values |
| LAST_NAME | LAST_NAME | 0.55 | EXACT | 4 of 6 non-empty sampled values are common person names; no column-name match; confirm before approving; random sample of 6 non-null values |
| FULL_NAME | FULL_NAME | 0.65 | EXACT | 6 of 6 non-empty sampled values are common person names; no column-name match; confirm before approving; random sample of 6 non-null values |
| DOB | NONE | — | NOT DETECTED |  |
| PHONE | PHONE | 0.75 | EXACT | 6 of 6 non-empty sampled values match PHONE; random sample of 6 non-null values |
| FULL_ADDRESS | FULL_ADDRESS | 0.75 | EXACT | 6 of 6 non-empty sampled values match FULL_ADDRESS; random sample of 6 non-null values |
| ADDRESS | ADDRESS | 0.75 | EXACT | 6 of 6 non-empty sampled values match ADDRESS; random sample of 6 non-null values |
| CITY | NONE | — | NOT DETECTED |  |
| ZIP | ZIP | 0.75 | EXACT | 6 of 6 non-empty sampled values match ZIP; random sample of 6 non-null values |
| STATE | NONE | — | NOT DETECTED |  |
| COMPANY | NONE | — | NOT DETECTED |  |
| IBAN | IBAN | 0.75 | EXACT | 6 of 6 non-empty sampled values match IBAN; random sample of 6 non-null values |
| SWIFT_BIC | SWIFT_BIC | 0.75 | EXACT | 6 of 6 non-empty sampled values match SWIFT_BIC; random sample of 6 non-null values |
| BANK_ACCOUNT | NONE | — | NOT DETECTED |  |
| ROUTING | NONE | — | NOT DETECTED |  |
| IN_IFSC | IN_IFSC | 0.55 | EXACT | 6 of 6 non-empty sampled values match IN_IFSC; format-only candidate; verify context before approving; no issuance or directory lookup; random sample of 6 non-null values |
| TAX_ID | NONE | — | NOT DETECTED |  |
| IN_GSTIN | IN_GSTIN | 0.75 | EXACT | 6 of 6 non-empty sampled values match IN_GSTIN; GSTIN structure and check digit; registration not verified; random sample of 6 non-null values |
| IN_UPI | IN_UPI | 0.55 | EXACT | 6 of 6 non-empty sampled values match IN_UPI; format-only candidate; verify context before approving; no issuance or directory lookup; random sample of 6 non-null values |
| IN_MICR | NONE | — | NOT DETECTED |  |
| IN_VID | NONE | — | NOT DETECTED |  |
| IN_PASSPORT | IN_PASSPORT | 0.55 | EXACT | 6 of 6 non-empty sampled values match IN_PASSPORT; format-only candidate; verify context before approving; no issuance or directory lookup; random sample of 6 non-null values |
| IN_VOTER_ID | IN_VOTER_ID | 0.55 | EXACT | 6 of 6 non-empty sampled values match IN_VOTER_ID; format-only candidate; verify context before approving; no issuance or directory lookup; random sample of 6 non-null values |
| IN_DRIVING_LICENCE | IN_DRIVING_LICENCE | 0.55 | EXACT | 6 of 6 non-empty sampled values match IN_DRIVING_LICENCE; format-only candidate; verify context before approving; no issuance or directory lookup; random sample of 6 non-null values |
| IN_PAN | IN_PAN | 0.75 | EXACT | 6 of 6 non-empty sampled values match IN_PAN; random sample of 6 non-null values |
| UK_NINO | UK_NINO | 0.75 | EXACT | 6 of 6 non-empty sampled values match UK_NINO; random sample of 6 non-null values |
| CA_SIN | CA_SIN | 0.75 | EXACT | 6 of 6 non-empty sampled values match CA_SIN; random sample of 6 non-null values |
| IP_ADDRESS | IP_ADDRESS | 0.75 | EXACT | 6 of 6 non-empty sampled values match IP_ADDRESS; random sample of 6 non-null values |
| PASSPORT | IN_PASSPORT | 0.55 | DIFFERENT TYPE | 6 of 6 non-empty sampled values match IN_PASSPORT; format-only candidate; verify context before approving; no issuance or directory lookup; random sample of 6 non-null values |
| DRIVER_LICENSE | NONE | — | NOT DETECTED |  |
| USERNAME | NONE | — | NOT DETECTED |  |
| PASSWORD | NONE | — | NOT DETECTED |  |
| MAC_ADDRESS | MAC_ADDRESS | 0.75 | EXACT | 6 of 6 non-empty sampled values match MAC_ADDRESS; random sample of 6 non-null values |
| GENDER | NONE | — | NOT DETECTED |  |
| MEDICAL_RECORD_NUMBER | NONE | — | NOT DETECTED |  |
| HEALTH_PLAN_ID | NONE | — | NOT DETECTED |  |
| DIAGNOSIS_CODE | NONE | — | NOT DETECTED |  |
| PRESCRIPTION_ID | NONE | — | NOT DETECTED |  |
| BIOMETRIC_ID | NONE | — | NOT DETECTED |  |
| GENETIC_DATA | NONE | — | NOT DETECTED |  |
| CVV | NONE | — | NOT DETECTED |  |
| CARD_EXPIRY | NONE | — | NOT DETECTED |  |
| DEVICE_ID | NONE | — | NOT DETECTED |  |
| COOKIE_ID | NONE | — | NOT DETECTED |  |
| GEOLOCATION | NONE | — | NOT DETECTED |  |
| RACE_ETHNICITY | NONE | — | NOT DETECTED |  |
| RELIGION | NONE | — | NOT DETECTED |  |
| FAX | PHONE | 0.75 | DIFFERENT TYPE | 6 of 6 non-empty sampled values match PHONE; random sample of 6 non-null values |
| AGE | NONE | — | NOT DETECTED |  |
| HEALTH_DATE | NONE | — | NOT DETECTED |  |
| HEALTH_DATA | NONE | — | NOT DETECTED |  |
| PERSON_ID | NONE | — | NOT DETECTED |  |
| CERTIFICATE_LICENSE | NONE | — | NOT DETECTED |  |
| VEHICLE_ID | VEHICLE_ID | 0.75 | EXACT | 6 of 6 non-empty sampled values match VEHICLE_ID; random sample of 6 non-null values |
| URL | URL | 0.75 | EXACT | 6 of 6 non-empty sampled values match URL; random sample of 6 non-null values |
| PHOTO_IMAGE | NONE | — | NOT DETECTED |  |
| SIGNATURE | NONE | — | NOT DETECTED |  |
| CARD_SERVICE_CODE | NONE | — | NOT DETECTED |  |
| FULL_TRACK_DATA | NONE | — | NOT DETECTED |  |
| PIN_BLOCK | NONE | — | NOT DETECTED |  |
| ACCOUNT_CREDENTIAL | NONE | — | NOT DETECTED |  |
| POLITICAL_OPINION | NONE | — | NOT DETECTED |  |
| UNION_MEMBERSHIP | NONE | — | NOT DETECTED |  |
| SEXUAL_ORIENTATION | NONE | — | NOT DETECTED |  |
| CRIMINAL_RECORD | NONE | — | NOT DETECTED |  |
| EDUCATION_RECORD | NONE | — | NOT DETECTED |  |
| EMPLOYMENT_DATA | NONE | — | NOT DETECTED |  |
| POSTCODE | POSTCODE | 0.75 | EXACT | 6 of 6 non-empty sampled values match POSTCODE; random sample of 6 non-null values |
| FREE_TEXT_PII | FREE_TEXT_PII | 0.85 | EXACT | identifiers inside text: EMAIL in 6 rows of 6 non-empty sampled values; found EMAIL; random sample of 6 non-null values |
| CONTROL_STATUS | NONE | — | NOT DETECTED |  |
| CONTROL_DATE | NONE | — | NOT DETECTED |  |
| CONTROL_CODE | NONE | — | NOT DETECTED |  |
| CONTROL_PRODUCT | NONE | — | NOT DETECTED |  |
| PHONE_BARE_IN | NONE | — | NOT DETECTED |  |
| ZIP_IN | NONE | — | NOT DETECTED |  |
| FULL_NAME_HINDI | NONE | — | NOT DETECTED |  |
| AADHAAR | AADHAAR | 0.75 | EXACT | 6 of 6 non-empty sampled values match AADHAAR; random sample of 6 non-null values |

Registered types: 74; exact: 28; no finding: 43; different type: 3.

## Change summary — 2026-11-27

Same fixture inventory as DISCOVERY_VALUE_ONLY_TEST_RESULTS.md: 21 to 28 exact matches,
48 to 43 no-findings, 5 to 3 different-type findings. This is not an accuracy benchmark.
66 targeted tests passed, including real PostgreSQL sampling and H2 integration tests.

- IPv4/IPv6 literal syntax checked locally without DNS; invalid octets and six-group MACs rejected as IPs.
- IFSC, UPI, passport, voter ID and driving-licence patterns generate review candidates capped at 0.55
  when column names offer no evidence. They do not verify issuance, account existence or country uniquely.
- GSTIN requires its embedded PAN shape, plausible state code and base-36 checksum; registration is not checked.
- Value-only person names require at least 60% dictionary agreement. Known categorical-only samples are
  suppressed. This can miss real names that overlap categories; useful column names still supply evidence.
- Existing UI evidence shows format-only/checksum caveats. Findings remain suggestions, not auto-approvals.

References: [RBI IFSC structure](https://www.rbi.org.in/scripts/PublicationReportDetails.aspx?ID=695),
[Department of Revenue GSTIN structure](https://dor.gov.in/files/inline-documents/Registration_29102015.pdf),
[NPCI UPI FAQ](https://www.npci.org.in/what-we-do/upi/faqs).

Scope: priorities 1 and 2 of the proposed fixes. Hindi name coverage, postal reference catalogues,
new ambiguity-review UX and Quick/Deep scan controls are not implemented by this change. No AI calls added.
See the baseline report for fixture, VARCHAR-only and mocked-persistence limitations.
