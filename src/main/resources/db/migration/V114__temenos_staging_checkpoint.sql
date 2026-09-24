-- A fully validated bounded result is encrypted before paginated staging starts.
-- This is not a resumable application-database cursor. No unmasked source rows are stored.
ALTER TABLE temenos_execution ADD COLUMN staging_cipher TEXT;
ALTER TABLE temenos_execution ADD COLUMN staging_iv VARCHAR(24);
