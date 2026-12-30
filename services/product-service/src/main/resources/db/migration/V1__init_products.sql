-- Flyway Migration V1: Creates 'categories' and 'products' tables inside product_db
CREATE EXTENSION IF NOT EXISTS "pgcrypto";

CREATE TABLE categories (
                            id            UUID         PRIMARY KEY DEFAULT gen_random_uuid(), -- Native Postgres UUID matching Java UUID
                            category_name VARCHAR(100) NOT NULL,                              -- Display name (e.g., "Electronics")
                            url_slug      VARCHAR(120) NOT NULL,                              -- URL-safe unique handle (e.g., "home-appliances")
                            description   VARCHAR(500),                                       -- Optional short category summary
                            is_active     BOOLEAN      NOT NULL DEFAULT TRUE,                 -- Soft-hide flag without deleting history
                            created_at    TIMESTAMPTZ  NOT NULL DEFAULT NOW(),                -- UTC creation timestamp
                            updated_at    TIMESTAMPTZ  NOT NULL DEFAULT NOW()                 -- UTC last-modified timestamp
);

CREATE UNIQUE INDEX idx_categories_name ON categories (category_name);
CREATE UNIQUE INDEX idx_categories_slug ON categories (url_slug);

CREATE TABLE products (
                          id                 UUID           PRIMARY KEY DEFAULT gen_random_uuid(), -- Native Postgres UUID matching Java UUID
                          sku_code           VARCHAR(64)    NOT NULL,                              -- Unique warehouse/business product code
                          product_name       VARCHAR(200)   NOT NULL,                              -- Product title shown in listings & orders
                          description        TEXT,                                                 -- Optional detailed specs/features
                          unit_price         NUMERIC(12, 2) NOT NULL CHECK (unit_price >= 0),      -- Price per single unit (Java BigDecimal)
                          available_quantity INTEGER        NOT NULL DEFAULT 0
                              CHECK (available_quantity >= 0),                                     -- Sellable stock count (never negative)
                          category_id        UUID           NOT NULL
                              REFERENCES categories (id) ON DELETE RESTRICT,                       -- Parent category ForeignKey (blocks orphan deletes)
                          primary_image_url  VARCHAR(500),                                         -- Optional main product image URL
                          is_active          BOOLEAN        NOT NULL DEFAULT TRUE,                 -- Soft-delete flag for discontinued items
                          created_at         TIMESTAMPTZ    NOT NULL DEFAULT NOW(),                -- UTC creation timestamp
                          updated_at         TIMESTAMPTZ    NOT NULL DEFAULT NOW()                 -- UTC last-modified timestamp
);

-- Indexes speed up SKU checks, category filtering, name search, and active storefront queries
CREATE UNIQUE INDEX idx_products_sku_code    ON products (sku_code);
CREATE INDEX        idx_products_category_id ON products (category_id);
CREATE INDEX        idx_products_name        ON products (LOWER(product_name));
CREATE INDEX        idx_products_is_active   ON products (is_active) WHERE is_active = TRUE;

-- Starter categories for local testing
INSERT INTO categories (category_name, url_slug, description)
VALUES
    ('Electronics', 'electronics', 'Gadgets, accessories, and smart devices'),
    ('Apparel',     'apparel',     'Clothing, footwear, and everyday wear'),
    ('Home',        'home',        'Kitchen, decor, and home essentials')
    ON CONFLICT (url_slug) DO NOTHING;