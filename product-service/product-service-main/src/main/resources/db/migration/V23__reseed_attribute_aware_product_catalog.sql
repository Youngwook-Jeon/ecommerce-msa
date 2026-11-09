-- Replace legacy sample catalog data with attribute-aware laptop samples.
-- Flyway owns the transaction. Search index metadata is retained; rebuild the index after migration.
SET LOCAL search_path TO product, public;
SET LOCAL lock_timeout = '10s';

-- Explicit table list: an unexpected foreign key must fail rather than erase additional tables.
TRUNCATE TABLE inventory_reservations, product_catalog_outbox, product_catalog_change_history,
    product_catalog_versions, variant_option_values, product_variants, product_option_value_images,
    product_option_values, product_option_groups, product_images, product_attributes,
    products, option_values, option_groups, category_attributes, attribute_values,
    attribute_definitions, categories RESTART IDENTITY;

INSERT INTO categories(id, name, parent_id, status) VALUES
    (1, 'Electronics', NULL, 'ACTIVE'),
    (2, 'Computers', 1, 'ACTIVE'),
    (3, 'Laptops', 2, 'ACTIVE'),
    (4, 'Ultrabooks', 3, 'ACTIVE'),
    (5, 'Gaming Laptops', 3, 'ACTIVE');
SELECT setval('categories_id_seq', 5);

INSERT INTO attribute_definitions(code, display_name, data_type, canonical_unit) VALUES
    ('cpu_family', 'CPU family', 'ENUM', NULL),
    ('ram_capacity', 'Memory', 'NUMBER', 'GB'),
    ('storage_capacity', 'Storage', 'NUMBER', 'GB'),
    ('color', 'Color', 'ENUM', NULL),
    ('weight', 'Weight', 'NUMBER', 'g'),
    ('screen_size', 'Screen size', 'NUMBER', 'in'),
    ('touchscreen', 'Touchscreen', 'BOOLEAN', NULL),
    ('release_date', 'Release date', 'DATE', NULL);

INSERT INTO attribute_values(attribute_id, data_type, display_name, text_value)
SELECT a.id, a.data_type, v.label, v.value FROM attribute_definitions a
JOIN (VALUES ('cpu_family', 'Intel Core Ultra 5', 'INTEL_CORE_ULTRA_5'),
             ('cpu_family', 'Intel Core Ultra 7', 'INTEL_CORE_ULTRA_7'),
             ('cpu_family', 'AMD Ryzen 7', 'AMD_RYZEN_7'),
             ('color', 'Black', 'BLACK'), ('color', 'Silver', 'SILVER')) v(code, label, value)
    ON a.code = v.code;

INSERT INTO attribute_values(attribute_id, data_type, display_name, numeric_value)
SELECT a.id, a.data_type, v.label, v.amount FROM attribute_definitions a
JOIN (VALUES ('ram_capacity', '16 GB', 16), ('ram_capacity', '32 GB', 32),
             ('storage_capacity', '512 GB', 512), ('storage_capacity', '1 TB', 1000),
             ('weight', '1,240 g', 1240), ('weight', '1,800 g', 1800), ('weight', '2,300 g', 2300),
             ('screen_size', '14 inches', 14), ('screen_size', '16 inches', 16)) v(code, label, amount)
    ON a.code = v.code;

INSERT INTO attribute_values(attribute_id, data_type, display_name, boolean_value)
SELECT a.id, a.data_type, v.label, v.value FROM attribute_definitions a
CROSS JOIN (VALUES ('Yes', true), ('No', false)) v(label, value) WHERE a.code = 'touchscreen';
INSERT INTO attribute_values(attribute_id, data_type, display_name, date_value)
SELECT id, data_type, '2026-03-01', DATE '2026-03-01' FROM attribute_definitions WHERE code = 'release_date';

-- Every category has explicit policies; parent policies are never inherited.
INSERT INTO category_attributes(category_id, attribute_id, enabled, required, option_allowed, filterable, display_order)
SELECT c.id, a.id, true,
       a.code IN ('cpu_family', 'ram_capacity', 'storage_capacity', 'weight'),
       a.code IN ('ram_capacity', 'storage_capacity', 'color'), true,
       CASE a.code WHEN 'cpu_family' THEN 10 WHEN 'ram_capacity' THEN 20
           WHEN 'storage_capacity' THEN 30 WHEN 'color' THEN 40 WHEN 'weight' THEN 50
           WHEN 'screen_size' THEN 60 WHEN 'touchscreen' THEN 70 ELSE 80 END
FROM categories c CROSS JOIN attribute_definitions a WHERE c.id IN (3, 4, 5);

INSERT INTO option_groups(name, display_name, attribute_id)
SELECT code, display_name, id FROM attribute_definitions WHERE code IN ('ram_capacity', 'storage_capacity', 'color');
INSERT INTO option_values(option_group_id, attribute_id, attribute_value_id, value, display_name, sort_order)
SELECT g.id, a.id, v.id,
       CASE WHEN v.numeric_value IS NOT NULL THEN v.numeric_value::int::text ELSE v.text_value END,
       v.display_name, row_number() OVER (PARTITION BY g.id ORDER BY v.numeric_value, v.text_value)::int
