ALTER TABLE health_checkups ADD COLUMN version BIGINT NOT NULL DEFAULT 0;

-- 삭제된 검진 수치 없이 재전송 차단에 필요한 요청 번호만 유지한다.
CREATE TABLE retired_checkup_requests (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    request_id VARCHAR(36) NOT NULL,
    UNIQUE KEY uq_retired_checkup_request (user_id, request_id),
    FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE checkup_weight_goals (
    user_id BIGINT PRIMARY KEY,
    weight DOUBLE NOT NULL,
    FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
