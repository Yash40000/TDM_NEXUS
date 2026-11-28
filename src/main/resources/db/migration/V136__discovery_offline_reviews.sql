ALTER TABLE classifications ADD COLUMN review_version BIGINT NOT NULL DEFAULT 0;
ALTER TABLE classifications ADD COLUMN review_note VARCHAR(2000);
ALTER TABLE classifications ADD COLUMN reviewed_by VARCHAR(255);
ALTER TABLE classifications ADD COLUMN reviewed_at TIMESTAMP;
