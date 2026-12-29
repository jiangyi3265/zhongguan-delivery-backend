CREATE TABLE IF NOT EXISTS qc_food_category_image (
  category_id BIGINT NOT NULL PRIMARY KEY,
  image_hash CHAR(64) COLLATE utf8mb4_bin NOT NULL,
  FOREIGN KEY (category_id) REFERENCES qc_food_category(id),
  FOREIGN KEY (image_hash) REFERENCES qc_product_image(image_hash)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

INSERT IGNORE INTO qc_schema_version(version) VALUES('food-image-20261126');
