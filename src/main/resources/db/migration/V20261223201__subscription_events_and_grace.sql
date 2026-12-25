-- 결제 유예 끝(BILLING_ISSUE)과 처리한 RevenueCat 웹훅(재전송·순서 뒤바뀜 막기). 추가만 한다.
ALTER TABLE subscriptions ADD COLUMN grace_expires_at DATETIME(6) NULL;

CREATE TABLE IF NOT EXISTS revenuecat_events (
    id BIGINT NOT NULL AUTO_INCREMENT,
    event_id VARCHAR(100) NOT NULL,
    user_id BIGINT NOT NULL,
    type VARCHAR(40) NOT NULL,
    purchase_key VARCHAR(255) NULL,
    event_at_ms BIGINT NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_revenuecat_events UNIQUE (event_id, user_id)
);
CREATE INDEX idx_revenuecat_events_user ON revenuecat_events (user_id, type, event_at_ms);
