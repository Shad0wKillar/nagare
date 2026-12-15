import { authenticateRequest } from "./auth.js";
import {
  MAX_BACKUP_BYTES,
  abortPendingUpload,
  getApplicationUsage,
  pruneExcessCommittedSnapshots,
  recordDeleteOps,
  reserveClassAAndStorage,
  reserveClassB,
  sweepStaleAndDeleting,
} from "./quota.js";
import type { BackupRow, Env } from "./types.js";

const UUID_REGEX = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
const HEX_64_REGEX = /^[0-9a-f]{64}$/;
const BASE10_INT_REGEX = /^[0-9]+$/;
const FORMAT_VERSION = "nagare_enc_v1";
const PUT_WRITE_TIMEOUT_MS = 120_000; // Hard 2-minute writer bound (<< 15m lease << 60m grace tombstone)

class StreamLengthError extends Error {
  constructor(message: string) {
    super(message);
    this.name = "StreamLengthError";
  }
}

function jsonResponse(body: unknown, status = 200, extraHeaders?: Record<string, string>): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: {
      "Content-Type": "application/json; charset=utf-8",
      "Cache-Control": "no-store",
      "X-Content-Type-Options": "nosniff",
      ...extraHeaders,
    },
  });
}

/**
 * Generates an attempt-unique R2 key so a late/stalled upload can NEVER overwrite
 * or delete a newer replacement upload for the same backup ID.
 */
function buildAttemptR2Key(backupId: string): string {
  return `backups/v1/${backupId}/${crypto.randomUUID()}.nagare.enc`;
}

function parseNonNegIntHeader(request: Request, name: string, min = 0): number | null {
  const raw = request.headers.get(name)?.trim();
  if (!raw || !BASE10_INT_REGEX.test(raw)) return null;
  const val = Number(raw);
  if (!Number.isSafeInteger(val) || val < min) return null;
  return val;
}

/**
 * Enforces exact byte length on the request body stream without buffering the whole
 * payload into RAM or burning JS CPU. Uses Workers' native FixedLengthStream when
 * available, with a strict TransformStream fallback for Vitest/Node unit tests.
 */
function createExactLengthStream(
  source: ReadableStream<Uint8Array>,
  expectedBytes: number,
): ReadableStream<Uint8Array> {
  const FixedStreamCtor = (globalThis as unknown as {
    FixedLengthStream?: new (expectedLength: number) => TransformStream<Uint8Array, Uint8Array>;
  }).FixedLengthStream;

  if (typeof FixedStreamCtor === "function") {
    return source.pipeThrough(new FixedStreamCtor(expectedBytes));
  }

  let seen = 0;
  return source.pipeThrough(
    new TransformStream<Uint8Array, Uint8Array>({
      transform(chunk, controller) {
        seen += chunk.byteLength;
        if (seen > expectedBytes) {
          controller.error(
            new StreamLengthError(`Body exceeded declared Content-Length (${expectedBytes})`),
          );
          return;
        }
        controller.enqueue(chunk);
      },
      flush(controller) {
        if (seen !== expectedBytes) {
          controller.error(
            new StreamLengthError(
              `Body shorter than declared Content-Length (${seen} != ${expectedBytes})`,
            ),
          );
        }
      },
    }),
  );
}

/**
 * Distinguishes client payload integrity/length failures (422, non-retryable) from
 * transient R2/transport errors (502, retryable).
 */
function isClientPayloadMismatchError(err: unknown): boolean {
  if (err instanceof StreamLengthError) return true;
  if (!(err instanceof Error)) return false;
  const msg = err.message;
  // Cloudflare R2 native sha256 mismatch error
  if (/checksum|sha-?256|md5|digest.*mismatch|provided.*hash/i.test(msg)) return true;
  // Cloudflare Workers FixedLengthStream TypeError on truncated or oversized body
  if (
    err instanceof TypeError &&
    /premature|expected.*bytes|too many bytes|fixed.*length|written.*bytes|closed before/i.test(msg)
  ) {
    return true;
  }
  return false;
}

