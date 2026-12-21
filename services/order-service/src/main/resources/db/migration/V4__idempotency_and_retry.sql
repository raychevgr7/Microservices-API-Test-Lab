ALTER TABLE orders ADD COLUMN idempotency_key VARCHAR(128);
ALTER TABLE orders ADD CONSTRAINT uq_orders_customer_idempotency UNIQUE (customer_id, idempotency_key);
ALTER TABLE orders ADD COLUMN retry_count INTEGER NOT NULL DEFAULT 0;
ALTER TABLE orders ADD COLUMN next_retry_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP;
CREATE INDEX idx_orders_retry_due ON orders (next_retry_at, created_at) WHERE status = 'PENDING';
