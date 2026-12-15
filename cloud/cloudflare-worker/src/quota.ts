import type { BackupRow, Env, UsageCounterRow } from "./types.js";

// Hard 5% Free-Tier Safety Ceilings (never raise above 40% due to 30-day billing cycle overlap)
export const MAX_BACKUP_BYTES = 10 * 1024 * 1024; // 10 MiB (10,485,760 bytes) max complete encrypted envelope
export const MAX_TOTAL_STORED_BYTES = 500_000_000; // 500 MB (exact 5% of Cloudflare's decimal 10 GB R2 Free)
export const MAX_RETAINED_SNAPSHOTS = 15;
export const MAX_CONCURRENT_PENDING = 3;
export const MAX_MONTHLY_CLASS_A_OPS = 50_000; // 5% of 1,000,000 R2 Free Class A ops/mo
export const MAX_MONTHLY_CLASS_B_OPS = 500_000; // 5% of 10,000,000 R2 Free Class B ops/mo
export const PENDING_LEASE_MS = 15 * 60 * 1000; // 15-minute upload lease
export const GRACE_TOMBSTONE_MS = 60 * 60 * 1000; // 60-minute second-pass grace window (>> 120s PUT timeout)
export const CLEANUP_BATCH_LIMIT = 20; // Bounded to stay well under Workers Free 50-subrequest limit

export function utcMonthKey(nowMs: number): string {
  const d = new Date(nowMs);
  const year = d.getUTCFullYear();
  const month = String(d.getUTCMonth() + 1).padStart(2, "0");
  return `${year}-${month}`;
}

export interface ReserveUploadParams {
  id: string;
  deviceId: string;
  r2Key: string;
  sizeBytes: number;
  contentHmac: string;
  ciphertextSha256: string;
  schemaVersion: number;
  txnCount: number;
  accountCount: number;
  nowMs: number;
}

export type ReserveUploadResult =
  | { ok: true; leaseExpiresAtMs: number }
  | { ok: false; status: 409 | 429 | 507; reason: string };

/**
 * Atomically checks quota + storage cap (including backups AND r2_cleanup_queue) +
 * concurrency + uniqueness AND inserts the PENDING backup row (with per-attempt unique r2_key)
 * and increments monthly class_a_ops in one D1 batch.
 */
