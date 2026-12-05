CREATE TABLE entry_drafts (
    id uuid PRIMARY KEY,
    user_id uuid NOT NULL DEFAULT current_owner() REFERENCES users (id),
    attempt uuid NOT NULL,
    request_hash text NOT NULL,
    canonical_id uuid,
    created_at timestamptz NOT NULL,
    expires_at timestamptz NOT NULL,
    status text NOT NULL,
    snapshot jsonb,
    receipt jsonb,
    undo_receipts jsonb,
    refs uuid[] NOT NULL DEFAULT '{}',
    UNIQUE (user_id, id),
    UNIQUE (user_id, attempt),
    FOREIGN KEY (user_id, canonical_id) REFERENCES entry_drafts (user_id, id) ON DELETE CASCADE
);

ALTER TABLE entry_drafts ENABLE ROW LEVEL SECURITY;
CREATE POLICY owner_rows ON entry_drafts USING (user_id = current_owner()) WITH CHECK (user_id = current_owner());
GRANT SELECT, INSERT, UPDATE, DELETE ON entry_drafts TO selfin_app;

CREATE INDEX entry_drafts_expiry ON entry_drafts (expires_at)
    WHERE canonical_id IS NULL AND status <> 'expired';

-- Retain opaque IDs and hashes so late attempts cannot create new entries.
CREATE FUNCTION expire_entry_drafts() RETURNS void LANGUAGE sql SECURITY DEFINER
SET search_path = pg_catalog, public
AS $$
    UPDATE public.entry_drafts
    SET status = 'expired', snapshot = NULL, receipt = NULL, undo_receipts = NULL
    WHERE canonical_id IS NULL AND status <> 'expired' AND expires_at <= clock_timestamp();
$$;

REVOKE ALL ON FUNCTION expire_entry_drafts() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION expire_entry_drafts() TO selfin_app;