async function handleListBackups(env: Env): Promise<Response> {
  const { results } = await env.DB.prepare(
    `SELECT id, device_id, size_bytes, content_hmac, ciphertext_sha256,
            schema_version, format_version, txn_count, account_count,
            created_at_ms, committed_at_ms
     FROM backups
     WHERE status = 'COMMITTED'
     ORDER BY committed_at_ms DESC, created_at_ms DESC, id DESC
     LIMIT 50`,
  ).all<Omit<BackupRow, "r2_key" | "status" | "lease_expires_at_ms">>();

  return jsonResponse({ backups: results ?? [] });
}

async function handlePutBackup(
  request: Request,
  env: Env,
  backupId: string,
  deviceId: string,
  nowMs: number,
): Promise<Response> {
  const contentType = request.headers.get("Content-Type")?.split(";")[0]?.trim().toLowerCase();
  if (contentType !== "application/octet-stream") {
    return jsonResponse({ error: "Content-Type must be application/octet-stream" }, 415);
  }

  const format = request.headers.get("X-Nagare-Format")?.trim();
  if (format !== FORMAT_VERSION) {
    return jsonResponse({ error: `X-Nagare-Format must be ${FORMAT_VERSION}` }, 400);
  }

  const transferEncoding = request.headers.get("Transfer-Encoding")?.trim();
  if (transferEncoding) {
    return jsonResponse({ error: "Transfer-Encoding is not allowed; send exact Content-Length" }, 411);
  }

  const contentLength = parseNonNegIntHeader(request, "Content-Length", 1);
  if (contentLength === null) {
    return jsonResponse({ error: "Valid positive integer Content-Length header is required" }, 411);
  }
  if (contentLength > MAX_BACKUP_BYTES) {
    return jsonResponse(
      { error: `Encrypted envelope exceeds max allowed size (${MAX_BACKUP_BYTES} bytes)` },
      413,
    );
  }

  const ciphertextSha256 = request.headers.get("X-Nagare-Ciphertext-Sha256")?.trim().toLowerCase();
  if (!ciphertextSha256 || !HEX_64_REGEX.test(ciphertextSha256)) {
    return jsonResponse({ error: "X-Nagare-Ciphertext-Sha256 must be 64 lowercase hex chars" }, 400);
  }

  const contentHmac = request.headers.get("X-Nagare-Content-Hmac")?.trim().toLowerCase();
  if (!contentHmac || !HEX_64_REGEX.test(contentHmac)) {
    return jsonResponse({ error: "X-Nagare-Content-Hmac must be 64 lowercase hex chars" }, 400);
  }

  const schemaVersion = parseNonNegIntHeader(request, "X-Nagare-Schema-Version", 1);
  const txnCount = parseNonNegIntHeader(request, "X-Nagare-Txn-Count", 0);
  const accountCount = parseNonNegIntHeader(request, "X-Nagare-Account-Count", 0);
  if (schemaVersion === null || txnCount === null || accountCount === null) {
    return jsonResponse(
      {
        error:
          "Valid integer X-Nagare-Schema-Version, X-Nagare-Txn-Count, and X-Nagare-Account-Count headers are required",
      },
      400,
    );
  }

  if (!request.body) {
    return jsonResponse({ error: "Request body is required" }, 400);
  }

  // 1. Idempotency & immutability check before any R2 op
  let existing = await env.DB.prepare(
    `SELECT id, device_id, r2_key, status, size_bytes, content_hmac, ciphertext_sha256,
            schema_version, format_version, txn_count, account_count,
            lease_expires_at_ms, created_at_ms, committed_at_ms
     FROM backups WHERE id = ?`,
  )
    .bind(backupId)
    .first<BackupRow>();

  // If the same ID is stuck in DELETING or an expired PENDING lease, sweep so retry self-heals
  if (
    existing &&
    (existing.status === "DELETING" ||
      (existing.status === "PENDING" && existing.lease_expires_at_ms < nowMs))
  ) {
    try {
      await sweepStaleAndDeleting(env, nowMs);
    } catch {
      // Non-fatal; re-query below will fail closed with 409 if still present
    }
    existing = await env.DB.prepare(
      `SELECT id, device_id, r2_key, status, size_bytes, content_hmac, ciphertext_sha256,
              schema_version, format_version, txn_count, account_count,
              lease_expires_at_ms, created_at_ms, committed_at_ms
       FROM backups WHERE id = ?`,
    )
      .bind(backupId)
      .first<BackupRow>();
  }

  if (existing) {
    if (
      existing.status === "COMMITTED" &&
      existing.ciphertext_sha256 === ciphertextSha256 &&
      existing.size_bytes === contentLength &&
      existing.content_hmac === contentHmac
    ) {
      return jsonResponse(
        {
          ok: true,
          idempotent: true,
          backup: {
            id: existing.id,
            size_bytes: existing.size_bytes,
            ciphertext_sha256: existing.ciphertext_sha256,
            content_hmac: existing.content_hmac,
            committed_at_ms: existing.committed_at_ms,
          },
        },
        200,
      );
    }
    return jsonResponse(
      { error: "Backup ID already exists with different metadata or active state" },
      409,
    );
  }

  // 2. Best-effort pre-flight sweep to reclaim storage from unrelated expired/deleting rows
  try {
    await sweepStaleAndDeleting(env, nowMs);
  } catch {
    // Safe: unswept rows stay counted in the 500 MB storage cap
  }

  // 3. Atomic admission with per-attempt unique r2_key
  const r2Key = buildAttemptR2Key(backupId);
  const reservation = await reserveClassAAndStorage(env, {
    id: backupId,
    deviceId,
    r2Key,
    sizeBytes: contentLength,
    contentHmac,
    ciphertextSha256,
    schemaVersion,
    txnCount,
    accountCount,
    nowMs,
  });

  if (!reservation.ok) {
    return jsonResponse({ error: reservation.reason }, reservation.status);
  }

  // 4. Stream exact declared bytes straight to R2 Standard with native SHA-256 verification
  //    and a hard 120s writer lifetime timeout (well below 15m lease and 60m grace window).
  let putObj: R2Object | null = null;
  let putTimer: ReturnType<typeof setTimeout> | undefined;
  try {
    const exactStream = createExactLengthStream(request.body, contentLength);
    const putPromise = env.BACKUPS_BUCKET.put(r2Key, exactStream, {
      sha256: ciphertextSha256,
      storageClass: "Standard",
      httpMetadata: {
        contentType: "application/octet-stream",
      },
      customMetadata: {
        format: FORMAT_VERSION,
        schemaVersion: String(schemaVersion),
      },
    });
    const timeoutPromise = new Promise<never>((_, reject) => {
      putTimer = setTimeout(() => {
        void exactStream.cancel("Upload timed out").catch(() => undefined);
        reject(new Error("Storage write timed out"));
      }, PUT_WRITE_TIMEOUT_MS);
    });
    putObj = await Promise.race([putPromise, timeoutPromise]);
  } catch (err) {
    if (putTimer !== undefined) clearTimeout(putTimer);
    await abortPendingUpload(env, backupId, r2Key, contentLength, nowMs);
    const isClientMismatch = isClientPayloadMismatchError(err);
    return jsonResponse(
      {
        error: isClientMismatch
          ? "Upload body failed length or SHA-256 verification"
          : "Storage write failed",
      },
      isClientMismatch ? 422 : 502,
    );
  }
  if (putTimer !== undefined) clearTimeout(putTimer);

  if (!putObj || putObj.size !== contentLength) {
    await abortPendingUpload(env, backupId, r2Key, contentLength, nowMs);
    return jsonResponse({ error: "Uploaded size mismatch" }, 422);
  }

  // 5. Commit metadata fenced strictly on exact (id, r2_key, status = 'PENDING')
  const commitNow = Date.now();
  let commitChanges = 0;
  try {
    const commitRes = await env.DB.prepare(
      `UPDATE backups
       SET status = 'COMMITTED', committed_at_ms = ?, size_bytes = ?
       WHERE id = ? AND r2_key = ? AND status = 'PENDING'`,
    )
      .bind(commitNow, putObj.size, backupId, r2Key)
      .run();
    commitChanges = commitRes.meta?.changes ?? 0;
  } catch {
    let alreadyCommitted = false;
    try {
      const abortRes = await abortPendingUpload(env, backupId, r2Key, contentLength, commitNow);
      alreadyCommitted = abortRes.alreadyCommitted;
    } catch {
      // PENDING lease or cleanup queue will be swept by scheduled cron; never delete blindly
    }
    if (alreadyCommitted) {
      // Ambiguous commit actually persisted on D1; preserve live blob & return 201!
      let pruned = 0;
      try {
        pruned = await pruneExcessCommittedSnapshots(env, commitNow);
      } catch {
        // Reconciled by cron
      }
      return jsonResponse(
        {
          ok: true,
          pruned,
          backup: {
            id: backupId,
            size_bytes: putObj.size,
            ciphertext_sha256: ciphertextSha256,
            content_hmac: contentHmac,
            committed_at_ms: commitNow,
          },
        },
        201,
      );
    }
    return jsonResponse({ error: "Metadata commit failed" }, 503);
  }

  if (commitChanges !== 1) {
    await abortPendingUpload(env, backupId, r2Key, contentLength, commitNow);
    return jsonResponse({ error: "Upload lease expired before commit" }, 409);
  }

  // 6. Best-effort atomic retention prune (scheduled cron also runs this to guarantee convergence)
  let pruned = 0;
  try {
    pruned = await pruneExcessCommittedSnapshots(env, commitNow);
  } catch {
    // Already committed safely; scheduled cron reconciles excess snapshots
  }

  return jsonResponse(
    {
      ok: true,
      pruned,
      backup: {
        id: backupId,
        size_bytes: putObj.size,
        ciphertext_sha256: ciphertextSha256,
        content_hmac: contentHmac,
        committed_at_ms: commitNow,
      },
    },
    201,
  );
}

