-- Additive and repeatable. No partner is provisioned automatically.
CREATE TABLE IF NOT EXISTS qc_warehouse_partner (
  warehouse_id BIGINT PRIMARY KEY,
  username VARCHAR(32) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL UNIQUE,
  password_hash VARCHAR(100) NOT NULL,
  enabled TINYINT NOT NULL DEFAULT 0,
  version INT NOT NULL DEFAULT 0,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  CONSTRAINT fk_qc_partner_warehouse FOREIGN KEY (warehouse_id) REFERENCES qc_forward_warehouse(id),
  CONSTRAINT ck_qc_partner_enabled CHECK (enabled IN (0,1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- The first explicit rate applies to previously unpriced deliveries of this product and unit.
CREATE TABLE IF NOT EXISTS qc_product_commission (
  product_id BIGINT NOT NULL,
  unit VARCHAR(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
  warehouse_rate DECIMAL(12,2) NOT NULL,
  courier_rate DECIMAL(12,2) NOT NULL,
  first_warehouse_rate DECIMAL(12,2) NOT NULL,
  first_courier_rate DECIMAL(12,2) NOT NULL,
  PRIMARY KEY (product_id,unit),
  CONSTRAINT fk_qc_rate_product FOREIGN KEY (product_id) REFERENCES qc_product(id),
  CONSTRAINT ck_qc_rate_values CHECK (LEAST(warehouse_rate,courier_rate,first_warehouse_rate,first_courier_rate)>=0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Exactly one financial snapshot per item. Survives delivery evidence cleanup.
CREATE TABLE IF NOT EXISTS qc_item_commission (
  item_id BIGINT PRIMARY KEY,
  warehouse_rate DECIMAL(12,2) NOT NULL,
  courier_rate DECIMAL(12,2) NOT NULL,
  CONSTRAINT fk_qc_commission_item FOREIGN KEY (item_id) REFERENCES qc_order_item(id),
  CONSTRAINT ck_qc_item_commission CHECK (warehouse_rate>=0 AND courier_rate>=0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
INSERT IGNORE INTO qc_schema_version(version) VALUES('commission-20261215');
