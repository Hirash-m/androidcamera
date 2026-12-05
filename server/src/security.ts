import crypto from 'node:crypto';

const USERNAME_RE = /^[A-Za-z0-9_.-]+$/;
const CLIP_NAME_RE = /^motion_[0-9]+_[a-zA-Z0-9-]+\.mp4$/;
const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const HEX64_RE = /^[0-9A-F]{64}$/;

export function hashPassword(password: string): string {
  const salt = crypto.randomBytes(16).toString('hex');
  const derived = crypto.scryptSync(password, salt, 64).toString('hex');
  return `scrypt$${salt}$${derived}`;
}

export function verifyPassword(password: string, stored: string): boolean {
  const parts = stored.split('$');
  if (parts.length !== 3 || parts[0] !== 'scrypt') return false;
  const [, salt, expectedHex] = parts;
  if (!salt || !expectedHex) return false;
  const derived = crypto.scryptSync(password, salt, 64);
  const expected = Buffer.from(expectedHex, 'hex');
  if (derived.length !== expected.length) return false;
  return crypto.timingSafeEqual(derived, expected);
}

export function hashToken(token: string): string {
  return crypto.createHash('sha256').update(token, 'utf8').digest('hex').toUpperCase();
}

export function generateCameraToken(): string {
  return crypto.randomBytes(32).toString('hex').toUpperCase();
}

export function generateCameraId(): string {
  return crypto.randomBytes(16).toString('hex');
}

export function generateRandomToken(bytes = 32): string {
  return crypto.randomBytes(bytes).toString('hex');
}

export function safeEqualStrings(a: string, b: string): boolean {
  const bufA = Buffer.from(a, 'utf8');
  const bufB = Buffer.from(b, 'utf8');
  if (bufA.length !== bufB.length) return false;
  return crypto.timingSafeEqual(bufA, bufB);
}

export function isValidUsername(username: string): boolean {
  return username.length >= 3 && username.length <= 64 && USERNAME_RE.test(username);
}

export function isValidPassword(password: string): boolean {
  return password.length >= 6 && password.length <= 256;
}

export function isValidCameraName(name: string): boolean {
  return name.length >= 1 && name.length <= 80;
}

export function isValidHexToken(token: string): boolean {
  return HEX64_RE.test(token);
}

export function isValidUuid(value: string): boolean {
  return UUID_RE.test(value);
}

export function isValidClipName(name: string): boolean {
  return name.length <= 96 && CLIP_NAME_RE.test(name);
}

export function isValidPairUrl(
  raw: string | undefined | null,
  allowRemoteHttp: boolean,
  requestOrigin?: string,
): boolean {
  if (!raw || raw.length > 512) return false;
  let parsed: URL;
  try {
    parsed = new URL(raw);
  } catch {
    return false;
  }
  const allowedScheme =
    parsed.protocol === 'https:' ||
    (parsed.protocol === 'http:' && (allowRemoteHttp || (Boolean(requestOrigin) && parsed.origin === requestOrigin)));
  if (!allowedScheme) return false;
  if (!parsed.hostname) return false;
  if (parsed.username.length > 0 || parsed.password.length > 0) return false;
  if (parsed.pathname !== '/' || parsed.search.length > 0 || parsed.hash.length > 0) return false;
  return true;
}

export function isValidJpeg(buf: Buffer): boolean {
  return (
    buf.length >= 4 &&
    buf[0] === 0xff &&
    buf[1] === 0xd8 &&
    buf[buf.length - 2] === 0xff &&
    buf[buf.length - 1] === 0xd9
  );
}

export function isValidMp4(buf: Buffer): boolean {
  return buf.length >= 12 && buf.subarray(4, 8).equals(Buffer.from('ftyp', 'ascii'));
}

/**
 * Inspects a ZIP archive's Central Directory to confirm a non-empty entry exists
 * (matching ASP.NET Core's ZipArchive.GetEntry("AndroidManifest.xml") check).
 */
