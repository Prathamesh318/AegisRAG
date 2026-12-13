-- ============================================================
-- V1: Users and Groups
-- ============================================================

CREATE TABLE users (
    user_id     VARCHAR(64)  PRIMARY KEY,
    email       VARCHAR(255) NOT NULL UNIQUE,
    display_name VARCHAR(255) NOT NULL,
    idp_subject VARCHAR(255) UNIQUE,
    department  VARCHAR(128),
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    last_login  TIMESTAMPTZ
);

CREATE INDEX idx_users_email ON users(email);
CREATE INDEX idx_users_idp_subject ON users(idp_subject);

-- ──────────────────────────────────────────────────────────────

CREATE TABLE groups (
    group_id    VARCHAR(64)  PRIMARY KEY,
    name        VARCHAR(255) NOT NULL,
    group_type  VARCHAR(32)  NOT NULL,
    description VARCHAR(512),
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE INDEX idx_groups_name ON groups(name);

-- ──────────────────────────────────────────────────────────────

CREATE TABLE user_group_memberships (
    user_id    VARCHAR(64) NOT NULL REFERENCES users(user_id) ON DELETE CASCADE,
    group_id   VARCHAR(64) NOT NULL REFERENCES groups(group_id) ON DELETE CASCADE,
    role       VARCHAR(32) NOT NULL,
    granted_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    expires_at TIMESTAMPTZ,
    PRIMARY KEY (user_id, group_id)
);

CREATE INDEX idx_ugm_user ON user_group_memberships(user_id);
CREATE INDEX idx_ugm_group ON user_group_memberships(group_id);
