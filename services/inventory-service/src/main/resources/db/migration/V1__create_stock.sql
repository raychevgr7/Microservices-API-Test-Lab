CREATE TABLE stock (
    sku VARCHAR(100) PRIMARY KEY,
    available_quantity INTEGER NOT NULL CHECK (available_quantity >= 0)
);

INSERT INTO stock (sku, available_quantity) VALUES ('DEMO-SKU', 5);
