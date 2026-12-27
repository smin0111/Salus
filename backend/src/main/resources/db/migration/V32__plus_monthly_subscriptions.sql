CREATE TABLE plus_subscriptions (
    user_id BIGINT PRIMARY KEY,
    issue_id VARCHAR(64) NOT NULL,
    state VARCHAR(20) NOT NULL,
    encrypted_key TEXT,
    joined_at DATETIME,
    next_charge_at DATETIME,
    retry_at DATETIME,
    current_order VARCHAR(64),
    stop_requested BOOLEAN NOT NULL DEFAULT FALSE,
    INDEX idx_plus_subscription_work (state, retry_at),
    FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
);
