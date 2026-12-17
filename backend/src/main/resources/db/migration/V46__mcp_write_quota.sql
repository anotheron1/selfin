CREATE TABLE mcp_write_usage (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id uuid NOT NULL DEFAULT current_owner() REFERENCES users (id),
    usage_day date NOT NULL,
    row_count integer NOT NULL CHECK (row_count BETWEEN 1 AND 300),
    updated_at timestamptz NOT NULL,
    UNIQUE (user_id, usage_day)
);

ALTER TABLE mcp_write_usage ENABLE ROW LEVEL SECURITY;
CREATE POLICY owner_rows ON mcp_write_usage USING (user_id = current_owner()) WITH CHECK (user_id = current_owner());
GRANT SELECT, INSERT, UPDATE, DELETE ON mcp_write_usage TO selfin_app;
