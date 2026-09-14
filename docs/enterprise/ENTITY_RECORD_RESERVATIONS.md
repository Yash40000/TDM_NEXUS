# Entity record reservation scope

Entity Architecture calls `/api/business-entities/{id}/reservations`. Active reservations exclude overlapping root and captured member keys, including requests by the same user. Released or expired reservations no longer exclude keys.

Reservation creation locks the entity metadata row and all participating datasource registry rows in sorted order, in the same database transaction as checking conflicts and saving keys. This serializes overlapping requests across backend instances. Member conflicts are checked across business entities using the same registered datasource, schema and table. A missing schema is treated conservatively when checking a named schema. Different key definitions on an already-reserved table require reconciliation/release instead of silently changing record identity.

Duplicate, incomplete and extra key fields are rejected. Key column case/order and equivalent numeric representations cannot evade conflict checks. Unreadable active evidence and member query failures stop creation; the service does not save a partial reservation. Conflict errors do not expose another user's reserved values.

## Limits that remain explicit

- The current lifecycle button requests one root key and independently sampled source-member keys. It does **not** reserve every record in a provisioned target release or prove relational closure. That requires an exact delivered-record manifest.
- These are Forge metadata reservations, not long-held locks on external database rows. Applications outside Forge can still modify the source.
- Exclusion covers this business-entity reservation API. The separate legacy table-reservation subsystem does not share these claims.
- Two datasource registrations pointing to the same physical database are not yet unified into a single physical identity. Use the same registered datasource for shared reservation scope.
- Existing reservations are retained. This change does not release or rewrite historical claims.

Focused tests use real H2 metadata transactions with the repository's lock SQL, including two concurrent service instances, overlapping entities/member rows, release, expiry, malformed keys, and rollback on unreadable members. They do not modify the user's source/target tables.