async function handleGetBackup(env: Env, backupId: string, nowMs: number): Promise<Response> {
  const row = await env.DB.prepare(
    `SELECT id, r2_key, size_bytes, content_hmac, ciphertext_sha256, format_version, schema_version
     FROM backups WHERE id = ? AND status = 'COMMITTED'`,
  )
    .bind(backupId)
    .first<
      Pick<
        BackupRow,
        | "id"
        | "r2_key"
        | "size_bytes"
        | "content_hmac"
        | "ciphertext_sha256"
        | "format_version"
        | "schema_version"
      >
    >();

  if (!row) {
    return jsonResponse({ error: "Backup not found" }, 404);
  }

  const allowed = await reserveClassB(env, nowMs);
  if (!allowed) {
    return jsonResponse({ error: "Monthly Class B free-tier safety cap reached (500,000)" }, 429);
  }

  const obj = await env.BACKUPS_BUCKET.get(row.r2_key);
  if (!obj || !obj.body) {
    return jsonResponse({ error: "Backup blob missing in storage" }, 404);
  }

  return new Response(obj.body, {
    status: 200,
    headers: {
      "Content-Type": "application/octet-stream",
      "Content-Length": String(obj.size),
      "Cache-Control": "no-store",
      "X-Content-Type-Options": "nosniff",
      "X-Nagare-Format": row.format_version,
      "X-Nagare-Ciphertext-Sha256": row.ciphertext_sha256,
      "X-Nagare-Content-Hmac": row.content_hmac,
      "X-Nagare-Schema-Version": String(row.schema_version),
    },
  });
}

