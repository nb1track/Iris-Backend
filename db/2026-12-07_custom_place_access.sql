-- Vor dem Deploy einmal auf der Datenbank ausführen (Hibernate legt in Produktion keine Tabellen an).
CREATE TABLE IF NOT EXISTS custom_place_access (
    custom_place_id uuid        NOT NULL REFERENCES custom_places (id) ON DELETE CASCADE,
    user_id         uuid        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    status          varchar(16) NOT NULL,
    attempts        integer     NOT NULL,
    attempts_since  timestamptz NOT NULL,
    created_at      timestamptz NOT NULL,
    PRIMARY KEY (custom_place_id, user_id)
);
