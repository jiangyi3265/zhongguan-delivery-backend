-- Local acceptance data. The runner creates this database from scratch.
SET @buyer=(SELECT id FROM qc_customer WHERE phone='13810101110');
SET @driver=(SELECT id FROM qc_courier WHERE phone='13810105555');
INSERT INTO qc_forward_warehouse(name,address,latitude,longitude,status)
  VALUES('批量验收仓','测试地址',31,119,'ACTIVE');
SET @wh=LAST_INSERT_ID();
SET SESSION cte_max_recursion_depth=2200;
INSERT INTO qc_order(order_no,customer_id,audience,status,payment_status,subtotal_amount,discount_amount,payable_amount,contact_name,contact_phone,delivery_address,idempotency_key)
  WITH RECURSIVE seq(n) AS (SELECT 1 UNION ALL SELECT n+1 FROM seq WHERE n<2001)
  SELECT CONCAT('BULK-',n),@buyer,'consumer','COMPLETED','PAID',IF(n%2=0,3,1),0,IF(n%2=0,3,1),
         CONCAT('客户',n),'13800138000','测试地址',CONCAT('load-',n) FROM seq;
INSERT INTO qc_order_warehouse(order_id,warehouse_id,name,address,latitude,longitude,opening_hours,warehouse_version)
  SELECT id,@wh,'批量验收仓','测试地址',31,119,'',0 FROM qc_order WHERE order_no LIKE 'BULK-%';
INSERT INTO qc_order_item(order_id,product_id,sku,product_name,unit,unit_price,quantity,line_amount)
  SELECT id,1,'JG-DY-5LX4','验收商品一','箱',1,1,1 FROM qc_order WHERE order_no LIKE 'BULK-%';
INSERT INTO qc_order_item(order_id,product_id,sku,product_name,unit,unit_price,quantity,line_amount)
  SELECT id,2,'MG-A4-80G','验收商品二','箱',1,2,2 FROM qc_order WHERE order_no LIKE 'BULK-%' AND payable_amount=3;
INSERT INTO qc_delivery_task(task_no,order_id,courier_id,status,deleted)
  SELECT CONCAT('T-',order_no),id,@driver,'DELIVERED',IF(id%3=0,1,0) FROM qc_order WHERE order_no LIKE 'BULK-%';
-- Last 2,000 seconds of Feb 29th in Beijing and the first second of March.
INSERT INTO qc_delivery_retention(delivery_id,delivered_at,purged_at)
  SELECT d.id,FROM_UNIXTIME(TIMESTAMPDIFF(SECOND,'1970-01-01','2024-02-29 16:00:00')
            + CAST(SUBSTRING(o.order_no,6) AS SIGNED)-2001),NOW()
  FROM qc_delivery_task d JOIN qc_order o ON o.id=d.order_id WHERE d.task_no LIKE 'T-BULK-%';
