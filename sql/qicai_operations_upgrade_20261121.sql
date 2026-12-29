-- Additive and repeatable. Existing orders, prices and feature switches are preserved.
CREATE TABLE IF NOT EXISTS qc_pickup_address (
 id BIGINT PRIMARY KEY AUTO_INCREMENT,
 address_key CHAR(64) NOT NULL UNIQUE,
 name VARCHAR(120) NOT NULL,
 address VARCHAR(255) NOT NULL,
 last_used_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
INSERT IGNORE INTO qc_pickup_address(address_key,name,address,last_used_at)
 SELECT SHA2(CONCAT(warehouse_name,CHAR(10),warehouse_address),256),warehouse_name,warehouse_address,MAX(created_at)
 FROM qc_delivery_task WHERE TRIM(COALESCE(warehouse_name,''))<>'' AND TRIM(COALESCE(warehouse_address,''))<>''
 GROUP BY warehouse_name,warehouse_address;
CREATE TABLE IF NOT EXISTS qc_food_category (
 id BIGINT PRIMARY KEY AUTO_INCREMENT, name VARCHAR(40) NOT NULL UNIQUE,
 visible TINYINT NOT NULL DEFAULT 1, sort_order INT NOT NULL DEFAULT 0,
 version INT NOT NULL DEFAULT 0
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
INSERT IGNORE INTO qc_food_category(id,name,sort_order) VALUES(1,'其他商品',100),(2,'虾类',10),(3,'其他海鲜类',20),(4,'肉类',30),(5,'坚果类',40);
CREATE TABLE IF NOT EXISTS qc_product_food_category (
 product_id BIGINT PRIMARY KEY, category_id BIGINT NOT NULL,
 KEY idx_qc_product_food_category(category_id),
 CONSTRAINT fk_qc_product_food_category FOREIGN KEY(category_id) REFERENCES qc_food_category(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS qc_coupon_registration_rule (
 coupon_id BIGINT PRIMARY KEY, enabled TINYINT NOT NULL DEFAULT 0,
 updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS qc_customer_registration (
 customer_id BIGINT PRIMARY KEY, registered_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
-- Do not treat old registered customers as new registrations when they edit their profile.
INSERT IGNORE INTO qc_customer_registration(customer_id)
 SELECT id FROM qc_customer WHERE TRIM(COALESCE(contact_name,''))<>'' AND TRIM(COALESCE(contact_phone,phone,''))<>'';
CREATE TABLE IF NOT EXISTS qc_coupon_notice (
 customer_coupon_id BIGINT PRIMARY KEY, customer_id BIGINT NOT NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, read_at DATETIME NULL,
 KEY idx_qc_coupon_notice_customer(customer_id,read_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS qc_arrival_notice_config (
 id TINYINT PRIMARY KEY, enabled TINYINT NOT NULL DEFAULT 0, template_id VARCHAR(128) NOT NULL DEFAULT '',
 warehouse_field VARCHAR(40) NOT NULL DEFAULT '', code_field VARCHAR(40) NOT NULL DEFAULT '',
 hours_field VARCHAR(40) NOT NULL DEFAULT '', remark_field VARCHAR(40) NOT NULL DEFAULT '',
 mini_state VARCHAR(16) NOT NULL DEFAULT 'formal', version INT NOT NULL DEFAULT 0
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
INSERT IGNORE INTO qc_arrival_notice_config(id) VALUES(1);
CREATE TABLE IF NOT EXISTS qc_arrival_subscription (
 order_id BIGINT PRIMARY KEY, customer_id BIGINT NOT NULL, template_id VARCHAR(128) NOT NULL,
 consented_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS qc_arrival_notice_job (
 order_id BIGINT PRIMARY KEY, status VARCHAR(16) NOT NULL DEFAULT 'WAITING',
 attempts INT NOT NULL DEFAULT 0, last_error VARCHAR(160) NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 KEY idx_qc_arrival_job(status,updated_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
INSERT IGNORE INTO qc_schema_version(version) VALUES('operations-20261121');
