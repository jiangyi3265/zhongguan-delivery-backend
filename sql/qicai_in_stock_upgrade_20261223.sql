-- Existing orders retain their original delivery workflow. Apply before switching servers.
SET @pickup_ddl = IF(EXISTS(SELECT 1 FROM information_schema.columns
  WHERE table_schema=DATABASE() AND table_name='qc_order' AND column_name='fulfillment_mode'),
  'SELECT 1', 'ALTER TABLE qc_order ADD COLUMN fulfillment_mode VARCHAR(16) NOT NULL DEFAULT ''DELIVERY'',
  ADD COLUMN pickup_verified_at DATETIME NULL,
  ADD INDEX idx_qc_stock_receipts (fulfillment_mode,deleted,status,payment_status,id)');
PREPARE pickup_stmt FROM @pickup_ddl;
EXECUTE pickup_stmt;
DEALLOCATE PREPARE pickup_stmt;
INSERT IGNORE INTO qc_schema_version(version) VALUES ('in-stock-20261223');
