ALTER TABLE activity_logs
    ADD COLUMN chat_requests INT NOT NULL DEFAULT 0,
    ADD COLUMN chat_requests_partial BIT(1) NOT NULL DEFAULT 0;

-- 과거에는 하루 이용 여부만 남겼으므로 실제 횟수를 복원할 수 없다.
UPDATE activity_logs SET chat_requests_partial = 1 WHERE has_ai_interaction IS NOT FALSE;
