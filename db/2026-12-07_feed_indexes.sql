-- Macht den Feed und die Umkreissuche schnell. Gefahrlos mehrfach ausführbar.
CREATE INDEX IF NOT EXISTS idx_google_places_location ON google_places USING gist (location);
CREATE INDEX IF NOT EXISTS idx_custom_places_location ON custom_places USING gist (location);
CREATE INDEX IF NOT EXISTS idx_photos_google_place ON photos (google_place_id);
CREATE INDEX IF NOT EXISTS idx_photos_custom_place ON photos (custom_place_id);
