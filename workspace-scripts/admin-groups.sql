-- Used only in the isolated acceptance database.
INSERT INTO qc_forward_warehouse(name,address,latitude,longitude,status,district)
VALUES ('东郊仓','四川省成都市成华区建设路一号',30.66,104.10,'ACTIVE',NULL),
       ('成都市成华区北仓','测试路二号',30.66,104.10,'INACTIVE',NULL),
       ('南门仓','成都市武侯区一环路',30.62,104.06,'ACTIVE',NULL),
       ('老仓点','幸福小区北门',30.6,104.0,'ACTIVE',NULL),
       ('东门仓','仓库路三号',30.67,104.13,'ACTIVE','锦江区');
INSERT INTO qc_product (sku,name,category,unit,stock,business_price,consumer_price,status,deleted)
WITH RECURSIVE seq(n) AS (SELECT 1 UNION ALL SELECT n+1 FROM seq WHERE n<27)
SELECT CONCAT('GROUP-',LPAD(n,2,'0')),CONCAT('商品',n),'测试规格','盒',20,11,12,IF(n=9,'INACTIVE','ACTIVE'),n=27 FROM seq;
INSERT INTO qc_product_food_category(product_id,category_id)
SELECT id,IF(sku='GROUP-26',4,2) FROM qc_product WHERE sku LIKE 'GROUP-%';
UPDATE qc_food_category SET visible=0 WHERE id=4;