FROM option_groups g JOIN attribute_definitions a ON a.id = g.attribute_id
JOIN attribute_values v ON v.attribute_id = a.id;

-- Temporary manifest is also used to derive specifications and option combinations.
CREATE TEMP TABLE seed_products (
    product_id UUID PRIMARY KEY DEFAULT uuidv7(), name TEXT NOT NULL, category_id BIGINT NOT NULL,
    status product_status NOT NULL, base_price NUMERIC(12,2) NOT NULL,
    configurable BOOLEAN NOT NULL, complete BOOLEAN NOT NULL,
    cpu TEXT NOT NULL, weight NUMERIC NOT NULL, screen NUMERIC NOT NULL, touchscreen BOOLEAN NOT NULL
) ON COMMIT DROP;
INSERT INTO seed_products(name, category_id, status, base_price, configurable, complete, cpu, weight, screen, touchscreen) VALUES
    ('Aster Air 14', 4, 'ACTIVE', 999, true, true, 'INTEL_CORE_ULTRA_5', 1240, 14, true),
    ('Aster Pro 16', 3, 'ACTIVE', 1399, true, true, 'INTEL_CORE_ULTRA_7', 1800, 16, false),
    ('Forge Gaming 16', 5, 'ACTIVE', 1599, true, true, 'AMD_RYZEN_7', 2300, 16, false),
    ('Aster Essential 14', 3, 'ACTIVE', 799, false, true, 'INTEL_CORE_ULTRA_5', 1240, 14, false),
    ('Aster Studio 16', 3, 'INACTIVE', 1299, false, true, 'INTEL_CORE_ULTRA_7', 1800, 16, true),
    ('Forge Gaming 16 Sold Out', 5, 'OUT_OF_STOCK', 1499, false, true, 'AMD_RYZEN_7', 2300, 16, false),
    ('Laptop Draft - Specifications Empty', 3, 'DRAFT', 899, false, false, 'INTEL_CORE_ULTRA_5', 1240, 14, false),
    ('Laptop Draft - Configurable', 4, 'DRAFT', 1099, true, true, 'INTEL_CORE_ULTRA_7', 1240, 14, true);

INSERT INTO products(id, category_id, name, description, base_price, status, condition_type, brand, main_image_url)
SELECT product_id, category_id, name, name || ' sample laptop for catalog and specification management.',
       base_price, status, 'NEW', CASE WHEN category_id = 5 THEN 'Forge' ELSE 'Aster' END,
       'https://placehold.co/800x600?text=Laptop'
FROM seed_products;

-- Configurable products express RAM/storage/color exclusively through purchase options.
INSERT INTO product_attributes(id, product_id, attribute_id, attribute_value_id)
SELECT uuidv7(), s.product_id, a.id, v.id
FROM seed_products s CROSS JOIN attribute_definitions a JOIN attribute_values v ON v.attribute_id = a.id
WHERE s.complete AND (
    (a.code = 'cpu_family' AND v.text_value = s.cpu)
    OR (a.code = 'weight' AND v.numeric_value = s.weight)
    OR (a.code = 'screen_size' AND v.numeric_value = s.screen)
    OR (a.code = 'touchscreen' AND v.boolean_value = s.touchscreen)
    OR a.code = 'release_date'
    OR (NOT s.configurable AND (
        (a.code = 'ram_capacity' AND v.numeric_value = 16)
        OR (a.code = 'storage_capacity' AND v.numeric_value = 512)
        OR (a.code = 'color' AND v.text_value = 'SILVER'))));

INSERT INTO product_option_groups(product_id, option_group_id, step_order, is_required, drives_variant_images)
SELECT s.product_id, g.id,
       CASE a.code WHEN 'ram_capacity' THEN 1 WHEN 'storage_capacity' THEN 2 ELSE 3 END,
       true, a.code = 'color'
FROM seed_products s CROSS JOIN option_groups g JOIN attribute_definitions a ON a.id = g.attribute_id
WHERE s.configurable;
INSERT INTO product_option_values(product_option_group_id, option_value_id, price_delta, is_default)
SELECT pg.id, v.id,
       CASE WHEN a.code = 'ram_capacity' AND av.numeric_value = 32 THEN 120
            WHEN a.code = 'storage_capacity' AND av.numeric_value = 1000 THEN 150 ELSE 0 END,
       v.sort_order = 1
FROM product_option_groups pg JOIN option_groups g ON g.id = pg.option_group_id
JOIN attribute_definitions a ON a.id = g.attribute_id
JOIN option_values v ON v.option_group_id = g.id JOIN attribute_values av ON av.id = v.attribute_value_id;

CREATE TEMP TABLE seed_variants ON COMMIT DROP AS
SELECT uuidv7() AS variant_id, s.product_id, s.name, s.status, s.base_price,
       ram.id AS ram_value_id, storage.id AS storage_value_id, color.id AS color_value_id,
       ram.price_delta + storage.price_delta + color.price_delta AS price_delta
