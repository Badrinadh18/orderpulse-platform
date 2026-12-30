-- Flyway Migration V1: Creates 'orders' and 'order_items' tables inside order_db
-- Aligns column types, lengths, timestamps, and index naming with user_db and product_db.
-- Note: PostgreSQL 16 includes gen_random_uuid() natively, so pgcrypto is not required.

CREATE TABLE orders (
                        id                     UUID           PRIMARY KEY DEFAULT gen_random_uuid(), -- Native Postgres UUID matching Java UUID
                        order_number           VARCHAR(32)    NOT NULL,                              -- Human-readable ref (e.g., ORD-20261231-A7F3C2)
                        user_id                UUID           NOT NULL,                              -- Logical ref to user_db.users(id) (no cross-DB FK)
                        user_email             VARCHAR(200)   NOT NULL,                              -- Email snapshot matching users.email length for notifications/audit
                        status                 VARCHAR(30)    NOT NULL DEFAULT 'PENDING',            -- Order lifecycle state (matches OrderStatus enum)
                        total_amount           NUMERIC(12, 2) NOT NULL,                              -- Authoritative sum of order_items.line_total (Java BigDecimal)
                        currency               VARCHAR(3)     NOT NULL DEFAULT 'USD',                -- ISO 4217 code (VARCHAR avoids Hibernate bpchar/varchar mismatch)
                        shipping_address       TEXT           NOT NULL,                              -- Delivery address snapshot captured at checkout
                        notes                  TEXT,                                                 -- Optional customer delivery instructions
                        payment_transaction_id VARCHAR(100),                                         -- External/payment-service tx ref set once payment settles
                        failure_reason         TEXT,                                                 -- Reason recorded on payment failure, rejection, or cancellation
                        idempotency_key        VARCHAR(64),                                          -- Optional client retry key to prevent duplicate checkout orders
                        version                BIGINT         NOT NULL DEFAULT 0,                    -- JPA @Version for optimistic locking during Saga/cancel races
                        created_at             TIMESTAMPTZ    NOT NULL DEFAULT NOW(),                -- UTC creation timestamp
                        updated_at             TIMESTAMPTZ    NOT NULL DEFAULT NOW(),                -- UTC last-modified timestamp

    -- Named constraints produce clearer diagnostics in Postgres logs and Flyway error output
                        CONSTRAINT chk_orders_status
                            CHECK (status IN ('PENDING', 'CONFIRMED', 'PAYMENT_FAILED', 'SHIPPED', 'DELIVERED', 'CANCELLED')),
                        CONSTRAINT chk_orders_total_non_negative
                            CHECK (total_amount >= 0),
                        CONSTRAINT chk_orders_currency_iso
                            CHECK (currency ~ '^[A-Z]{3}$'),
    CONSTRAINT chk_orders_shipping_not_blank
        CHECK (BTRIM(shipping_address) <> ''),
    CONSTRAINT chk_orders_version_non_negative
        CHECK (version >= 0)
);

-- Unique lookup by human-readable order number
CREATE UNIQUE INDEX idx_orders_order_number
    ON orders (order_number);

-- Scoped idempotency: same user cannot place duplicate orders with the same key,
-- while different users can safely reuse the same key value.
CREATE UNIQUE INDEX idx_orders_user_idempotency
    ON orders (user_id, idempotency_key)
    WHERE idempotency_key IS NOT NULL;

-- Prevents two orders from claiming the same settled payment transaction ID
CREATE UNIQUE INDEX idx_orders_payment_tx_id
    ON orders (payment_transaction_id)
    WHERE payment_transaction_id IS NOT NULL;

-- Composite indexes avoid extra sort steps on paginated history and admin queries;
-- idx_orders_user_created also serves user_id-only lookups via its leftmost prefix.
CREATE INDEX idx_orders_user_created
    ON orders (user_id, created_at DESC);
CREATE INDEX idx_orders_status_created
    ON orders (status, created_at DESC);
CREATE INDEX idx_orders_created_at
    ON orders (created_at DESC);


CREATE TABLE order_items (
                             id           UUID           PRIMARY KEY DEFAULT gen_random_uuid(), -- Native Postgres UUID matching Java UUID
                             order_id     UUID           NOT NULL,                              -- Owning order aggregate root
                             product_id   UUID           NOT NULL,                              -- Logical ref to product_db.products(id) (no cross-DB FK)
                             sku_code     VARCHAR(64)    NOT NULL,                              -- Snapshot of products.sku_code at purchase time
                             product_name VARCHAR(200)   NOT NULL,                              -- Snapshot of products.product_name at purchase time
                             unit_price   NUMERIC(12, 2) NOT NULL,                              -- Snapshot of products.unit_price at purchase time (never client-supplied)
                             quantity     INTEGER        NOT NULL,                              -- Ordered unit count
                             line_total   NUMERIC(12, 2) NOT NULL,                              -- Exact precomputed unit_price * quantity
                             created_at   TIMESTAMPTZ    NOT NULL DEFAULT NOW(),                -- UTC creation timestamp

    -- Cascades delete when an owning order is removed
                             CONSTRAINT fk_order_items_order
                                 FOREIGN KEY (order_id) REFERENCES orders (id) ON DELETE CASCADE,
                             CONSTRAINT chk_order_items_unit_price_non_negative
                                 CHECK (unit_price >= 0),
                             CONSTRAINT chk_order_items_quantity_positive
                                 CHECK (quantity > 0),
    -- Guarantees line_total arithmetic integrity at the database level
                             CONSTRAINT chk_order_items_line_total_exact
                                 CHECK (line_total = unit_price * quantity)
);

-- Prevents duplicate rows for the same product in one order AND indexes the order_id FK
-- via its leftmost prefix (avoids maintaining a redundant single-column order_id index).
CREATE UNIQUE INDEX idx_order_items_order_product
    ON order_items (order_id, product_id);

-- Speeds up reverse lookups (e.g., admin checks for orders containing a specific product)
CREATE INDEX idx_order_items_product_id
    ON order_items (product_id);