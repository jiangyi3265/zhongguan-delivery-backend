-- Run after qicai_sales_names_upgrade_20261102.sql, before deploying the new backend.
CREATE TABLE IF NOT EXISTS qc_delivery_retention (
 delivery_id BIGINT NOT NULL PRIMARY KEY,
 delivered_at DATETIME NOT NULL,
 purged_at DATETIME NULL,
 KEY idx_qc_delivery_retention_due(purged_at,delivered_at),
 CONSTRAINT fk_qc_retention_delivery FOREIGN KEY(delivery_id) REFERENCES qc_delivery_task(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
-- Keep bounded hourly cleanup from scanning all upload/attachment rows.
SET @qc_retention_ddl = IF((SELECT COUNT(*) FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='qc_upload' AND index_name='idx_qc_upload_created')=0,
 'ALTER TABLE qc_upload ADD INDEX idx_qc_upload_created(created_at)', 'SELECT 1');
PREPARE qc_retention_stmt FROM @qc_retention_ddl;
EXECUTE qc_retention_stmt;
DEALLOCATE PREPARE qc_retention_stmt;
SET @qc_retention_ddl = IF((SELECT COUNT(*) FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='qc_delivery_attachment' AND index_name='idx_qc_attachment_file')=0,
 'ALTER TABLE qc_delivery_attachment ADD INDEX idx_qc_attachment_file(file_name)', 'SELECT 1');
PREPARE qc_retention_stmt FROM @qc_retention_ddl;
EXECUTE qc_retention_stmt;
DEALLOCATE PREPARE qc_retention_stmt;
CREATE TABLE IF NOT EXISTS qc_proof_purge_queue (
 file_name VARCHAR(500) COLLATE utf8mb4_bin NOT NULL PRIMARY KEY,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
INSERT IGNORE INTO qc_delivery_retention(delivery_id,delivered_at)
 SELECT d.id,COALESCE(MAX(e.created_at),d.updated_at)
 FROM qc_delivery_task d LEFT JOIN qc_delivery_event e ON e.delivery_id=d.id AND e.status='DELIVERED'
 WHERE d.status='DELIVERED' GROUP BY d.id,d.updated_at;
INSERT IGNORE INTO qc_schema_version(version) VALUES('fulfillment-20261110');
