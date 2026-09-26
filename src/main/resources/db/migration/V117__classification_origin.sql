-- Who created a classification: the scanner (SCAN) or a reviewer marking a column by hand (MANUAL).
-- Marking a MANUAL classification "not PII" undoes the mark (the row is removed and audited);
-- a SCAN finding marked "not PII" stays REJECTED so rescans do not suggest it again.
ALTER TABLE classifications ADD COLUMN origin VARCHAR(16) DEFAULT 'SCAN' NOT NULL;

-- Manual marks without a chosen PII type were always stored as MANUAL_PII. Manual marks that chose a
-- specific type cannot be told apart from scanner findings and keep the SCAN behaviour.
UPDATE classifications SET origin = 'MANUAL' WHERE pii_type = 'MANUAL_PII';
