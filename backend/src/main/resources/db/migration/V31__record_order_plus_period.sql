ALTER TABLE payment_orders ADD COLUMN plus_starts_at DATETIME NULL;

-- 현재 만료일과 결제 시각으로 부여 구간을 확인할 수 있는 기존 주문만 복원합니다.
UPDATE payment_orders o
JOIN users u ON u.id = o.user_id
SET o.plus_starts_at = o.paid_at
WHERE o.status = 'PAID'
  AND u.plus_expires_at = TIMESTAMPADD(DAY, o.plus_days, o.paid_at);
