ALTER TABLE chat_recipe_cards
    ADD COLUMN approved_version INT NULL,
    ADD COLUMN approved_spice VARCHAR(20) NULL;

CREATE TABLE recipe_cooking_feedback (
    message_id BIGINT NOT NULL PRIMARY KEY,
    card_id BIGINT NOT NULL,
    cooked_on DATE NULL,
    cooked_servings INT NULL,
    preferred BOOLEAN NOT NULL,
    ingredient VARCHAR(60) NOT NULL,
    amount DECIMAL(8,2) NOT NULL,
    unit VARCHAR(12) NOT NULL,
    INDEX idx_recipe_cooking_feedback_card (card_id, cooked_on),
    CONSTRAINT fk_recipe_cooking_feedback_message
        FOREIGN KEY (message_id) REFERENCES chat_messages(id) ON DELETE CASCADE,
    CONSTRAINT fk_recipe_cooking_feedback_card
        FOREIGN KEY (card_id) REFERENCES chat_recipe_cards(id) ON DELETE CASCADE
);