async function handleDeleteBackup(env: Env, backupId: string, nowMs: number): Promise<Response> {
  const row = await env.DB.prepare(
    "SELECT id, r2_key, status FROM backups WHERE id = ?",
  )
    .bind(backupId)
    .first<Pick<BackupRow, "id" | "r2_key" | "status">>();

  if (!row || row.status !== "COMMITTED") {
    return jsonResponse({ error: "Backup not found" }, 404);
  }

  const markRes = await env.DB.prepare(
    "UPDATE backups SET status = 'DELETING' WHERE id = ? AND r2_key = ? AND status = 'COMMITTED'",
  )
    .bind(backupId, row.r2_key)
    .run();

  if ((markRes.meta?.changes ?? 0) !== 1) {
    return jsonResponse({ error: "Backup state changed concurrently" }, 409);
  }

  try {
    await env.BACKUPS_BUCKET.delete(row.r2_key);
  } catch {
    return jsonResponse(
      { error: "Storage delete failed; scheduled for retry cleanup" },
      502,
    );
  }

  await recordDeleteOps(env, 1, nowMs);
  await env.DB.prepare("DELETE FROM backups WHERE id = ? AND r2_key = ? AND status = 'DELETING'")
    .bind(backupId, row.r2_key)
    .run();

  return jsonResponse({ ok: true, deleted: backupId }, 200);
}

