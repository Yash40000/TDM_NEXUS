CREATE TABLE temenos_xml_workspace (
    id VARCHAR(36) PRIMARY KEY,
    owner_user_id BIGINT NOT NULL,
    name VARCHAR(120) NOT NULL,
    definition_json TEXT NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE INDEX ix_temenos_workspace_owner ON temenos_xml_workspace(owner_user_id,created_at);
