ALTER TABLE outbox ADD COLUMN retry_count INTEGER NOT NULL DEFAULT 0;
ALTER TABLE outbox ADD COLUMN next_retry_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP;
CREATE INDEX idx_outbox_retry_due ON outbox (next_retry_at, order_id) WHERE published_at IS NULL;
