-- Vor dem Deploy ausführen. ACHTUNG: ohne die neue Spalte in users schlägt jeder Request fehl.
ALTER TABLE users ADD COLUMN IF NOT EXISTS location_sharing boolean NOT NULL DEFAULT true;

CREATE TABLE IF NOT EXISTS user_blocks (
    blocker_id uuid        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    blocked_id uuid        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    created_at timestamptz NOT NULL,
    PRIMARY KEY (blocker_id, blocked_id)
);
CREATE INDEX IF NOT EXISTS idx_user_blocks_blocked ON user_blocks (blocked_id);
