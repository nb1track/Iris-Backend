-- Vor dem Deploy ausführen. Jede Challenge nur einmal pro Spot; schlägt fehl, falls es schon doppelte gibt.
CREATE UNIQUE INDEX IF NOT EXISTS idx_custom_place_challenges_unique
    ON custom_place_challenges (custom_place_id, challenge_definition_id);
