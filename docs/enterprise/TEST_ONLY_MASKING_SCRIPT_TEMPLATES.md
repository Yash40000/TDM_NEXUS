# Test-only PAN and Indian phone tokens

Open **Masking → Scripts → Templates**, select a template, test it with a fictional input,
then save it as a job-ready script. Select `SCRIPT` and its saved name in the masking rule.
The optional script argument is the starting offset; blank means `0`.

| Template | Output | Capacity |
| --- | --- | --- |
| `pan-invalid-test-token` | Exactly five uppercase letters followed by five digits, e.g. `AAAAA07919` | 1,188,137,600,000 |
| `phone-in-test-token` | `T` followed by nine digits, e.g. `T000007919` | 1,000,000,000 |

PAN output deliberately ends in a digit rather than the letter required by the
[official PAN format](https://traces61contents.tdscpc.gov.in/en/faq-general-pan.html).
These are negative-test identifiers, not valid PANs. The phone output is a text token,
not a reserved Indian telephone range or a verified unassigned number. Retain `T`;
do not strip it, add a country code, or submit these values to calling/SMS services.
Both require text columns and will intentionally fail normal format validation.

Uniqueness is conditional on distinct, positive, one-based row indexes plus a non-overlapping
offset range. For 1,000 rows use offset `0`, then `1000` for the next 1,000 rows.
The scripts fail when the range is exhausted rather than wrap. They do not allocate
ranges, inspect the target, or coordinate workers. Check that the execution path uses
global row indexes; partition-local, per-file, or per-table resets can repeat outputs.
Do not use this as an automatic cross-job uniqueness guarantee.

NULL and empty values remain unchanged. Nonempty source values are replaced in full.
Output depends on row index and offset, not on the source identifier: duplicate source
values can get different tokens, so these templates are not suitable for join-key masking.
Use the same row index and offset to reproduce a preview. Changing the preview seed
does not change these sequence-based tokens.
