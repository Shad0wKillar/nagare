import type { DeviceRow, Env } from "./types.js";

const HEX_64_REGEX = /^[0-9a-f]{64}$/;
const PRINTABLE_TOKEN_REGEX = /^[\x21-\x7e]{32,256}$/;
const LAST_SEEN_THROTTLE_MS = 60 * 60 * 1000; // 1 hour to minimize D1 writes

export type AuthResult =
  | { ok: true; deviceId: string; source: "bootstrap_secret" | "device_token" }
  | { ok: false; status: 401 | 503; error: string };

export function hexToBytes(hex: string): Uint8Array | null {
  if (!HEX_64_REGEX.test(hex)) return null;
  const out = new Uint8Array(32);
  for (let i = 0; i < 32; i++) {
    out[i] = Number.parseInt(hex.slice(i * 2, i * 2 + 2), 16);
  }
  return out;
}

export function bytesToHex(bytes: Uint8Array): string {
  let out = "";
  for (let i = 0; i < bytes.length; i++) {
    out += bytes[i]!.toString(16).padStart(2, "0");
  }
  return out;
}

export function timingSafeEqualBytes(a: Uint8Array, b: Uint8Array): boolean {
  if (a.byteLength !== b.byteLength) return false;
  const subtle = crypto.subtle as SubtleCrypto & {
    timingSafeEqual?: (x: BufferSource, y: BufferSource) => boolean;
  };
  if (typeof subtle.timingSafeEqual === "function") {
    return subtle.timingSafeEqual(a, b);
  }
  let diff = 0;
  for (let i = 0; i < a.byteLength; i++) {
    diff |= a[i]! ^ b[i]!;
  }
  return diff === 0;
}

export async function sha256Bytes(input: string): Promise<Uint8Array> {
  const encoded = new TextEncoder().encode(input);
  const digest = await crypto.subtle.digest("SHA-256", encoded);
  return new Uint8Array(digest);
}

export async function authenticateRequest(
  request: Request,
  env: Env,
  nowMs: number,
): Promise<AuthResult> {
  const header = request.headers.get("Authorization");
  if (!header || !header.startsWith("Bearer ")) {
    return { ok: false, status: 401, error: "Missing or invalid Authorization header" };
  }

  const rawToken = header.slice("Bearer ".length);
  if (!PRINTABLE_TOKEN_REGEX.test(rawToken)) {
    return { ok: false, status: 401, error: "Invalid Bearer token format" };
  }

  const actualDigest = await sha256Bytes(rawToken);

  // 1. Check bootstrap Worker secret (zero D1 reads!)
  const bootstrapHex = env.SYNC_API_TOKEN_SHA256?.trim().toLowerCase();
  if (bootstrapHex) {
    const expectedBytes = hexToBytes(bootstrapHex);
    if (!expectedBytes) {
      return { ok: false, status: 503, error: "Server auth configuration invalid" };
    }
    if (timingSafeEqualBytes(actualDigest, expectedBytes)) {
      return { ok: true, deviceId: "primary", source: "bootstrap_secret" };
    }
  }

  // 2. Fall back to per-device revocable tokens in D1 `devices`
  const actualHex = bytesToHex(actualDigest);
  try {
    const row = await env.DB.prepare(
      "SELECT device_id, label, token_sha256, revoked_at_ms, created_at_ms, last_seen_at_ms FROM devices WHERE token_sha256 = ? AND revoked_at_ms IS NULL",
    )
      .bind(actualHex)
      .first<DeviceRow>();

    if (!row) {
      return { ok: false, status: 401, error: "Unauthorized" };
    }

    const rowBytes = hexToBytes(row.token_sha256.toLowerCase());
    if (!rowBytes || !timingSafeEqualBytes(actualDigest, rowBytes)) {
      return { ok: false, status: 401, error: "Unauthorized" };
    }

    if (row.last_seen_at_ms === null || nowMs - row.last_seen_at_ms >= LAST_SEEN_THROTTLE_MS) {
      try {
        await env.DB.prepare("UPDATE devices SET last_seen_at_ms = ? WHERE device_id = ?")
          .bind(nowMs, row.device_id)
          .run();
      } catch {
        // Non-fatal telemetry update
      }
    }

    return { ok: true, deviceId: row.device_id, source: "device_token" };
  } catch {
    return { ok: false, status: 503, error: "Auth store unavailable" };
  }
}
