CREATE TABLE be_parameter_fields (
 entity_id BIGINT NOT NULL REFERENCES business_entities(id) ON DELETE CASCADE,
 member_id BIGINT NOT NULL REFERENCES business_entity_members(id) ON DELETE CASCADE,
 column_name VARCHAR(200) NOT NULL,
 label VARCHAR(200) NOT NULL,
 approved_by VARCHAR(200) NOT NULL,
 PRIMARY KEY(entity_id,member_id,column_name)
);
CREATE TABLE be_parameter_values (
 entity_id BIGINT NOT NULL,
 instance_id BIGINT NOT NULL REFERENCES be_entity_instances(id) ON DELETE CASCADE,
 version_no INTEGER NOT NULL,
 member_id BIGINT NOT NULL,
 row_no INTEGER NOT NULL,
 column_name VARCHAR(200) NOT NULL,
 value_text VARCHAR(200) NOT NULL,
 indexed_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
 PRIMARY KEY(instance_id,member_id,row_no,column_name),
 FOREIGN KEY(entity_id,member_id,column_name) REFERENCES be_parameter_fields(entity_id,member_id,column_name) ON DELETE CASCADE
);
CREATE INDEX ix_be_parameter_lookup ON be_parameter_values(entity_id,member_id,column_name,value_text);
