SET @product_sort_ddl = IF(
  EXISTS (SELECT 1 FROM information_schema.columns
          WHERE table_schema=DATABASE() AND table_name='qc_product' AND column_name='sort_order'),
  'SELECT 1',
  'ALTER TABLE qc_product ADD COLUMN sort_order SMALLINT UNSIGNED NOT NULL DEFAULT 9999'
);
PREPARE product_sort_stmt FROM @product_sort_ddl;
EXECUTE product_sort_stmt;
DEALLOCATE PREPARE product_sort_stmt;

INSERT IGNORE INTO qc_schema_version(version) VALUES('product-sort-20261202');
