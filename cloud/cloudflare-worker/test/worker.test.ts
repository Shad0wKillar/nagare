import { readFileSync } from "node:fs";
import { createHash } from "node:crypto";
import { DatabaseSync } from "node:sqlite";
import { fileURLToPath } from "node:url";
import { describe, expect, it } from "vitest";
import worker from "../src/index.js";
import {
  GRACE_TOMBSTONE_MS,
  MAX_BACKUP_BYTES,
  MAX_CONCURRENT_PENDING,
  MAX_MONTHLY_CLASS_A_OPS,
  MAX_MONTHLY_CLASS_B_OPS,
  MAX_RETAINED_SNAPSHOTS,
  MAX_TOTAL_STORED_BYTES,
  PENDING_LEASE_MS,
  pruneExcessCommittedSnapshots,
  sweepStaleAndDeleting,
  utcMonthKey,
} from "../src/quota.js";
import type { Env } from "../src/types.js";

const MIGRATION_SQL = readFileSync(
  fileURLToPath(new URL("../migrations/0001_init.sql", import.meta.url).href),
  "utf8",
);
const TEST_TOKEN = "nagare_test_token_0123456789abcdef0123456789abcdef";
const TEST_TOKEN_SHA256 = createHash("sha256").update(TEST_TOKEN).digest("hex");

function sha256Hex(data: Uint8Array | string): string {
  return createHash("sha256").update(data).digest("hex");
}

function makeUuid(n: number): string {
  const hex = n.toString(16).padStart(12, "0");
  return `00000000-0000-4000-8000-${hex}`;
}

/**
 * Real SQLite-backed D1Database adapter using Node 24's built-in `node:sqlite`,
 * executing real CHECK constraints, UNIQUE indexes, and atomic `db.batch()` transactions.
 */
class SqliteD1Database {
  public readonly sqlite = new DatabaseSync(":memory:");
  public failNextCommit: false | "before_write" | "after_write" = false;

  constructor() {
    this.sqlite.exec(MIGRATION_SQL);
  }

  prepare(query: string) {
    const sqlite = this.sqlite;
    const self = this;
    const makeStmt = (bound: unknown[]) => ({
      bind(...values: unknown[]) {
        return makeStmt(values);
      },
      async first<T = unknown>() {
        const stmt = sqlite.prepare(query);
        const row = stmt.get(...(bound as never[]));
        return (row ?? null) as T | null;
      },
      async all<T = unknown>() {
        const stmt = sqlite.prepare(query);
        const rows = stmt.all(...(bound as never[]));
        return { success: true, results: rows as T[], meta: { changes: 0 } };
      },
      async run() {
        if (self.failNextCommit === "before_write" && query.includes("SET status = 'COMMITTED'")) {
          self.failNextCommit = false;
          throw new Error("Simulated D1 commit failure before write");
        }
        const stmt = sqlite.prepare(query);
        const info = stmt.run(...(bound as never[]));
        if (self.failNextCommit === "after_write" && query.includes("SET status = 'COMMITTED'")) {
          self.failNextCommit = false;
          throw new Error("Simulated ambiguous D1 commit timeout AFTER write persisted");
        }
        return { success: true, results: [], meta: { changes: Number(info.changes) } };
      },
      _executeSync() {
        const trimmed = query.trim().toUpperCase();
        const stmt = sqlite.prepare(query);
        if (trimmed.startsWith("SELECT")) {
          const rows = stmt.all(...(bound as never[]));
          return { success: true, results: rows, meta: { changes: 0 } };
        }
        const info = stmt.run(...(bound as never[]));
        return { success: true, results: [], meta: { changes: Number(info.changes) } };
      },
    });
    return makeStmt([]);
  }

  async batch(statements: Array<{ _executeSync(): unknown }>) {
    this.sqlite.exec("BEGIN IMMEDIATE");
    try {
      const out = statements.map((s) => s._executeSync());
      this.sqlite.exec("COMMIT");
      return out;
    } catch (err) {
      this.sqlite.exec("ROLLBACK");
      throw err;
    }
  }
}

/**
 * Strict in-memory R2Bucket test harness enforcing storageClass === "Standard",
 * native sha256 validation on put(), pause hooks for concurrency interleavings, and fault injection.
 */
class FakeR2Bucket {
  public readonly objects = new Map<string, { bytes: Uint8Array; storageClass: string }>();
  public putCalls = 0;
  public getCalls = 0;
  public deleteCalls = 0;
  public failNextPut: "throw" | "write_then_throw" | "fixed_length_type_error" | null = null;
  public failNextDelete = false;
  public onPutHook: ((key: string) => Promise<void>) | null = null;