export default {
  async fetch(request: Request, env: Env): Promise<Response> {
    const url = new URL(request.url);
    const rawPath = url.pathname;

    // Reject encoded path separators, encoded dots, or traversal attempts immediately
    if (/%2f|%5c|%2e|\.\./i.test(request.url)) {
      return jsonResponse({ error: "Invalid request path" }, 400);
    }

    // Public zero-cost liveness probe (0 D1 ops, 0 R2 ops)
    if (request.method === "GET" && rawPath === "/v1/health") {
      return jsonResponse({
        ok: true,
        service: "nagare-sync-worker",
        format: FORMAT_VERSION,
      });
    }

    const nowMs = Date.now();
    const auth = await authenticateRequest(request, env, nowMs);
    if (!auth.ok) {
      return jsonResponse({ error: auth.error }, auth.status);
    }

    try {
      if (request.method === "GET" && rawPath === "/v1/usage") {
        const usage = await getApplicationUsage(env, nowMs);
        return jsonResponse(usage);
      }

      if (request.method === "GET" && rawPath === "/v1/backups") {
        return await handleListBackups(env);
      }

      if (rawPath.startsWith("/v1/backups/")) {
        const backupId = rawPath.slice("/v1/backups/".length);
        if (!UUID_REGEX.test(backupId)) {
          return jsonResponse({ error: "Backup ID must be a lowercase UUID" }, 400);
        }

        if (request.method === "PUT") {
          return await handlePutBackup(request, env, backupId, auth.deviceId, nowMs);
        }
        if (request.method === "GET") {
          return await handleGetBackup(env, backupId, nowMs);
        }
        if (request.method === "DELETE") {
          return await handleDeleteBackup(env, backupId, nowMs);
        }
        return jsonResponse({ error: "Method not allowed" }, 405, {
          Allow: "GET, PUT, DELETE",
        });
      }

      return jsonResponse({ error: "Not found" }, 404);
    } catch {
      // Fail closed on any D1 or runtime error — never leak internal stack traces
      return jsonResponse({ error: "Internal storage service error" }, 503);
    }
  },

  async scheduled(_controller: ScheduledController, env: Env): Promise<void> {
    const nowMs = Date.now();
    // Isolate pruning and sweeping so a transient error in one never blocks the other
    try {
      await pruneExcessCommittedSnapshots(env, nowMs);
    } catch {
      // Next cron run retries retention
    }
    try {
      await sweepStaleAndDeleting(env, nowMs);
    } catch {
      // Next cron run retries cleanup
    }
  },
};
