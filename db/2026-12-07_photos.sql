-- Vor dem Deploy ausführen. ACHTUNG: ohne die neue Spalte in photos schlagen alle Foto-Requests fehl.
ALTER TABLE photos ADD COLUMN IF NOT EXISTS recipients_only boolean NOT NULL DEFAULT false;

CREATE TABLE IF NOT EXISTS photo_recipients (
    photo_id uuid NOT NULL REFERENCES photos (id) ON DELETE CASCADE,
    user_id  uuid NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    PRIMARY KEY (photo_id, user_id)
);

CREATE TABLE IF NOT EXISTS photo_like_notifications (
    photo_id uuid NOT NULL REFERENCES photos (id) ON DELETE CASCADE,
    user_id  uuid NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    PRIMARY KEY (photo_id, user_id)
);
