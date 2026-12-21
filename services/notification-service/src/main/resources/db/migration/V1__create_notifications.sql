CREATE TABLE notification (
    id UUID PRIMARY KEY,
    order_id UUID NOT NULL,
    customer_id VARCHAR(100) NOT NULL,
    type VARCHAR(50) NOT NULL,
    message TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL
);

CREATE INDEX idx_notification_customer_id ON notification (customer_id);
CREATE INDEX idx_notification_order_id ON notification (order_id);