export async function reserveClassAAndStorage(
  env: Env,
  params: ReserveUploadParams,
): Promise<ReserveUploadResult> {
  const month = utcMonthKey(params.nowMs);
  const leaseExpiresAtMs = params.nowMs + PENDING_LEASE_MS;

  const ensureMonthStmt = env.DB.prepare(
    `INSERT OR IGNORE INTO usage_counters (month, class_a_ops, class_b_ops, delete_ops, updated_at_ms)
     VALUES (?, 0, 0, 0, ?)`,
  ).bind(month, params.nowMs);

  const insertPendingStmt = env.DB.prepare(
    `INSERT INTO backups (
        id, device_id, r2_key, status, size_bytes, content_hmac, ciphertext_sha256,
        schema_version, format_version, txn_count, account_count,
        lease_expires_at_ms, created_at_ms, committed_at_ms
     )
     SELECT ?, ?, ?, 'PENDING', ?, ?, ?, ?, 'nagare_enc_v1', ?, ?, ?, ?, NULL
     WHERE NOT EXISTS (SELECT 1 FROM backups WHERE id = ?)
       AND (
         (SELECT COALESCE(SUM(size_bytes), 0) FROM backups WHERE status IN ('PENDING', 'COMMITTED', 'DELETING'))
         + (SELECT COALESCE(SUM(size_bytes), 0) FROM r2_cleanup_queue WHERE r2_key NOT IN (SELECT r2_key FROM backups))
       ) + ? <= ?
       AND (SELECT COUNT(*) FROM backups WHERE status = 'PENDING') < ?
       AND (SELECT class_a_ops FROM usage_counters WHERE month = ?) < ?`,
  ).bind(
    params.id,
    params.deviceId,
    params.r2Key,
    params.sizeBytes,
    params.contentHmac,
    params.ciphertextSha256,
    params.schemaVersion,
    params.txnCount,
    params.accountCount,
    leaseExpiresAtMs,
    params.nowMs,
    params.id,
    params.sizeBytes,
    MAX_TOTAL_STORED_BYTES,
    MAX_CONCURRENT_PENDING,
    month,
    MAX_MONTHLY_CLASS_A_OPS,
  );

  // Fenced by exact per-attempt r2_key so same-millisecond concurrent PUTs can never double-increment
  const incClassAStmt = env.DB.prepare(
    `UPDATE usage_counters
     SET class_a_ops = class_a_ops + 1, updated_at_ms = ?
     WHERE month = ?
       AND class_a_ops < ?
       AND EXISTS (SELECT 1 FROM backups WHERE id = ? AND r2_key = ? AND status = 'PENDING')`,
  ).bind(params.nowMs, month, MAX_MONTHLY_CLASS_A_OPS, params.id, params.r2Key);

  const results = await env.DB.batch([ensureMonthStmt, insertPendingStmt, incClassAStmt]);
  const inserted = results[1]?.meta?.changes ?? 0;
  const incremented = results[2]?.meta?.changes ?? 0;

  if (inserted === 1 && incremented === 1) {
    return { ok: true, leaseExpiresAtMs };
  }

  // Defensive rollback if insert succeeded without counter increment
  if (inserted === 1 && incremented !== 1) {
    await env.DB.prepare("DELETE FROM backups WHERE id = ? AND r2_key = ? AND status = 'PENDING'")
      .bind(params.id, params.r2Key)
      .run();
    return { ok: false, status: 429, reason: "Monthly Class A free-tier safety cap reached" };
  }

  // Diagnose exact reason for rejection at 0 R2 ops
  const diag = await env.DB.batch([
    env.DB.prepare("SELECT id FROM backups WHERE id = ?").bind(params.id),
    env.DB.prepare("SELECT class_a_ops FROM usage_counters WHERE month = ?").bind(month),
    env.DB.prepare(
      `SELECT
         (SELECT COALESCE(SUM(size_bytes), 0) FROM backups WHERE status IN ('PENDING', 'COMMITTED', 'DELETING'))
         + (SELECT COALESCE(SUM(size_bytes), 0) FROM r2_cleanup_queue WHERE r2_key NOT IN (SELECT r2_key FROM backups)) AS total_bytes`,
    ),
    env.DB.prepare("SELECT COUNT(*) AS pending_count FROM backups WHERE status = 'PENDING'"),
  ]);

  if (diag[0]?.results?.[0]) {
    return { ok: false, status: 409, reason: "Backup ID already exists" };
  }

  const classAOps = Number((diag[1]?.results?.[0] as { class_a_ops?: number } | undefined)?.class_a_ops ?? 0);
  if (classAOps >= MAX_MONTHLY_CLASS_A_OPS) {
    return { ok: false, status: 429, reason: "Monthly Class A free-tier safety cap reached (50,000)" };
  }

  const totalBytes = Number((diag[2]?.results?.[0] as { total_bytes?: number } | undefined)?.total_bytes ?? 0);
  if (totalBytes + params.sizeBytes > MAX_TOTAL_STORED_BYTES) {
    return { ok: false, status: 507, reason: "Storage free-tier safety cap reached (500 MB)" };
  }

  const pendingCount = Number((diag[3]?.results?.[0] as { pending_count?: number } | undefined)?.pending_count ?? 0);
  if (pendingCount >= MAX_CONCURRENT_PENDING) {
    return { ok: false, status: 429, reason: "Too many concurrent pending uploads" };
  }

  return { ok: false, status: 429, reason: "Upload admission rejected by safety guard" };
}

/**
 * Atomically reserves one R2 Class B read operation before touching R2.
 */
export async function reserveClassB(env: Env, nowMs: number): Promise<boolean> {
  const month = utcMonthKey(nowMs);
  const results = await env.DB.batch([
    env.DB.prepare(
      `INSERT OR IGNORE INTO usage_counters (month, class_a_ops, class_b_ops, delete_ops, updated_at_ms)
       VALUES (?, 0, 0, 0, ?)`,
    ).bind(month, nowMs),
    env.DB.prepare(
      `UPDATE usage_counters
       SET class_b_ops = class_b_ops + 1, updated_at_ms = ?
       WHERE month = ? AND class_b_ops < ?`,
    ).bind(nowMs, month, MAX_MONTHLY_CLASS_B_OPS),
  ]);
  return (results[1]?.meta?.changes ?? 0) === 1;
}

