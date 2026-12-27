ALTER TABLE meal_logs
    ADD COLUMN version BIGINT NOT NULL DEFAULT 0,
    ADD COLUMN breakfast_servings DECIMAL(5,2) NULL,
    ADD COLUMN lunch_servings DECIMAL(5,2) NULL,
    ADD COLUMN dinner_servings DECIMAL(5,2) NULL;
