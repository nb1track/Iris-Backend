-- Vor dem Deploy ausführen.
ALTER TABLE users ALTER COLUMN email DROP NOT NULL;

CREATE INDEX IF NOT EXISTS idx_users_last_location ON users USING gist (last_location);

-- "Anna" und "anna" gelten als gleich. Schlägt fehl, falls es solche Paare schon gibt.
CREATE UNIQUE INDEX IF NOT EXISTS idx_users_username_lower ON users (LOWER(username));