export async function recordDeleteOps(env: Env, count: number, nowMs: number): Promise<void> {
  if (count <= 0) return;
  const month = utcMonthKey(nowMs);
  await env.DB.batch([
    env.DB.prepare(
      `INSERT OR IGNORE INTO usage_counters (month, class_a_ops, class_b_ops, delete_ops, updated_at_ms)
       VALUES (?, 0, 0, 0, ?)`,
    ).bind(month, nowMs),
    env.DB.prepare(
      `UPDATE usage_counters
       SET delete_ops = delete_ops + ?, updated_at_ms = ?
       WHERE month = ?`,
    ).bind(count, nowMs, month),
  ]);
}

/**
 * Safely aborts a single upload attempt identified by its unique `r2Key`.
 * - Fences D1 updates strictly on `(id, r2_key, status = 'PENDING')` so it can NEVER
 *   affect a newer replacement upload for the same `id`.
 * - If `(id, r2_key)` is ALREADY `COMMITTED` (e.g., ambiguous D1 commit timeout), returns
 *   `{ alreadyCommitted: true }` immediately and NEVER deletes the live committed R2 object!
 * - Attempts `R2.delete(r2Key)` for this attempt's own unique key.
 * - If `R2.delete(r2Key)` fails and our row was ALREADY swept (`changes === 0`), durably
 *   enqueues `(r2Key, sizeBytes, sweep_after_ms = 0)` into `r2_cleanup_queue`.
 */
export async function abortPendingUpload(
  env: Env,
  id: string,
  r2Key: string,
  sizeBytes: number,
  nowMs: number,
): Promise<{ alreadyCommitted: boolean }> {
  const markRes = await env.DB.prepare(
    "UPDATE backups SET status = 'DELETING' WHERE id = ? AND r2_key = ? AND status = 'PENDING'",
  )
    .bind(id, r2Key)
    .run();

  const rowExistsInBackups = (markRes.meta?.changes ?? 0) === 1;

  if (!rowExistsInBackups) {
    // Guard against ambiguous commit timeout: NEVER delete if this exact attempt already committed!
    const current = await env.DB.prepare(
      "SELECT status FROM backups WHERE id = ? AND r2_key = ?",
    )
      .bind(id, r2Key)
      .first<{ status: string }>();

    if (current?.status === "COMMITTED") {
      return { alreadyCommitted: true };
    }
  }

  try {
    await env.BACKUPS_BUCKET.delete(r2Key);
  } catch {
    if (!rowExistsInBackups) {
      await env.DB.prepare(
        `INSERT INTO r2_cleanup_queue (r2_key, size_bytes, created_at_ms, sweep_after_ms)
         VALUES (?, ?, ?, 0)
         ON CONFLICT(r2_key) DO UPDATE SET sweep_after_ms = 0`,
      )
        .bind(r2Key, sizeBytes, nowMs)
        .run();
    }
    return { alreadyCommitted: false };
  }

  await recordDeleteOps(env, 1, nowMs);
  if (rowExistsInBackups) {
    await env.DB.prepare("DELETE FROM backups WHERE id = ? AND r2_key = ? AND status = 'DELETING'")
      .bind(id, r2Key)
      .run();
  } else {
    // Writer itself finished and confirmed R2 deletion -> clear any grace-window tombstone immediately
    await env.DB.prepare("DELETE FROM r2_cleanup_queue WHERE r2_key = ?").bind(r2Key).run();
  }
  return { alreadyCommitted: false };
}

/**
 * Sweeps DELETING backup rows, expired PENDING leases, AND ready r2_cleanup_queue tombstones
 * using batched R2.delete() calls (respecting Workers Free 50-subrequest limit).
 * - Only deletes D1 records AFTER R2 confirms deletion.
 * - For expired PENDING sweeps, enqueues a second-pass grace-window tombstone
 *   (`sweep_after_ms = nowMs + PENDING_LEASE_MS`) so even a zombie isolate that finishes
 *   R2.put() after the first sweep and dies immediately is guaranteed to be cleaned up
 *   and remains counted against the 500 MB storage cap during the grace window.
 */
