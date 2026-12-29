-- Independent consumer membership pricing. Missing overrides use the current
-- consumer retail price, preserving all existing prices and historical orders.
CREATE TABLE IF NOT EXISTS qc_product_member_price (
  product_id BIGINT NOT NULL PRIMARY KEY,
  member_price DECIMAL(12,2) NOT NULL,
  CONSTRAINT ck_qc_member_price CHECK (member_price > 0),
  CONSTRAINT fk_qc_member_price_product FOREIGN KEY (product_id) REFERENCES qc_product(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

INSERT IGNORE INTO qc_schema_version(version) VALUES('member-price-20261121');
