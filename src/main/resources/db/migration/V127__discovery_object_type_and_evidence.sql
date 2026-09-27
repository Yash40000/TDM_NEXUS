-- PII discovery: findings on views/materialized views/synonyms are kept for review but never compiled
-- into masking rules, and each finding records why the scanner flagged it.
ALTER TABLE classifications ADD COLUMN object_type VARCHAR(30) DEFAULT 'TABLE' NOT NULL;
ALTER TABLE classifications ADD COLUMN evidence VARCHAR(2000);
