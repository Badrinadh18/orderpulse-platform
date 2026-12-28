-- Flyway Migration V1: Creates the core 'users' table inside user_db
CREATE TABLE users (
                       id                 UUID         PRIMARY KEY,                    -- Native Postgres UUID matching Java UUID
                       username           VARCHAR(50)  NOT NULL,                       -- Unique login handle
                       email              VARCHAR(200) NOT NULL,                       -- Unique email address
                       password_hash      VARCHAR(255) NOT NULL,                       -- BCrypt hash (never store plain-text passwords)
                       first_name         VARCHAR(100),                                -- Optional first name
                       last_name          VARCHAR(100),                                -- Optional last name
                       phone              VARCHAR(20)  NOT NULL,                       -- Required unique phone number
                       role               VARCHAR(20)  NOT NULL DEFAULT 'ROLE_USER'
                       CHECK (role IN ('ROLE_USER', 'ROLE_MANAGER', 'ROLE_ADMIN')),    -- Enum string (ROLE_USER, ROLE_ADMIN,ROLE_MANAGER)
                       enabled            BOOLEAN      NOT NULL DEFAULT TRUE,          -- Soft-disable account flag
                       account_non_locked BOOLEAN      NOT NULL DEFAULT TRUE,          -- Lock account after too many failed logins
                       created_at         TIMESTAMPTZ  NOT NULL DEFAULT NOW(),         -- UTC creation timestamp
                       updated_at         TIMESTAMPTZ  NOT NULL DEFAULT NOW()          -- UTC last-modified timestamp
);

-- Unique indexes speed up login/registration checks and enforce uniqueness at the DB level
CREATE UNIQUE INDEX idx_users_email    ON users (email);
CREATE UNIQUE INDEX idx_users_username ON users (username);
CREATE UNIQUE INDEX idx_users_phone    ON users (phone);