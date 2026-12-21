CREATE TABLE reservation (
    id VARCHAR(100) PRIMARY KEY,
    sku VARCHAR(100) NOT NULL,
    quantity INTEGER NOT NULL,
    reserved BOOLEAN NOT NULL,
    remaining_quantity INTEGER
);
