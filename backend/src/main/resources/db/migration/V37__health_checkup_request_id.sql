ALTER TABLE health_checkups
    ADD COLUMN client_request_id VARCHAR(36) NULL,
    ADD CONSTRAINT uq_health_checkups_user_request UNIQUE (user_id, client_request_id);
