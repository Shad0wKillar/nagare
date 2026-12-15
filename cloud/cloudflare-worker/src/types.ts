export interface Env {
  DB: D1Database;
  BACKUPS_BUCKET: R2Bucket;
  /**
   * 64-char lowercase SHA-256 hex digest of the primary bootstrap Sync API token.
   * Set via `wrangler secret put SYNC_API_TOKEN_SHA256` (never committed).
   */
  SYNC_API_TOKEN_SHA256?: string;
}

export type BackupStatus = "PENDING" | "COMMITTED" | "DELETING";

export interface BackupRow {
  id: string;
  device_id: string;
  r2_key: string;
  status: BackupStatus;
  size_bytes: number;
  content_hmac: string;
  ciphertext_sha256: string;
  schema_version: number;
  format_version: string;
  txn_count: number;
  account_count: number;
  lease_expires_at_ms: number;
  created_at_ms: number;
  committed_at_ms: number | null;
}

export interface UsageCounterRow {
  month: string;
  class_a_ops: number;
  class_b_ops: number;
  delete_ops: number;
  updated_at_ms: number;
}

export interface DeviceRow {
  device_id: string;
  label: string;
  token_sha256: string;
  revoked_at_ms: number | null;
  created_at_ms: number;
  last_seen_at_ms: number | null;
}
