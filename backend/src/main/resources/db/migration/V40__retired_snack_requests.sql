-- 삭제한 간식 이름이나 날짜를 복제하지 않고 동일 날짜의 이전 요청만 구분한다.
CREATE TABLE retired_snack_requests (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    request_digest VARCHAR(64) NOT NULL,
    UNIQUE KEY uq_retired_snack_request (user_id, request_digest),
    FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