  async put(
    key: string,
    value: ReadableStream<Uint8Array> | Uint8Array | ArrayBuffer,
    options?: R2PutOptions,
  ) {
    this.putCalls += 1;
    if (options?.storageClass !== "Standard") {
      throw new Error(`Expected storageClass Standard, got ${String(options?.storageClass)}`);
    }

    if (this.onPutHook) {
      const hook = this.onPutHook;
      this.onPutHook = null;
      await hook(key);
    }

    if (this.failNextPut === "fixed_length_type_error") {
      this.failNextPut = null;
      throw new TypeError("WritableStream was closed before expected bytes were written");
    }

    let bytes: Uint8Array;
    if (value instanceof Uint8Array) {
      bytes = value;
    } else if (value instanceof ArrayBuffer) {
      bytes = new Uint8Array(value);
    } else {
      const reader = value.getReader();
      const chunks: Uint8Array[] = [];
      let total = 0;
      while (true) {
        const { done, value: chunk } = await reader.read();
        if (done) break;
        chunks.push(chunk);
        total += chunk.byteLength;
      }
      bytes = new Uint8Array(total);
      let offset = 0;
      for (const c of chunks) {
        bytes.set(c, offset);
        offset += c.byteLength;
      }
    }

    if (options?.sha256) {
      const expected =
        typeof options.sha256 === "string"
          ? options.sha256.toLowerCase()
          : Buffer.from(
              options.sha256 instanceof ArrayBuffer
                ? new Uint8Array(options.sha256)
                : new Uint8Array(options.sha256.buffer, options.sha256.byteOffset, options.sha256.byteLength),
            ).toString("hex");
      const actual = sha256Hex(bytes);
      if (actual !== expected) {
        throw new Error(`R2 checksum mismatch: expected ${expected}, got ${actual}`);
      }
    }

    if (this.failNextPut === "throw") {
      this.failNextPut = null;
      throw new Error("Simulated R2 put transport timeout");
    }

    this.objects.set(key, { bytes, storageClass: options.storageClass });

    if (this.failNextPut === "write_then_throw") {
      this.failNextPut = null;
      throw new Error("Simulated R2 ambiguous timeout after write");
    }

    return {
      key,
      size: bytes.byteLength,
      storageClass: options.storageClass,
    };
  }

  async get(key: string) {
    this.getCalls += 1;
    const entry = this.objects.get(key);
    if (!entry) return null;
    const bytes = entry.bytes;
    return {
      key,
      size: bytes.byteLength,
      body: new ReadableStream<Uint8Array>({
        start(controller) {
          controller.enqueue(bytes);
          controller.close();
        },
      }),
    };
  }

  async delete(keys: string | string[]) {
    this.deleteCalls += 1;
    if (this.failNextDelete) {
      this.failNextDelete = false;
      throw new Error("Simulated R2 delete transient failure");
    }
    const list = Array.isArray(keys) ? keys : [keys];
    for (const k of list) {
      this.objects.delete(k);
    }
  }
}

function createHarness(secretOverride?: string | undefined) {
  const db = new SqliteD1Database();
  const r2 = new FakeR2Bucket();
  const env: Env = {
    DB: db as unknown as D1Database,
    BACKUPS_BUCKET: r2 as unknown as R2Bucket,
    SYNC_API_TOKEN_SHA256: secretOverride === undefined ? TEST_TOKEN_SHA256 : secretOverride,
  };
  return { db, r2, env };
}

function makePutRequest(
  id: string,
  payload: Uint8Array,
  overrides: {
    token?: string;
    contentLength?: string | null;
    sha256?: string;
    contentHmac?: string;
    format?: string;
    contentType?: string;
    transferEncoding?: string;
    schemaVersion?: string;
    bodyOverride?: ReadableStream<Uint8Array> | null;
  } = {},
): Request {
  const headers = new Headers();
  headers.set("Authorization", `Bearer ${overrides.token ?? TEST_TOKEN}`);
  headers.set("Content-Type", overrides.contentType ?? "application/octet-stream");
  if (overrides.contentLength !== null) {
    headers.set("Content-Length", overrides.contentLength ?? String(payload.byteLength));
  }
  if (overrides.transferEncoding) {
    headers.set("Transfer-Encoding", overrides.transferEncoding);
  }
  headers.set("X-Nagare-Format", overrides.format ?? "nagare_enc_v1");
  headers.set("X-Nagare-Ciphertext-Sha256", overrides.sha256 ?? sha256Hex(payload));
  headers.set("X-Nagare-Content-Hmac", overrides.contentHmac ?? sha256Hex(`hmac-${id}`));
  headers.set("X-Nagare-Schema-Version", overrides.schemaVersion ?? "1");
  headers.set("X-Nagare-Txn-Count", "42");
  headers.set("X-Nagare-Account-Count", "4");

  const body =
    overrides.bodyOverride === null
      ? null
      : (overrides.bodyOverride ??
        new ReadableStream<Uint8Array>({
          start(controller) {
            controller.enqueue(payload);
            controller.close();
          },
        }));

  return new Request(`https://nagare-sync.example/v1/backups/${id}`, {
    method: "PUT",
    headers,
    body,
    ...(body ? { duplex: "half" } : {}),
  } as RequestInit);
}

