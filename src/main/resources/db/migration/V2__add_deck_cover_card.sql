-- V2: Store the user-selected front/cover card for each deck box
ALTER TABLE deck
    ADD COLUMN IF NOT EXISTS cover_card_id VARCHAR(64);