export async function sweepStaleAndDeleting(env: Env, nowMs: number): Promise<number> {
  let sweptTotal = 0;

  // 1. Sweep backups table (DELETING or expired PENDING)
  const { results } = await env.DB.prepare(
    `SELECT id, r2_key, status, size_bytes FROM backups
     WHERE status = 'DELETING'
        OR (status = 'PENDING' AND lease_expires_at_ms < ?)
     ORDER BY created_at_ms ASC
     LIMIT ?`,
  )
    .bind(nowMs, CLEANUP_BATCH_LIMIT)
    .all<Pick<BackupRow, "id" | "r2_key" | "status" | "size_bytes">>();

  if (results && results.length > 0) {
    // Transition expired PENDING rows to DELETING AND persist their grace tombstones
    // atomically in the SAME batch so cleanup provenance is never lost even if R2.delete fails!
    const transitionStmts: D1PreparedStatement[] = [];
    for (const row of results) {
      transitionStmts.push(
        env.DB.prepare(
          `UPDATE backups SET status = 'DELETING'
           WHERE id = ? AND r2_key = ?
             AND (status = 'DELETING' OR (status = 'PENDING' AND lease_expires_at_ms < ?))`,
        ).bind(row.id, row.r2_key, nowMs),
      );
      if (row.status === "PENDING") {
        transitionStmts.push(
          env.DB.prepare(
            `INSERT OR IGNORE INTO r2_cleanup_queue (r2_key, size_bytes, created_at_ms, sweep_after_ms)
             SELECT ?, ?, ?, ?
             WHERE EXISTS (SELECT 1 FROM backups WHERE id = ? AND r2_key = ? AND status = 'DELETING')`,
          ).bind(row.r2_key, row.size_bytes, nowMs, nowMs + GRACE_TOMBSTONE_MS, row.id, row.r2_key),
        );
      }
    }
    await env.DB.batch(transitionStmts);

    // Re-select only exact (id, r2_key) pairs definitively in DELETING state
    const placeholders = results.map(() => "?").join(", ");
    const keysParam = results.map((r) => r.r2_key);
    const confirmed = await env.DB.prepare(
      `SELECT id, r2_key, size_bytes FROM backups WHERE status = 'DELETING' AND r2_key IN (${placeholders})`,
    )
      .bind(...keysParam)
      .all<Pick<BackupRow, "id" | "r2_key" | "size_bytes">>();

    const toDelete = confirmed.results ?? [];
    if (toDelete.length > 0) {
      const keys = toDelete.map((r) => r.r2_key);
      await env.BACKUPS_BUCKET.delete(keys);
      await recordDeleteOps(env, keys.length, nowMs);

      const finalStmts = toDelete.map((r) =>
        env.DB.prepare("DELETE FROM backups WHERE id = ? AND r2_key = ? AND status = 'DELETING'").bind(
          r.id,
          r.r2_key,
        ),
      );
      await env.DB.batch(finalStmts);
      sweptTotal += toDelete.length;
    }
  }

  // 2. Sweep ready r2_cleanup_queue tombstones (sweep_after_ms <= nowMs)
  const queueRes = await env.DB.prepare(
    `SELECT r2_key FROM r2_cleanup_queue
     WHERE sweep_after_ms <= ?
     ORDER BY sweep_after_ms ASC, created_at_ms ASC
     LIMIT ?`,
  )
    .bind(nowMs, CLEANUP_BATCH_LIMIT)
    .all<{ r2_key: string }>();

  const queuedKeys = (queueRes.results ?? []).map((r) => r.r2_key);
  if (queuedKeys.length > 0) {
    await env.BACKUPS_BUCKET.delete(queuedKeys);
    await recordDeleteOps(env, queuedKeys.length, nowMs);

    const delQueueStmts = queuedKeys.map((k) =>
      env.DB.prepare("DELETE FROM r2_cleanup_queue WHERE r2_key = ?").bind(k),
    );
    await env.DB.batch(delQueueStmts);
    sweptTotal += queuedKeys.length;
  }

  return sweptTotal;
}

