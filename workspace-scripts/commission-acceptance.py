"""Verify the commission migration, delivered tasks and warehouse partner reports on disposable services."""
import sys
from acceptance import Acceptance, ROOT, executable

qa = Acceptance(ROOT / 'tmp' / (sys.argv[1] if len(sys.argv)>1 else 'commission-qa'))
try:
    qa.start()
    qa.sql('commission-repeat', (ROOT/'RuoYi-Vue/sql/qicai_commission_upgrade_20261215.sql').read_text(encoding='utf8'), 'qicai_acceptance')
    qa.sql('commission-fixtures', """
        INSERT INTO qc_customer(audience,phone,password_hash,contact_name,address,status)
          SELECT 'consumer','13810101110',password,'提货客户','测试地址','ACTIVE' FROM sys_user WHERE user_id=1;
        INSERT INTO qc_customer(audience,phone,password_hash,company_name,contact_name,address,status)
          SELECT 'business','13810101111',password,'企业客户','企业客户','测试地址','ACTIVE' FROM sys_user WHERE user_id=1;
        INSERT INTO qc_product_commission(product_id,unit,warehouse_rate,courier_rate,first_warehouse_rate,first_courier_rate)
          VALUES(1,'箱',2.35,1.15,2.35,1.15);
    """, 'qicai_acceptance')
    qa.run('fulfillment', [executable('node'), 'scripts/fulfillment-api-browser.cjs'])
    qa.sql('commission-history', """
        SET @buyer=(SELECT id FROM qc_customer WHERE phone='13810101110');
        SET @driver=(SELECT id FROM qc_courier WHERE phone='13810105555');
        SET @warehouse=(SELECT id FROM qc_forward_warehouse WHERE name='配送验收前置仓');
        INSERT INTO qc_forward_warehouse(name,address,latitude,longitude,status) VALUES('西区验收仓','西区仓地址',31,119,'ACTIVE');
        SET @other=LAST_INSERT_ID();
        INSERT INTO qc_order(order_no,customer_id,audience,status,payment_status,subtotal_amount,discount_amount,payable_amount,contact_name,contact_phone,delivery_address,idempotency_key,deleted)
        SELECT CONCAT('SHARE-',n),@buyer,IF(n=4,'business','consumer'),IF(n=2,'CANCELLED','COMPLETED'),IF(n=3,'REFUNDED','PAID'),
               100,0,100,CONCAT('测试客户',n),'13800138000','测试收货地址',CONCAT('test-key-',n),IF(n=5,1,0)
          FROM (SELECT 1 n UNION SELECT 2 UNION SELECT 3 UNION SELECT 4 UNION SELECT 5 UNION SELECT 6 UNION SELECT 7 UNION SELECT 8) test;
        INSERT INTO qc_order_warehouse(order_id,warehouse_id,name,address,latitude,longitude,opening_hours,warehouse_version)
          SELECT id,IF(order_no='SHARE-6',@other,@warehouse),'测试仓','测试收货地址',31,119,'',0 FROM qc_order WHERE order_no LIKE 'SHARE-%';
        INSERT INTO qc_order_item(order_id,product_id,sku,product_name,unit,unit_price,quantity,line_amount)
          SELECT id,1,'JG-DY-5LX4','大豆油',IF(order_no='SHARE-7','瓶','箱'),10,3,30 FROM qc_order WHERE order_no LIKE 'SHARE-%';
        INSERT INTO qc_order_item(order_id,product_id,sku,product_name,unit,unit_price,quantity,line_amount)
          SELECT id,2,'MG-A4-80G','复印纸','箱',10,2,20 FROM qc_order WHERE order_no='SHARE-1';
        INSERT INTO qc_delivery_task(task_no,order_id,courier_id,status,deleted)
          SELECT CONCAT('T-',order_no),id,@driver,'DELIVERED',IF(order_no='SHARE-8',1,0) FROM qc_order WHERE order_no LIKE 'SHARE-%';
        INSERT INTO qc_delivery_retention(delivery_id,delivered_at,purged_at)
          SELECT id,FROM_UNIXTIME(1767196800
            + IF(task_no='T-SHARE-8',86400,IF(task_no='T-SHARE-1',86399,0))),NOW()
          FROM qc_delivery_task WHERE task_no LIKE 'T-SHARE-%';
    """, 'qicai_acceptance')
    qa.run('commission', [executable('node'), 'scripts/commission-api-browser.cjs'])
    # Model payment reconciliation only in this disposable database. No payment API is called.
    for state in ('REFUND_REVIEW', 'REFUNDING', 'REFUNDED', 'PAID'):
        qa.sql('reconcile-' + state, "UPDATE qc_order SET payment_status='" + state
               + "' WHERE order_no='SHARE-1';", 'qicai_acceptance')
        qa.run('check-' + state, [executable('node'), 'scripts/commission-api-browser.cjs', '--reconcile', state])
    # The last 21 seconds in January, then midnight and the next second in Beijing.
    qa.sql('commission-boundaries', """
        SET @buyer=(SELECT id FROM qc_customer WHERE phone='13810101110');
        SET @driver=(SELECT id FROM qc_courier WHERE phone='13810105555');
        INSERT INTO qc_forward_warehouse(name,address,latitude,longitude,status) VALUES('跨月验收仓','验收地址',31,119,'ACTIVE');
        SET @warehouse=LAST_INSERT_ID();
        INSERT INTO qc_order(order_no,customer_id,audience,status,payment_status,subtotal_amount,discount_amount,payable_amount,contact_name,contact_phone,delivery_address,idempotency_key)
          WITH RECURSIVE seq(n) AS (SELECT 1 UNION ALL SELECT n+1 FROM seq WHERE n<23)
          SELECT CONCAT('EDGE-',n),@buyer,'consumer','COMPLETED','PAID',n,0,n,CONCAT('跨月客户',n),'13800138000','模拟地址',CONCAT('boundary-',n) FROM seq;
        INSERT INTO qc_order_warehouse(order_id,warehouse_id,name,address,latitude,longitude,opening_hours,warehouse_version)
          SELECT id,@warehouse,'跨月验收仓','验收地址',31,119,'',0 FROM qc_order WHERE order_no LIKE 'EDGE-%';
        INSERT INTO qc_order_item(order_id,product_id,sku,product_name,unit,unit_price,quantity,line_amount)
          SELECT id,3,'QC-CLEAN-10','测试商品','桶',1,payable_amount,payable_amount FROM qc_order WHERE order_no LIKE 'EDGE-%';
        INSERT INTO qc_delivery_task(task_no,order_id,courier_id,status)
          SELECT CONCAT('T-',order_no),id,@driver,'DELIVERED' FROM qc_order WHERE order_no LIKE 'EDGE-%';
        INSERT INTO qc_delivery_retention(delivery_id,delivered_at,purged_at)
          SELECT d.id,FROM_UNIXTIME(1769875200+o.payable_amount-22),NOW()
          FROM qc_delivery_task d JOIN qc_order o ON o.id=d.order_id WHERE d.task_no LIKE 'T-EDGE-%';
        -- Abnormal historical imports with two delivered tasks for the same order.
        -- Older attempt was archived under a different driver. One final task is archived too.
        UPDATE qc_delivery_task SET deleted=1 WHERE task_no='T-EDGE-23';
        SET @otherDriver=(SELECT id FROM qc_courier WHERE phone='13810104444');
        INSERT INTO qc_delivery_task(task_no,order_id,courier_id,status,deleted)
          SELECT CONCAT('OLD-',order_no),id,@otherDriver,'DELIVERED',1
          FROM qc_order WHERE order_no IN ('EDGE-22','EDGE-23');
        INSERT INTO qc_delivery_retention(delivery_id,delivered_at,purged_at)
          SELECT id,FROM_UNIXTIME(1769875100),NOW() FROM qc_delivery_task WHERE task_no LIKE 'OLD-EDGE-%';
    """, 'qicai_acceptance')
    qa.run('commission-boundary', [executable('node'), 'scripts/commission-api-browser.cjs', '--boundary'])
    qa.sql('commission-bulk', (ROOT/'scripts/commission-bulk.sql').read_text(encoding='utf8'), 'qicai_acceptance')
    qa.run('commission-deep', [executable('node'), 'scripts/commission-deep.cjs'])
    qa.sql('groups-migration-repeat', (ROOT/'RuoYi-Vue/sql/qicai_admin_groups_upgrade_20261215.sql').read_text(encoding='utf8'), 'qicai_acceptance')
    qa.sql('admin-groups-data', (ROOT/'scripts/admin-groups.sql').read_text(encoding='utf8'), 'qicai_acceptance')
    qa.run('admin-groups', [executable('node'), 'scripts/admin-groups.cjs'])
finally:
    qa.stop()
