-- Requirement Studio keeps deterministic/local analysis as the default. These append-only
-- revision fields record the exact AI boundary and explicit hosted-egress consent without keys,
-- credentials, endpoints, prompts, or provider response bodies.
ALTER TABLE forge_ai_requirement_revisions
    ADD COLUMN ai_mode VARCHAR(24) NOT NULL DEFAULT 'DETERMINISTIC';
ALTER TABLE forge_ai_requirement_revisions
    ADD COLUMN hosted_egress_approved BOOLEAN NOT NULL DEFAULT FALSE;

UPDATE forge_ai_requirement_revisions
SET ai_mode = 'LOCAL'
WHERE provider_id IS NOT NULL;

ALTER TABLE forge_ai_requirement_revisions
    ADD CONSTRAINT ck_forge_ai_requirement_ai_mode
        CHECK (ai_mode IN ('DETERMINISTIC', 'LOCAL', 'HOSTED'));
ALTER TABLE forge_ai_requirement_revisions
    ADD CONSTRAINT ck_forge_ai_requirement_hosted_consent
        CHECK ((ai_mode = 'HOSTED' AND hosted_egress_approved = TRUE)
            OR (ai_mode <> 'HOSTED' AND hosted_egress_approved = FALSE));

ALTER TABLE forge_ai_requirement_revisions
    DROP CONSTRAINT ck_forge_ai_requirement_redaction;
ALTER TABLE forge_ai_requirement_revisions
    ADD CONSTRAINT ck_forge_ai_requirement_redaction
        CHECK (redaction_status IN ('NOT_REQUIRED', 'APPLIED', 'LOCAL_ONLY', 'BLOCKED',
                                    'HOSTED_EGRESS_APPROVED'));