/**
 * Atomically marks all COMMITTED snapshots outside the global newest MAX_RETAINED_SNAPSHOTS
 * (ordered consistently by committed_at_ms DESC, created_at_ms DESC, id DESC) as DELETING
 * in a SINGLE SQLite statement, then sweeps them in one batched R2.delete().
 * Safe under concurrent commits — never over-prunes below MAX_RETAINED_SNAPSHOTS.
 */
export async function pruneExcessCommittedSnapshots(env: Env, nowMs: number): Promise<number> {
  const markRes = await env.DB.prepare(
    `UPDATE backups
     SET status = 'DELETING'
     WHERE status = 'COMMITTED'
       AND id NOT IN (
         SELECT id FROM backups
         WHERE status = 'COMMITTED'
         ORDER BY committed_at_ms DESC, created_at_ms DESC, id DESC
         LIMIT ?
       )`,
  )
    .bind(MAX_RETAINED_SNAPSHOTS)
    .run();

  const marked = markRes.meta?.changes ?? 0;
  if (marked === 0) return 0;

  return await sweepStaleAndDeleting(env, nowMs);
}

export async function getApplicationUsage(env: Env, nowMs: number) {
  const month = utcMonthKey(nowMs);
  const [counterRes, storageRes, queueRes] = await env.DB.batch([
    env.DB.prepare(
      "SELECT month, class_a_ops, class_b_ops, delete_ops, updated_at_ms FROM usage_counters WHERE month = ?",
    ).bind(month),
    env.DB.prepare(
      `SELECT
         COALESCE(SUM(CASE WHEN status IN ('PENDING', 'COMMITTED', 'DELETING') THEN size_bytes ELSE 0 END), 0) AS backups_reserved_bytes,
         COALESCE(SUM(CASE WHEN status = 'COMMITTED' THEN size_bytes ELSE 0 END), 0) AS committed_bytes,
         COALESCE(SUM(CASE WHEN status = 'COMMITTED' THEN 1 ELSE 0 END), 0) AS committed_count,
         COALESCE(SUM(CASE WHEN status = 'PENDING' THEN 1 ELSE 0 END), 0) AS pending_count,
         COALESCE(SUM(CASE WHEN status = 'DELETING' THEN 1 ELSE 0 END), 0) AS deleting_count
       FROM backups`,
    ),
    env.DB.prepare(
      `SELECT
         COALESCE(SUM(size_bytes), 0) AS queue_bytes,
         COUNT(*) AS queue_count
       FROM r2_cleanup_queue
       WHERE r2_key NOT IN (SELECT r2_key FROM backups)`,
    ),
  ]);

  const counter = counterRes?.results?.[0] as UsageCounterRow | undefined;
  const stats =
    (storageRes?.results?.[0] as
      | {
          backups_reserved_bytes?: number;
          committed_bytes?: number;
          committed_count?: number;
          pending_count?: number;
          deleting_count?: number;
        }
      | undefined) ?? {};
  const queueStats =
    (queueRes?.results?.[0] as { queue_bytes?: number; queue_count?: number } | undefined) ?? {};

  const reservedBytes = Number(stats.backups_reserved_bytes ?? 0) + Number(queueStats.queue_bytes ?? 0);

  return {
    scope: "nagare_application_quota",
    note: "Application-enforced 5% free-tier ceilings; not authoritative account-wide Cloudflare billing.",
    month,
    classA: {
      used: Number(counter?.class_a_ops ?? 0),
      cap: MAX_MONTHLY_CLASS_A_OPS,
      freeTierReference: 1_000_000,
    },
    classB: {
      used: Number(counter?.class_b_ops ?? 0),
      cap: MAX_MONTHLY_CLASS_B_OPS,
      freeTierReference: 10_000_000,
    },
    deleteOps: Number(counter?.delete_ops ?? 0),
    storageBytes: {
      reserved: reservedBytes,
      committed: Number(stats.committed_bytes ?? 0),
      cap: MAX_TOTAL_STORED_BYTES,
      maxSingleEnvelope: MAX_BACKUP_BYTES,
      freeTierReference: 10_000_000_000,
    },
    snapshots: {
      committed: Number(stats.committed_count ?? 0),
      pending: Number(stats.pending_count ?? 0),
      deleting: Number(stats.deleting_count ?? 0) + Number(queueStats.queue_count ?? 0),
      retentionLimit: MAX_RETAINED_SNAPSHOTS,
    },
  };
}
