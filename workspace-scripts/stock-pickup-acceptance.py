"""Exercise both shopping modes and live staff receipts in a disposable database."""
import time
import threading
from acceptance import Acceptance,ROOT,executable
from datetime import datetime
qa=Acceptance(ROOT/'tmp'/'stock-entry'/datetime.now().strftime('counter-%Y%m%d%H%M%S'))
def fake_payment():
    for i in range(300):
        if (qa.out/'viewing.txt').exists():break
        time.sleep(.15)
    else:return
    qa.sql('fixture-payment', '''
    SET @wh=(SELECT warehouse_id FROM qc_warehouse_partner WHERE username='stockcounter');
    INSERT INTO qc_order(order_no,customer_id,audience,status,payment_status,subtotal_amount,discount_amount,payable_amount,contact_name,contact_phone,delivery_address,idempotency_key,fulfillment_mode)
    SELECT 'LOCAL-STOCK-1234',id,'consumer','COMPLETED','PAID',20,0,20,'测试顾客','13900001234','模拟地址','stock-key','IN_STOCK' FROM qc_customer WHERE phone='13900001234';
    SET @oid=LAST_INSERT_ID();
    INSERT INTO qc_order_warehouse(order_id,warehouse_id,name,address,latitude,longitude,opening_hours,warehouse_version) VALUES(@oid,@wh,'测试现货仓','模拟地址',31,119,'',0);
    INSERT INTO qc_order_item(order_id,product_id,sku,product_name,unit,unit_price,quantity,line_amount) VALUES(@oid,1,'XX-01','鲜冻白虾','箱',10,2,20);
    INSERT INTO qc_item_commission(item_id,warehouse_rate,courier_rate) SELECT id,2.35,0 FROM qc_order_item WHERE order_id=@oid;
    INSERT INTO qc_payment(order_id,out_trade_no,merchant_id,app_id,payer_open_id,amount_fen,status,transaction_id,paid_at) VALUES(@oid,'TEST1234','local','local','local',2000,'PAID','LOCALONLY',NOW());
    ''','qicai_acceptance')
    for _ in range(450):
        if (qa.out/'awaiting-dispatch.txt').exists():break
        time.sleep(.2)
    else:return
    qa.sql('fixture-dispatch', '''
    SET @wh=(SELECT warehouse_id FROM qc_warehouse_partner WHERE username='stockcounter');
    INSERT INTO qc_order(order_no,customer_id,audience,status,payment_status,subtotal_amount,discount_amount,payable_amount,contact_name,contact_phone,delivery_address,idempotency_key,fulfillment_mode)
    SELECT 'LOCAL-DISPATCH-2345',id,'consumer','PENDING_SHIPMENT','PAID',10,0,10,'测试顾客','13900001234','模拟地址','dispatch-key','DELIVERY' FROM qc_customer WHERE phone='13900001234';
    SET @oid=LAST_INSERT_ID();
    INSERT INTO qc_order_warehouse(order_id,warehouse_id,name,address,latitude,longitude,opening_hours,warehouse_version) VALUES(@oid,@wh,'测试现货仓','模拟地址',31,119,'',0);
    INSERT INTO qc_order_item(order_id,product_id,sku,product_name,unit,unit_price,quantity,line_amount) VALUES(@oid,1,'XX-01','鲜冻白虾','箱',10,1,10);
    INSERT INTO qc_order_pickup_code(order_id,code) VALUES(@oid,'456789');
    INSERT INTO qc_payment(order_id,out_trade_no,merchant_id,app_id,payer_open_id,amount_fen,status,transaction_id,paid_at) VALUES(@oid,'TEST2345','local','local','local',1000,'PAID','LOCALONLY2','2021-03-01 12:00:00');
    ''','qicai_acceptance')
    (qa.out/'dispatch-created.txt').write_text('ready')
try:
    qa.run('cover',[executable('node'),'scripts/stock-cover-browser.cjs'])
    qa.start()
    qa.sql('sites','''
        INSERT INTO qc_forward_warehouse(name,address,latitude,longitude,status) VALUES ('测试现货仓','模拟地址',31,119,'ACTIVE');
        SET @wh=LAST_INSERT_ID();
        INSERT INTO qc_warehouse_partner(warehouse_id,username,password_hash,enabled) SELECT @wh,'stockcounter',password,1 FROM sys_user WHERE user_id=1;
        INSERT INTO qc_customer(audience,phone,password_hash,contact_name,address,status)
          SELECT 'consumer','13900001234',password,'测试顾客','模拟地址','ACTIVE' FROM sys_user WHERE user_id=1;
        INSERT INTO qc_product_commission(product_id,unit,warehouse_rate,courier_rate,first_warehouse_rate,first_courier_rate)
          VALUES (1,'箱',2.35,1.15,2.35,1.15);
    ''','qicai_acceptance')
    threading.Thread(target=fake_payment,daemon=True).start()
    qa.run('browser',[executable('node'),'scripts/stock-counter-browser.cjs'])
finally:
    qa.stop()
