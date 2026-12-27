ALTER TABLE recipe_cooking_feedback
    ADD COLUMN reply_message_id BIGINT NULL,
    ADD UNIQUE KEY uq_recipe_cooking_feedback_reply (reply_message_id),
    ADD CONSTRAINT fk_recipe_cooking_feedback_reply
        FOREIGN KEY (reply_message_id) REFERENCES chat_messages(id) ON DELETE CASCADE;
