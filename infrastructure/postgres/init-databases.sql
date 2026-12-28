-- This script runs automatically ONLY ONCE when the Postgres data volume is empty.
-- It enforces the "Database-per-Service" microservice pattern inside a single Postgres container.

CREATE DATABASE user_db;          -- Owned exclusively by user-service (users, roles, auth data)
CREATE DATABASE product_db;       -- Owned exclusively by product-service (catalog, prices, stock)
CREATE DATABASE order_db;         -- Owned exclusively by order-service (orders, order items, outbox)
CREATE DATABASE payment_db;       -- Owned exclusively by payment-service (transactions, payment status)
CREATE DATABASE notification_db;  -- Owned exclusively by notification-service (notification logs)