-- Retain withdrawn tasks and their audit/proofs; only one visible task per order.
SET @ddl=IF(EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='qc_delivery_task' AND column_name='deleted'),'SELECT 1','ALTER TABLE qc_delivery_task ADD COLUMN deleted TINYINT NOT NULL DEFAULT 0, ADD COLUMN active_order_id BIGINT GENERATED ALWAYS AS (CASE WHEN deleted=0 THEN order_id ELSE NULL END) STORED, ADD INDEX idx_qc_delivery_order_history(order_id), ADD UNIQUE INDEX uk_qc_delivery_active_order(active_order_id)');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl=IF(EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='qc_delivery_task' AND index_name='uk_qc_delivery_order'),'ALTER TABLE qc_delivery_task DROP INDEX uk_qc_delivery_order','SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
INSERT IGNORE INTO qc_schema_version(version) VALUES('dispatch-20261110');
