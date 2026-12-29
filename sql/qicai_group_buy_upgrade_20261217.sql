-- No active campaigns on installation. UTC epoch seconds avoid JVM/MySQL time-zone differences.
CREATE TABLE IF NOT EXISTS qc_group_switch (
 id TINYINT NOT NULL PRIMARY KEY,
 enabled TINYINT NOT NULL DEFAULT 0,
 version INT NOT NULL DEFAULT 0,
 CHECK (id=1 AND enabled IN (0,1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
INSERT IGNORE INTO qc_group_switch(id) VALUES(1);

CREATE TABLE IF NOT EXISTS qc_group_campaign (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 product_id BIGINT NOT NULL, product_name VARCHAR(255) NOT NULL,
 sku VARCHAR(128) NOT NULL, unit VARCHAR(64) NOT NULL,
 group_price DECIMAL(12,2) NOT NULL, target_qty INT NOT NULL,
 cutoff BIGINT NOT NULL, enabled TINYINT NOT NULL DEFAULT 0,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 KEY idx_group_product(product_id,cutoff), KEY idx_group_due(cutoff),
 CHECK (group_price>0 AND target_qty>0),
 FOREIGN KEY (product_id) REFERENCES qc_product(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS qc_group_round (
 campaign_id BIGINT NOT NULL, warehouse_id BIGINT NOT NULL,
 paid_qty BIGINT NOT NULL DEFAULT 0, state VARCHAR(12) NOT NULL DEFAULT 'OPEN',
 PRIMARY KEY(campaign_id,warehouse_id), KEY idx_group_state(state,campaign_id),
 FOREIGN KEY (campaign_id) REFERENCES qc_group_campaign(id),
 FOREIGN KEY (warehouse_id) REFERENCES qc_forward_warehouse(id),
 CHECK (state IN ('OPEN','WON','LOST') AND paid_qty>=0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS qc_group_order (
 order_id BIGINT NOT NULL PRIMARY KEY, campaign_id BIGINT NOT NULL, warehouse_id BIGINT NOT NULL,
 quantity INT NOT NULL, state VARCHAR(12) NOT NULL DEFAULT 'RESERVED',
 KEY idx_group_members(campaign_id,warehouse_id,state), KEY idx_group_work(state,order_id),
 FOREIGN KEY (order_id) REFERENCES qc_order(id),
 FOREIGN KEY (campaign_id,warehouse_id) REFERENCES qc_group_round(campaign_id,warehouse_id),
 CHECK (quantity>0 AND state IN ('RESERVED','WAITING','READY','LATE','FAILED','VOID'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
INSERT IGNORE INTO qc_schema_version(version) VALUES('group-buy-20261217');