FROM seed_products s
JOIN product_option_groups rg ON rg.product_id = s.product_id AND rg.step_order = 1
JOIN product_option_values ram ON ram.product_option_group_id = rg.id
JOIN product_option_groups sg ON sg.product_id = s.product_id AND sg.step_order = 2
JOIN product_option_values storage ON storage.product_option_group_id = sg.id
JOIN product_option_groups cg ON cg.product_id = s.product_id AND cg.step_order = 3
JOIN product_option_values color ON color.product_option_group_id = cg.id
UNION ALL
SELECT uuidv7(), product_id, name, status, base_price, NULL::uuid, NULL::uuid, NULL::uuid, 0
FROM seed_products WHERE NOT configurable AND complete;

INSERT INTO product_variants(id, product_id, sku, stock_quantity, status, calculated_price, main_image_url)
SELECT variant_id, product_id, 'SEED-' || variant_id::text,
       CASE WHEN status = 'OUT_OF_STOCK' THEN 0 ELSE 20 END,
       status, base_price + price_delta, 'https://placehold.co/800x600?text=Laptop'
FROM seed_variants;
INSERT INTO variant_option_values(variant_id, product_option_value_id)
SELECT v.variant_id, selected.id FROM seed_variants v
CROSS JOIN LATERAL (VALUES (ram_value_id), (storage_value_id), (color_value_id)) selected(id)
WHERE selected.id IS NOT NULL;

INSERT INTO product_catalog_versions(product_id, revision) SELECT id, 1 FROM products;
-- Seed events follow the same history/outbox contract as application-created products.
INSERT INTO product_catalog_change_history(event_id, product_id, revision, change_type, occurred_at, changed_by)
SELECT uuidv7(), id, 1, 'PRODUCT_CREATED', CURRENT_TIMESTAMP, 'LOCAL_SEED' FROM products;
INSERT INTO product_catalog_outbox(event_id, product_id, category_id, change_type, occurred_at, catalog_revision)
SELECT h.event_id, p.id, p.category_id, h.change_type, h.occurred_at, h.revision
FROM product_catalog_change_history h JOIN products p ON p.id = h.product_id;

-- Fail atomically if a future edit introduces a category mismatch or dual representation.
DO $$
BEGIN
    IF EXISTS (
        SELECT 1 FROM product_attributes pa JOIN products p ON p.id = pa.product_id
        LEFT JOIN category_attributes ca ON ca.category_id = p.category_id AND ca.attribute_id = pa.attribute_id
        WHERE ca.id IS NULL OR NOT ca.enabled
    ) OR EXISTS (
        SELECT 1 FROM product_option_groups pg JOIN products p ON p.id = pg.product_id
        JOIN option_groups g ON g.id = pg.option_group_id
        LEFT JOIN category_attributes ca ON ca.category_id = p.category_id AND ca.attribute_id = g.attribute_id
        WHERE g.attribute_id IS NULL OR ca.id IS NULL OR NOT ca.enabled OR NOT ca.option_allowed
    ) OR EXISTS (
        SELECT 1 FROM product_attributes pa JOIN product_option_groups pg ON pg.product_id = pa.product_id
        JOIN option_groups g ON g.id = pg.option_group_id WHERE g.attribute_id = pa.attribute_id
    ) THEN
        RAISE EXCEPTION 'Seed attributes violate category policies or exclusive representation';
    END IF;
    IF EXISTS (
        SELECT 1 FROM products p JOIN category_attributes ca ON ca.category_id = p.category_id
        WHERE p.status = 'ACTIVE' AND ca.enabled AND ca.required
          AND NOT EXISTS (SELECT 1 FROM product_attributes pa WHERE pa.product_id = p.id AND pa.attribute_id = ca.attribute_id)
          AND NOT EXISTS (SELECT 1 FROM product_option_groups pg JOIN option_groups g ON g.id = pg.option_group_id
                          JOIN product_option_values pv ON pv.product_option_group_id = pg.id
                          WHERE pg.product_id = p.id AND g.attribute_id = ca.attribute_id
                            AND pg.status = 'ACTIVE' AND pv.status = 'ACTIVE')
    ) OR EXISTS (
        SELECT 1 FROM product_variants v JOIN product_option_groups pg ON pg.product_id = v.product_id
        WHERE v.status = 'ACTIVE' AND pg.is_required
          AND (SELECT count(*) FROM variant_option_values vv JOIN product_option_values pv ON pv.id = vv.product_option_value_id
               WHERE vv.variant_id = v.id AND pv.product_option_group_id = pg.id) <> 1
    ) THEN
        RAISE EXCEPTION 'Seed active products or variants are missing required attributes';
    END IF;
END $$;

SELECT (SELECT count(*) FROM products) AS products,
       (SELECT count(*) FROM product_attributes) AS fixed_specifications,
       (SELECT count(*) FROM product_variants) AS variants;