export function zipHasNonEmptyEntry(buf: Buffer, targetName: string): boolean {
  if (buf.length < 22) return false;

  // Locate End of Central Directory record (signature 0x06054b50)
  const minOffset = Math.max(0, buf.length - 65557);
  let eocdOffset = -1;
  for (let i = buf.length - 22; i >= minOffset; i--) {
    if (buf.readUInt32LE(i) === 0x06054b50) {
      eocdOffset = i;
      break;
    }
  }
  if (eocdOffset === -1) return false;

  const entryCount = buf.readUInt16LE(eocdOffset + 10);
  const cdSize = buf.readUInt32LE(eocdOffset + 12);
  const cdOffset = buf.readUInt32LE(eocdOffset + 16);

  if (cdOffset + cdSize > eocdOffset) return false;

  let pos = cdOffset;
  const cdEnd = cdOffset + cdSize;
  for (let idx = 0; idx < entryCount && pos + 46 <= cdEnd; idx++) {
    if (buf.readUInt32LE(pos) !== 0x02014b50) return false;
    const uncompressedSize = buf.readUInt32LE(pos + 24);
    const nameLen = buf.readUInt16LE(pos + 28);
    const extraLen = buf.readUInt16LE(pos + 30);
    const commentLen = buf.readUInt16LE(pos + 32);

    const nameStart = pos + 46;
    const nameEnd = nameStart + nameLen;
    if (nameEnd > cdEnd) return false;

    const name = buf.subarray(nameStart, nameEnd).toString('utf8');
    if (name === targetName && uncompressedSize > 0) {
      return true;
    }

    pos = nameEnd + extraLen + commentLen;
  }

  return false;
}

export function parseCookies(header: string | undefined): Record<string, string> {
  const result: Record<string, string> = {};
  if (!header) return result;
  for (const part of header.split(';')) {
    const idx = part.indexOf('=');
    if (idx <= 0) continue;
    const key = part.slice(0, idx).trim();
    const val = part.slice(idx + 1).trim();
    if (key) result[key] = decodeURIComponent(val);
  }
  return result;
}

export interface SessionRecord {
  userId: number;
  expiresAt: number;
}

export class SessionStore {
  private readonly sessions = new Map<string, SessionRecord>();
  private readonly ttlSeconds: number;

  constructor(ttlSeconds = 24 * 60 * 60) {
    this.ttlSeconds = ttlSeconds;
  }

  create(userId: number, nowSec: number): string {
    const token = generateRandomToken(32);
    this.sessions.set(token, { userId, expiresAt: nowSec + this.ttlSeconds });
    return token;
  }

  get(token: string | undefined, nowSec: number): SessionRecord | null {
    if (!token) return null;
    const rec = this.sessions.get(token);
    if (!rec) return null;
    if (rec.expiresAt <= nowSec) {
      this.sessions.delete(token);
      return null;
    }
    // Sliding expiration
    rec.expiresAt = nowSec + this.ttlSeconds;
    return rec;
  }

  revoke(token: string | undefined): void {
    if (token) this.sessions.delete(token);
  }

  revokeForUser(userId: number): void {
    for (const [token, rec] of this.sessions.entries()) {
      if (rec.userId === userId) this.sessions.delete(token);
    }
  }

  prune(nowSec: number): void {
    for (const [token, rec] of this.sessions.entries()) {
      if (rec.expiresAt <= nowSec) this.sessions.delete(token);
    }
  }
}

export class FixedWindowRateLimiter {
  private readonly buckets = new Map<string, { count: number; resetAt: number }>();
  private readonly limit: number;
  private readonly windowMs: number;

  constructor(limit = 15, windowMs = 60_000) {
    this.limit = limit;
    this.windowMs = windowMs;
  }

  allow(key: string, nowMs = Date.now()): boolean {
    const bucket = this.buckets.get(key);
    if (!bucket || bucket.resetAt <= nowMs) {
      this.buckets.set(key, { count: 1, resetAt: nowMs + this.windowMs });
      return true;
    }
    if (bucket.count >= this.limit) return false;
    bucket.count += 1;
    return true;
  }
}