describe("Nagare Sync Worker — Free-Tier Guardrails, Concurrency & Durability", () => {
  it("serves /v1/health publicly with 0 R2 calls", async () => {
    const { env, r2 } = createHarness();
    const res = await worker.fetch(new Request("https://nagare-sync.example/v1/health"), env);
    expect(res.status).toBe(200);
    const body = (await res.json()) as { ok: boolean; format: string };
    expect(body.ok).toBe(true);
    expect(body.format).toBe("nagare_enc_v1");
    expect(r2.putCalls + r2.getCalls + r2.deleteCalls).toBe(0);
  });

  it("enforces auth, malformed secret 503, traversal blocks, and 405 Allow header at 0 R2 calls", async () => {
    const { env, r2 } = createHarness();

    expect((await worker.fetch(new Request("https://nagare-sync.example/v1/usage"), env)).status).toBe(401);
    expect(
      (
        await worker.fetch(
          new Request("https://nagare-sync.example/v1/usage", {
            headers: { Authorization: "Bearer short" },
          }),
          env,
        )
      ).status,
    ).toBe(401);

    expect(
      (
        await worker.fetch(
          new Request("https://nagare-sync.example/v1/backups/%2e%2e%2fsecret", {
            headers: { Authorization: `Bearer ${TEST_TOKEN}` },
          }),
          env,
        )
      ).status,
    ).toBe(400);

    expect(
      (
        await worker.fetch(
          new Request(`https://nagare-sync.example/v1/backups/${makeUuid(10).toUpperCase()}`, {
            headers: { Authorization: `Bearer ${TEST_TOKEN}` },
          }),
          env,
        )
      ).status,
    ).toBe(400);

    const methodNotAllowed = await worker.fetch(
      new Request(`https://nagare-sync.example/v1/backups/${makeUuid(1)}`, {
        method: "POST",
        headers: { Authorization: `Bearer ${TEST_TOKEN}` },
      }),
      env,
    );
    expect(methodNotAllowed.status).toBe(405);
    expect(methodNotAllowed.headers.get("Allow")).toBe("GET, PUT, DELETE");

    // Malformed bootstrap secret -> 503 fail-closed
    const badCfg = createHarness("not-64-hex");
    expect(
      (
        await worker.fetch(
          new Request("https://nagare-sync.example/v1/usage", {
            headers: { Authorization: `Bearer ${TEST_TOKEN}` },
          }),
          badCfg.env,
        )
      ).status,
    ).toBe(503);

    expect(r2.putCalls + r2.getCalls + r2.deleteCalls).toBe(0);
  });

  it("supports revocable per-device D1 tokens", async () => {
    const { env, db } = createHarness("");
    const devToken = "device_token_abcdefghijklmnopqrstuvwxyz0123456789";
    const devHash = sha256Hex(devToken);
    db.sqlite
      .prepare(
        "INSERT INTO devices (device_id, label, token_sha256, revoked_at_ms, created_at_ms, last_seen_at_ms) VALUES (?, ?, ?, NULL, ?, NULL)",
      )
      .run("realme-c75", "Realme C75", devHash, Date.now());

    const okRes = await worker.fetch(
      new Request("https://nagare-sync.example/v1/usage", {
        headers: { Authorization: `Bearer ${devToken}` },
      }),
      env,
    );
    expect(okRes.status).toBe(200);

    db.sqlite.prepare("UPDATE devices SET revoked_at_ms = ? WHERE device_id = ?").run(Date.now(), "realme-c75");
    const revokedRes = await worker.fetch(
      new Request("https://nagare-sync.example/v1/usage", {
        headers: { Authorization: `Bearer ${devToken}` },
      }),
      env,
    );
    expect(revokedRes.status).toBe(401);
  });

  it("uploads, lists (0 R2 ops), downloads, reports accurate /v1/usage, and enforces idempotency", async () => {
    const { env, r2 } = createHarness();
    const id = makeUuid(1);
    const bytes = new Uint8Array([1, 2, 3, 4, 5, 6, 7, 8, 9, 10]);

    const putRes = await worker.fetch(makePutRequest(id, bytes), env);
    expect(putRes.status).toBe(201);
    expect(r2.putCalls).toBe(1);
    const storedKey = Array.from(r2.objects.keys())[0]!;
    expect(storedKey.startsWith(`backups/v1/${id}/`)).toBe(true);
    expect(r2.objects.get(storedKey)?.storageClass).toBe("Standard");

    // Idempotent replay -> 200 at 0 R2 ops, includes content_hmac
    const replayRes = await worker.fetch(makePutRequest(id, bytes), env);
    expect(replayRes.status).toBe(200);
    const replayJson = (await replayRes.json()) as { idempotent: boolean; backup: { content_hmac: string } };
    expect(replayJson.idempotent).toBe(true);
    expect(replayJson.backup.content_hmac).toBe(sha256Hex(`hmac-${id}`));
    expect(r2.putCalls).toBe(1);

    // Mutated payload under same ID -> 409 at 0 R2 ops
    const mutated = new Uint8Array([9, 9, 9, 9, 9, 9, 9, 9, 9, 9]);
    expect((await worker.fetch(makePutRequest(id, mutated), env)).status).toBe(409);
    expect(r2.putCalls).toBe(1);

    // GET /v1/backups -> D1 only (0 R2 gets)
    const listRes = await worker.fetch(
      new Request("https://nagare-sync.example/v1/backups", {
        headers: { Authorization: `Bearer ${TEST_TOKEN}` },
      }),
      env,
    );
    expect(((await listRes.json()) as { backups: Array<{ id: string }> }).backups.map((b) => b.id)).toEqual([id]);
    expect(r2.getCalls).toBe(0);

    // GET /v1/backups/:id -> downloads exact bytes
    const getRes = await worker.fetch(
      new Request(`https://nagare-sync.example/v1/backups/${id}`, {
        headers: { Authorization: `Bearer ${TEST_TOKEN}` },
      }),
      env,
    );
    expect(getRes.status).toBe(200);
    expect(Array.from(new Uint8Array(await getRes.arrayBuffer()))).toEqual(Array.from(bytes));
    expect(r2.getCalls).toBe(1);

    // GET on nonexistent ID -> 404 at 0 additional R2 gets
    expect(
      (
        await worker.fetch(
          new Request(`https://nagare-sync.example/v1/backups/${makeUuid(999)}`, {
            headers: { Authorization: `Bearer ${TEST_TOKEN}` },
          }),
          env,
        )
      ).status,
    ).toBe(404);
    expect(r2.getCalls).toBe(1);

    // Assert /v1/usage payload fields
    const usageRes = await worker.fetch(
      new Request("https://nagare-sync.example/v1/usage", {
        headers: { Authorization: `Bearer ${TEST_TOKEN}` },
      }),
      env,
    );
    const usage = (await usageRes.json()) as {
      scope: string;
      classA: { used: number; cap: number };
      classB: { used: number; cap: number };
      storageBytes: { reserved: number; committed: number; cap: number };
      snapshots: { committed: number; pending: number; deleting: number };
    };
    expect(usage.scope).toBe("nagare_application_quota");
    expect(usage.classA.used).toBe(1);
    expect(usage.classA.cap).toBe(MAX_MONTHLY_CLASS_A_OPS);
    expect(usage.classB.used).toBe(1);
    expect(usage.storageBytes.reserved).toBe(10);
    expect(usage.storageBytes.committed).toBe(10);
    expect(usage.storageBytes.cap).toBe(MAX_TOTAL_STORED_BYTES);
    expect(usage.snapshots.committed).toBe(1);
  });

  it("validates headers, Content-Length spoofing (over & under), FixedLengthStream TypeError, and SHA-256", async () => {
    const { env, r2, db } = createHarness();
    const payload = new Uint8Array(32).fill(7);

    expect((await worker.fetch(makePutRequest(makeUuid(10), payload, { contentType: "application/json" }), env)).status).toBe(415);
    expect((await worker.fetch(makePutRequest(makeUuid(10), payload, { format: "wrong" }), env)).status).toBe(400);
    expect((await worker.fetch(makePutRequest(makeUuid(10), payload, { contentLength: null }), env)).status).toBe(411);
    expect((await worker.fetch(makePutRequest(makeUuid(10), payload, { contentLength: "0" }), env)).status).toBe(411);
    expect((await worker.fetch(makePutRequest(makeUuid(10), payload, { transferEncoding: "gzip" }), env)).status).toBe(411);
    expect((await worker.fetch(makePutRequest(makeUuid(10), payload, { contentLength: String(MAX_BACKUP_BYTES + 1) }), env)).status).toBe(413);
    expect((await worker.fetch(makePutRequest(makeUuid(10), payload, { bodyOverride: null }), env)).status).toBe(400);
    expect((await worker.fetch(makePutRequest(makeUuid(10), payload, { contentHmac: "short" }), env)).status).toBe(400);
    expect((await worker.fetch(makePutRequest(makeUuid(10), payload, { schemaVersion: "0" }), env)).status).toBe(400);
    expect(r2.putCalls).toBe(0);

    // Oversized body (declares 10, sends 32) -> 422 & cleaned
    expect((await worker.fetch(makePutRequest(makeUuid(13), payload, { contentLength: "10" }), env)).status).toBe(422);
    // Truncated body (declares 64, sends 32) -> 422 & cleaned
    expect((await worker.fetch(makePutRequest(makeUuid(14), payload, { contentLength: "64" }), env)).status).toBe(422);
    // Workers FixedLengthStream TypeError -> 422 (NOT 502)
    r2.failNextPut = "fixed_length_type_error";
    expect((await worker.fetch(makePutRequest(makeUuid(15), payload), env)).status).toBe(422);
    // Wrong SHA-256 -> 422 & cleaned
    expect((await worker.fetch(makePutRequest(makeUuid(16), payload, { sha256: "0".repeat(64) }), env)).status).toBe(422);

    expect(r2.objects.size).toBe(0);
    expect((db.sqlite.prepare("SELECT COUNT(*) AS c FROM backups").get() as { c: number }).c).toBe(0);
  });

  it("enforces hard 5% Class A, Class B, Storage (500 MB), and concurrent PENDING caps at 0 R2 ops", async () => {
    const { env, r2, db } = createHarness();
    const payload = new Uint8Array(128).fill(3);
    const month = utcMonthKey(Date.now());

    // 1. Class A cap (50,000)
    db.sqlite
      .prepare(
        "INSERT INTO usage_counters (month, class_a_ops, class_b_ops, delete_ops, updated_at_ms) VALUES (?, ?, 0, 0, ?)",
      )
      .run(month, MAX_MONTHLY_CLASS_A_OPS, Date.now());
    expect((await worker.fetch(makePutRequest(makeUuid(20), payload), env)).status).toBe(429);
    expect(r2.putCalls).toBe(0);

    // 2. 500 MB storage cap (explicitly combining backups + r2_cleanup_queue bytes!)
    db.sqlite.prepare("UPDATE usage_counters SET class_a_ops = 0 WHERE month = ?").run(month);
    const queuedBytes = 5_000_000;
    db.sqlite
      .prepare(
        "INSERT INTO r2_cleanup_queue (r2_key, size_bytes, created_at_ms, sweep_after_ms) VALUES (?, ?, ?, ?)",
      )
      .run("backups/v1/queued/grace.nagare.enc", queuedBytes, Date.now(), Date.now() + PENDING_LEASE_MS);
    let remaining = MAX_TOTAL_STORED_BYTES - queuedBytes - 50;
    let idx = 100;
    while (remaining > 0) {
      const sz = Math.min(MAX_BACKUP_BYTES, remaining);
      const id = makeUuid(idx++);
      db.sqlite
        .prepare(
          `INSERT INTO backups (
             id, device_id, r2_key, status, size_bytes, content_hmac, ciphertext_sha256,
             schema_version, format_version, txn_count, account_count, lease_expires_at_ms, created_at_ms, committed_at_ms
           ) VALUES (?, 'primary', ?, 'COMMITTED', ?, ?, ?, 1, 'nagare_enc_v1', 1, 1, ?, ?, ?)`,
        )
        .run(id, `backups/v1/${id}/seed.nagare.enc`, sz, "a".repeat(64), "b".repeat(64), Date.now() + 60_000, Date.now(), Date.now());
      remaining -= sz;
    }
    expect((await worker.fetch(makePutRequest(makeUuid(21), payload), env)).status).toBe(507);
    expect(r2.putCalls).toBe(0);
    db.sqlite.exec("DELETE FROM r2_cleanup_queue");

    // 3. MAX_CONCURRENT_PENDING = 3
    db.sqlite.exec("DELETE FROM backups");
    for (let i = 0; i < MAX_CONCURRENT_PENDING; i++) {
      const id = makeUuid(200 + i);
      db.sqlite
        .prepare(
          `INSERT INTO backups (
             id, device_id, r2_key, status, size_bytes, content_hmac, ciphertext_sha256,
             schema_version, format_version, txn_count, account_count, lease_expires_at_ms, created_at_ms, committed_at_ms
           ) VALUES (?, 'primary', ?, 'PENDING', 100, ?, ?, 1, 'nagare_enc_v1', 1, 1, ?, ?, NULL)`,
        )
        .run(id, `backups/v1/${id}/seed.nagare.enc`, "a".repeat(64), "b".repeat(64), Date.now() + 900_000, Date.now());
    }
    expect((await worker.fetch(makePutRequest(makeUuid(22), payload), env)).status).toBe(429);
    expect(r2.putCalls).toBe(0);

    // 4. Class B cap (500,000)
    db.sqlite.exec("DELETE FROM backups");
    expect((await worker.fetch(makePutRequest(makeUuid(23), payload), env)).status).toBe(201);
    db.sqlite.prepare("UPDATE usage_counters SET class_b_ops = ? WHERE month = ?").run(MAX_MONTHLY_CLASS_B_OPS, month);
    expect(
      (
        await worker.fetch(
          new Request(`https://nagare-sync.example/v1/backups/${makeUuid(23)}`, {
            headers: { Authorization: `Bearer ${TEST_TOKEN}` },
          }),
          env,
        )
      ).status,
    ).toBe(429);
    expect(r2.getCalls).toBe(0);
  });

  it("PREVENTS ABA race: late stalled upload A can NEVER delete committed replacement B's R2 blob", async () => {
    const { env, r2, db } = createHarness();
    const id = makeUuid(601);
    const bytesA = new Uint8Array([1, 1, 1, 1]);
    const bytesB = new Uint8Array([2, 2, 2, 2]);

    // Pause upload A right before its R2 put executes; expire A's lease, sweep A, and complete replacement B!
    r2.onPutHook = async () => {
      db.sqlite.prepare("UPDATE backups SET lease_expires_at_ms = 1 WHERE id = ?").run(id);
      await sweepStaleAndDeleting(env, Date.now());
      const resB = await worker.fetch(makePutRequest(id, bytesB), env);
      expect(resB.status).toBe(201);
    };

    // Now upload A finishes its R2 put to its OWN attempt-unique key, fails fenced commit (409), and cleans ONLY A's key
    const resA = await worker.fetch(makePutRequest(id, bytesA), env);
    expect(resA.status).toBe(409);

    // Replacement B is 100% intact in D1 AND R2!
    expect(r2.objects.size).toBe(1);
    const getB = await worker.fetch(
      new Request(`https://nagare-sync.example/v1/backups/${id}`, {
        headers: { Authorization: `Bearer ${TEST_TOKEN}` },
      }),
      env,
    );
    expect(getB.status).toBe(200);
    expect(Array.from(new Uint8Array(await getB.arrayBuffer()))).toEqual(Array.from(bytesB));
  });

  it("PREVENTS orphan when sweeper runs mid-put AND late abort R2.delete fails (uses r2_cleanup_queue)", async () => {
    const { env, r2, db } = createHarness();
    const id = makeUuid(602);
    const bytes = new Uint8Array([5, 6, 7, 8]);

    r2.onPutHook = async () => {
      // Sweeper deletes PENDING row while upload is still in flight; AND next R2.delete will fail
      db.sqlite.prepare("UPDATE backups SET lease_expires_at_ms = 1 WHERE id = ?").run(id);
      await sweepStaleAndDeleting(env, Date.now());
      r2.failNextDelete = true;
    };

    const res = await worker.fetch(makePutRequest(id, bytes), env);
    expect(res.status).toBe(409);
    // R2 object still exists, backups has 0 rows, BUT r2_cleanup_queue tracked it AND counts its bytes!
    expect(r2.objects.size).toBe(1);
    const queued = db.sqlite.prepare("SELECT COUNT(*) AS c, SUM(size_bytes) AS s FROM r2_cleanup_queue").get() as {
      c: number;
      s: number;
    };
    expect(queued.c).toBe(1);
    expect(queued.s).toBe(4);

    // Scheduled cron reconciles r2_cleanup_queue -> 0 objects, 0 queue rows!
    await worker.scheduled({} as ScheduledController, env);
    expect(r2.objects.size).toBe(0);
    expect((db.sqlite.prepare("SELECT COUNT(*) AS c FROM r2_cleanup_queue").get() as { c: number }).c).toBe(0);
  });

  it("self-heals same-ID retry after expired PENDING row and cleans up on D1 commit failure", async () => {
    const { env, r2, db } = createHarness();
    const id = makeUuid(603);
    const bytes = new Uint8Array([9, 8, 7, 6]);

    // Seed an expired PENDING row for the same ID
    db.sqlite
      .prepare(
        `INSERT INTO backups (
           id, device_id, r2_key, status, size_bytes, content_hmac, ciphertext_sha256,
           schema_version, format_version, txn_count, account_count, lease_expires_at_ms, created_at_ms, committed_at_ms
         ) VALUES (?, 'primary', ?, 'PENDING', 100, ?, ?, 1, 'nagare_enc_v1', 1, 1, 1, 1, NULL)`,
      )
      .run(id, `backups/v1/${id}/old-attempt.nagare.enc`, "a".repeat(64), "b".repeat(64));

    // Retrying same ID sweeps expired row and succeeds with 201!
    const retryRes = await worker.fetch(makePutRequest(id, bytes), env);
    expect(retryRes.status).toBe(201);

    // Test D1 commit failure BEFORE write triggers abortPendingUpload cleanly
    const id2 = makeUuid(604);
    db.failNextCommit = "before_write";
    const commitFailRes = await worker.fetch(makePutRequest(id2, bytes), env);
    expect(commitFailRes.status).toBe(503);
    expect(db.sqlite.prepare("SELECT * FROM backups WHERE id = ?").get(id2)).toBeUndefined();
    expect(r2.objects.size).toBe(1); // Only id1 remains

    // Test AMBIGUOUS D1 commit timeout AFTER write persisted -> NEVER deletes live committed R2 blob!
    const id3 = makeUuid(605);
    db.failNextCommit = "after_write";
    const ambigRes = await worker.fetch(makePutRequest(id3, bytes), env);
    expect(ambigRes.status).toBe(201);
    const getId3 = await worker.fetch(
      new Request(`https://nagare-sync.example/v1/backups/${id3}`, {
        headers: { Authorization: `Bearer ${TEST_TOKEN}` },
      }),
      env,
    );
    expect(getId3.status).toBe(200);
    expect(Array.from(new Uint8Array(await getId3.arrayBuffer()))).toEqual(Array.from(bytes));
  });

  it("reconciles a zombie isolate that writes R2 after expired sweep and dies without aborting", async () => {
    const { env, r2, db } = createHarness();
    const id = makeUuid(606);
    const zombieKey = `backups/v1/${id}/zombie.nagare.enc`;
    const t0 = 1_700_000_000_000;

    // Seed an expired PENDING attempt
    db.sqlite
      .prepare(
        `INSERT INTO backups (
           id, device_id, r2_key, status, size_bytes, content_hmac, ciphertext_sha256,
           schema_version, format_version, txn_count, account_count, lease_expires_at_ms, created_at_ms, committed_at_ms
         ) VALUES (?, 'primary', ?, 'PENDING', 512, ?, ?, 1, 'nagare_enc_v1', 1, 1, ?, ?, NULL)`,
      )
      .run(id, zombieKey, "a".repeat(64), "b".repeat(64), t0 - 1000, t0 - 2000);

    // 1st sweep fails on R2.delete AFTER atomic PENDING->DELETING + grace tombstone transition!
    r2.failNextDelete = true;
    await expect(sweepStaleAndDeleting(env, t0)).rejects.toThrow("Simulated R2 delete transient failure");
    // Provenance is preserved: grace tombstone is ALREADY durably persisted in r2_cleanup_queue!
    expect((db.sqlite.prepare("SELECT COUNT(*) AS c FROM r2_cleanup_queue").get() as { c: number }).c).toBe(1);

    // Retry sweep succeeds: frees backups row while keeping grace tombstone (t0 + 60m)
    await sweepStaleAndDeleting(env, t0 + 500);
    expect(db.sqlite.prepare("SELECT * FROM backups WHERE id = ?").get(id)).toBeUndefined();

    // Zombie isolate finishes writing R2 right after retry sweep, then dies without calling abort!
    r2.objects.set(zombieKey, { bytes: new Uint8Array(512), storageClass: "Standard" });

    // During 60m grace window: tombstone STILL reserves 512 bytes and does not expire prematurely
    await sweepStaleAndDeleting(env, t0 + 1000);
    expect(
      (db.sqlite.prepare("SELECT SUM(size_bytes) AS s FROM r2_cleanup_queue").get() as { s: number }).s,
    ).toBe(512);

    // After 60m grace window elapses: final sweep deletes the zombie R2 object and removes the tombstone!
    await sweepStaleAndDeleting(env, t0 + GRACE_TOMBSTONE_MS + 1);
    expect(r2.objects.has(zombieKey)).toBe(false);
    expect((db.sqlite.prepare("SELECT COUNT(*) AS c FROM r2_cleanup_queue").get() as { c: number }).c).toBe(0);
  });

  it("prunes atomically from 18 committed rows to exact 15 under concurrent pruners and cron", async () => {
    const { env, r2, db } = createHarness();
    const seededTotal = MAX_RETAINED_SNAPSHOTS + 3; // 18 committed rows before pruning!

    for (let i = 1; i <= seededTotal; i++) {
      const id = makeUuid(300 + i);
      const key = `backups/v1/${id}/seed.nagare.enc`;
      const ts = 1_700_000_000_000 + i * 1000;
      r2.objects.set(key, { bytes: new Uint8Array([i, i + 1, i + 2, i + 3]), storageClass: "Standard" });
      db.sqlite
        .prepare(
          `INSERT INTO backups (
             id, device_id, r2_key, status, size_bytes, content_hmac, ciphertext_sha256,
             schema_version, format_version, txn_count, account_count, lease_expires_at_ms, created_at_ms, committed_at_ms
           ) VALUES (?, 'primary', ?, 'COMMITTED', 4, ?, ?, 1, 'nagare_enc_v1', 1, 1, ?, ?, ?)`,
        )
        .run(id, key, "a".repeat(64), "b".repeat(64), ts, ts, ts);
    }

    // Run two concurrent pruners directly against the 18-row excess state -> MUST settle at EXACT 15 (never 14!)
    await Promise.all([
      pruneExcessCommittedSnapshots(env, Date.now()),
      pruneExcessCommittedSnapshots(env, Date.now()),
    ]);

    const committed = db.sqlite
      .prepare("SELECT id FROM backups WHERE status = 'COMMITTED' ORDER BY committed_at_ms DESC")
      .all() as Array<{ id: string }>;
    expect(committed).toHaveLength(MAX_RETAINED_SNAPSHOTS);
    expect(committed[0]!.id).toBe(makeUuid(300 + seededTotal));
    expect(r2.objects.size).toBe(MAX_RETAINED_SNAPSHOTS);

    // Simulate an extra 16th committed snapshot left behind -> cron reconciles it!
    const extraId = makeUuid(399);
    const extraKey = `backups/v1/${extraId}/extra.nagare.enc`;
    r2.objects.set(extraKey, { bytes: new Uint8Array([1]), storageClass: "Standard" });
    db.sqlite
      .prepare(
        `INSERT INTO backups (
           id, device_id, r2_key, status, size_bytes, content_hmac, ciphertext_sha256,
           schema_version, format_version, txn_count, account_count, lease_expires_at_ms, created_at_ms, committed_at_ms
         ) VALUES (?, 'primary', ?, 'COMMITTED', 1, ?, ?, 1, 'nagare_enc_v1', 1, 1, 1000, 1000, 1000)`,
      )
      .run(extraId, extraKey, "a".repeat(64), "b".repeat(64));

    await worker.scheduled({} as ScheduledController, env);
    expect(r2.objects.has(extraKey)).toBe(false);
    expect(
      (db.sqlite.prepare("SELECT COUNT(*) AS c FROM backups WHERE status = 'COMMITTED'").get() as { c: number }).c,
    ).toBe(MAX_RETAINED_SNAPSHOTS);
  });

  it("handles DELETE happy path and safe failure rollback via cron", async () => {
    const { env, r2, db } = createHarness();
    const id1 = makeUuid(501);
    const id2 = makeUuid(502);
    const bytes = new Uint8Array([11, 22, 33]);
    expect((await worker.fetch(makePutRequest(id1, bytes), env)).status).toBe(201);
    expect((await worker.fetch(makePutRequest(id2, bytes), env)).status).toBe(201);

    // Happy-path DELETE
    const okDel = await worker.fetch(
      new Request(`https://nagare-sync.example/v1/backups/${id1}`, {
        method: "DELETE",
        headers: { Authorization: `Bearer ${TEST_TOKEN}` },
      }),
      env,
    );
    expect(okDel.status).toBe(200);
    expect(db.sqlite.prepare("SELECT * FROM backups WHERE id = ?").get(id1)).toBeUndefined();
    expect(r2.objects.size).toBe(1);

    // Failed R2 DELETE -> stays DELETING (502) until cron sweeps it
    r2.failNextDelete = true;
    const failDel = await worker.fetch(
      new Request(`https://nagare-sync.example/v1/backups/${id2}`, {
        method: "DELETE",
        headers: { Authorization: `Bearer ${TEST_TOKEN}` },
      }),
      env,
    );
    expect(failDel.status).toBe(502);
    expect((db.sqlite.prepare("SELECT status FROM backups WHERE id = ?").get(id2) as { status: string }).status).toBe(
      "DELETING",
    );

    await worker.scheduled({} as ScheduledController, env);
    expect(r2.objects.size).toBe(0);
    expect(db.sqlite.prepare("SELECT * FROM backups WHERE id = ?").get(id2)).toBeUndefined();
  });
});
