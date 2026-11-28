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
| IN_IFSC | NONE | — | NOT DETECTED |  |
| TAX_ID | NONE | — | NOT DETECTED |  |
| IN_GSTIN | NONE | — | NOT DETECTED |  |
| IN_UPI | NONE | — | NOT DETECTED |  |
| IN_MICR | NONE | — | NOT DETECTED |  |
| IN_VID | NONE | — | NOT DETECTED |  |
| IN_PASSPORT | NONE | — | NOT DETECTED |  |
| IN_VOTER_ID | NONE | — | NOT DETECTED |  |
| IN_DRIVING_LICENCE | NONE | — | NOT DETECTED |  |
| IN_PAN | IN_PAN | 0.75 | EXACT | 6 of 6 non-empty sampled values match IN_PAN; random sample of 6 non-null values |
| UK_NINO | UK_NINO | 0.75 | EXACT | 6 of 6 non-empty sampled values match UK_NINO; random sample of 6 non-null values |
| CA_SIN | CA_SIN | 0.75 | EXACT | 6 of 6 non-empty sampled values match CA_SIN; random sample of 6 non-null values |
| IP_ADDRESS | IP_ADDRESS | 0.75 | EXACT | 6 of 6 non-empty sampled values match IP_ADDRESS; random sample of 6 non-null values |
| PASSPORT | NONE | — | NOT DETECTED |  |
| DRIVER_LICENSE | NONE | — | NOT DETECTED |  |
| USERNAME | NONE | — | NOT DETECTED |  |
| PASSWORD | NONE | — | NOT DETECTED |  |
| MAC_ADDRESS | IP_ADDRESS | 0.75 | DIFFERENT TYPE | 6 of 6 non-empty sampled values match IP_ADDRESS; also matched MAC_ADDRESS; random sample of 6 non-null values |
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
| RACE_ETHNICITY | LAST_NAME | 0.45 | DIFFERENT TYPE | 2 of 6 non-empty sampled values are common person names; no column-name match; confirm before approving; random sample of 6 non-null values |
| RELIGION | FIRST_NAME | 0.45 | DIFFERENT TYPE | 2 of 6 non-empty sampled values are common person names; no column-name match; confirm before approving; random sample of 6 non-null values |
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

Registered types: 74; exact: 21; no finding: 48; different type: 5.

## Interpretation and limits

Run date: 2026-11-27. This is a capability probe, not a statistical accuracy benchmark.
The fixtures exercise all 74 built-in suggested categories plus 7 additional controls/variants.
All database columns are VARCHAR; this run does not certify numeric, binary, CLOB, JSON/XML,
all language variants, custom patterns, or other database engines. Each column has six rows
cycling through three to six fictional example values. Image/biometric categories use placeholder
text rather than actual images/templates. No image recognition is tested or implied.
Aadhaar and SIN fixtures are synthetic checksum-valid examples, not verified unissued identifiers.
The test uses real PostgreSQL metadata and SELECT sampling plus the production DiscoveryService.
Datasource registration, audit and findings persistence are mocked; browser/API authentication
and durable findings storage are not covered. The temporary schema is removed after the scan.

### Findings requiring work

- MAC-address values lose a tie against the permissive IPv6 pattern and are labelled IP_ADDRESS.
- IFSC, GSTIN, UPI and several other Indian identifiers currently have name hints but no built-in
  value pattern participating in this scorer.
- Bare Indian phone numbers, six-digit PIN codes and Hindi names were not found in these variants.
- Some religion/ethnicity words overlap the name dictionary and are labelled person names.
- A fax and phone share a value format; first versus middle name cannot be reliably established
  from a name alone. These need semantic context rather than stronger uniqueness claims.
- DOB and health dates were deliberately not inferred from generic dates; ordinary-date controls
  also remained unclassified. Missing a semantic label here is not proof of a parser defect.

No production discovery rules were changed for this test. Test implementation:
`src/test/java/io/forgetdm/discovery/DiscoveryValueOnlyInventoryTest.java`.
Fixtures: `src/test/resources/discovery/value-only-fixtures.json`.
Re-run with SCENARA_DISCOVERY_TEST_PG_URL, SCENARA_DISCOVERY_TEST_PG_USER and
SCENARA_DISCOVERY_TEST_PG_PASSWORD set for a disposable test database user with CREATE SCHEMA
permission, then run Maven with `-Dtest=DiscoveryValueOnlyInventoryTest test`.
