-- Keep completed extraction evidence intact while permitting approved generation cases.
ALTER TABLE forge_ai_requirement_fulfillments
    DROP CONSTRAINT ck_requirement_fulfillment_operation;

ALTER TABLE forge_ai_requirement_fulfillments
    ADD CONSTRAINT ck_requirement_fulfillment_operation
    CHECK (operation_type IN ('SUBSET_MASK', 'SYNTHETIC'));
