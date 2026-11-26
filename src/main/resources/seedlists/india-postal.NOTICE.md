# Indian postal locality catalogue

Source: GeoNames postal code database, https://www.geonames.org/
Download: https://download.geonames.org/export/zip/IN.zip
Retrieved: 2026-11-26.
License: Creative Commons Attribution 4.0, https://creativecommons.org/licenses/by/4.0/
Source archive SHA-256: F737544E8DA97639C466168BA27C33E9CF9DA53253C80F6976875EFF65917776

Changes: retained locality, state name and six-digit PIN; dropped coordinates and
other administrative fields; filtered malformed/empty records; deduplicated and
sorted tuples. Result: 155,542 tuples. Transformation script:
`scripts/import-indian-addresses.ps1`.

This product includes GeoNames data, available under CC BY 4.0. No endorsement by
GeoNames or India Post is implied. Data is provided as-is, with no guarantee of
accuracy, timeliness or completeness. Locality names are not necessarily cities.
Fictional street/building combinations added by Scenara are not real delivery points.
Keep this notice with redistributed catalogue data and the packaged application.
