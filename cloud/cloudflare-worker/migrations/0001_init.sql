-- Nagare Sync Worker D1 Schema v1
-- Enforces strict status, size (1 B .. 10 MiB), lowercase hex, and non-negative quota invariants.

CREATE TABLE IF NOT EXISTS backups (
    id TEXT PRIMARY KEY,
    device_id TEXT NOT NULL,
    r2_key TEXT NOT NULL UNIQUE,
    status TEXT NOT NULL CHECK (status IN ('PENDING', 'COMMITTED', 'DELETING')),
    size_bytes INTEGER NOT NULL CHECK (size_bytes BETWEEN 1 AND 10485760),
    content_hmac TEXT NOT NULL CHECK (length(content_hmac) = 64 AND content_hmac = lower(content_hmac)),
    ciphertext_sha256 TEXT NOT NULL CHECK (length(ciphertext_sha256) = 64 AND ciphertext_sha256 = lower(ciphertext_sha256)),
    schema_version INTEGER NOT NULL CHECK (schema_version >= 1),
    format_version TEXT NOT NULL CHECK (format_version = 'nagare_enc_v1'),
    txn_count INTEGER NOT NULL CHECK (txn_count >= 0),
    account_count INTEGER NOT NULL CHECK (account_count >= 0),
    lease_expires_at_ms INTEGER NOT NULL CHECK (lease_expires_at_ms > 0),
    created_at_ms INTEGER NOT NULL CHECK (created_at_ms > 0),
    committed_at_ms INTEGER
);

CREATE INDEX IF NOT EXISTS idx_backups_status_committed
    ON backups (status, committed_at_ms DESC, created_at_ms DESC, id DESC);

CREATE INDEX IF NOT EXISTS idx_backups_device_created
    ON backups (device_id, created_at_ms DESC);

CREATE INDEX IF NOT EXISTS idx_backups_status_lease
    ON backups (status, lease_expires_at_ms);

-- Durable tombstone queue for:
--  1. Immediate retry when abortPendingUpload's R2.delete() fails (sweep_after_ms = 0)
--  2. Second-pass grace window after an expired PENDING sweep (sweep_after_ms = now + 15m),
--     guaranteeing even a zombie isolate that finishes R2.put() after sweep and dies is cleaned up.
CREATE TABLE IF NOT EXISTS r2_cleanup_queue (
    r2_key TEXT PRIMARY KEY,
    size_bytes INTEGER NOT NULL CHECK (size_bytes BETWEEN 1 AND 10485760),
    created_at_ms INTEGER NOT NULL CHECK (created_at_ms > 0),
    sweep_after_ms INTEGER NOT NULL DEFAULT 0 CHECK (sweep_after_ms >= 0)
);

CREATE INDEX IF NOT EXISTS idx_r2_cleanup_queue_sweep_after
    ON r2_cleanup_queue (sweep_after_ms, created_at_ms ASC);

CREATE TABLE IF NOT EXISTS usage_counters (
    month TEXT PRIMARY KEY CHECK (length(month) = 7),
    class_a_ops INTEGER NOT NULL DEFAULT 0 CHECK (class_a_ops >= 0),
    class_b_ops INTEGER NOT NULL DEFAULT 0 CHECK (class_b_ops >= 0),
    delete_ops INTEGER NOT NULL DEFAULT 0 CHECK (delete_ops >= 0),
    updated_at_ms INTEGER NOT NULL CHECK (updated_at_ms > 0)
);

CREATE TABLE IF NOT EXISTS devices (
    device_id TEXT PRIMARY KEY,
    label TEXT NOT NULL,
    token_sha256 TEXT NOT NULL UNIQUE CHECK (length(token_sha256) = 64 AND token_sha256 = lower(token_sha256)),
    revoked_at_ms INTEGER,
    created_at_ms INTEGER NOT NULL CHECK (created_at_ms > 0),
    last_seen_at_ms INTEGER
);
