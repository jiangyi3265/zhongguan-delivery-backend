-- Optional admin grouping override. Existing warehouse names, snapshots and coordinates stay intact.
SET @district_ddl = IF(EXISTS(SELECT 1 FROM information_schema.columns
  WHERE table_schema=DATABASE() AND table_name='qc_forward_warehouse' AND column_name='district'),
  'SELECT 1', 'ALTER TABLE qc_forward_warehouse ADD COLUMN district VARCHAR(40) NULL');
PREPARE district_stmt FROM @district_ddl;
EXECUTE district_stmt;
DEALLOCATE PREPARE district_stmt;
INSERT IGNORE INTO qc_schema_version(version) VALUES('admin-groups-20261215');
