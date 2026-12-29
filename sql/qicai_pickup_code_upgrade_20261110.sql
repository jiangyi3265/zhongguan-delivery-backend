-- Additive and repeatable. Run after qicai_fulfillment_upgrade_20261110.sql.
CREATE TABLE IF NOT EXISTS qc_order_pickup_code (
 order_id BIGINT NOT NULL PRIMARY KEY,
 code VARCHAR(12) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 UNIQUE KEY uk_qc_order_pickup_code(code),
 CONSTRAINT fk_qc_pickup_order FOREIGN KEY(order_id) REFERENCES qc_order(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
INSERT IGNORE INTO qc_schema_version(version) VALUES('pickup-code-20261110');
