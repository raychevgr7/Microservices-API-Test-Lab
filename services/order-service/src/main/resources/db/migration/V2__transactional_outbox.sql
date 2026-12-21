CREATE TABLE outbox (
    order_id UUID PRIMARY KEY REFERENCES orders(id),
    payload TEXT NOT NULL,
    published_at TIMESTAMPTZ
);
CREATE INDEX idx_orders_pending ON orders(created_at) WHERE status = 'PENDING';
CREATE INDEX idx_outbox_unpublished ON outbox(order_id) WHERE published_at IS NULL;
