ALTER TABLE business_entity_members ADD COLUMN IF NOT EXISTS selection_criteria_json TEXT;
ALTER TABLE business_entity_members ADD COLUMN IF NOT EXISTS subset_where_clause TEXT;
ALTER TABLE business_entity_members ADD COLUMN IF NOT EXISTS traverse_parents BOOLEAN NOT NULL DEFAULT TRUE;
ALTER TABLE business_entity_members ADD COLUMN IF NOT EXISTS traverse_children BOOLEAN NOT NULL DEFAULT TRUE;
