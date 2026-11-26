# Paired Hindi postal demo geography v1

Three explicitly bounded postal-locality fixtures, checked 2026-11-26. These are
not an all-India Hindi postal master and do not certify premise deliverability.
Hindi labels are curated display spellings, not an automated translation service.

Geographic references:
- New Delhi GPO 110001: https://www.indiapost.gov.in/Financial/DOP_PDFFiles/PostOfficesOnline.pdf
- Lucknow GPO 226001: https://www.indiapost.gov.in/VAS/DOP_PDFFiles/FunctionalPOs.pdf
- Jaipur GPO 302001: https://ippbonline.bank.in/en/web/ippb/circle-offices

Schema: English locality, English state, PIN, Hindi locality, Hindi state (UTF-8 TSV).
Use SCRIPT=HI or SCRIPT=LATIN_PAIRED with the same shared key/group/seed to select
the same locality and premises in both scripts. SCRIPT=LATIN uses the separate
broad GeoNames catalogue and does not promise identical bilingual selections.
Expanding this list changes deterministic selections; version and review catalogue
updates before reusing a seed with previously delivered data.
