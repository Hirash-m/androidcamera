import test from 'node:test';
import assert from 'node:assert/strict';
import http from 'node:http';
import crypto from 'node:crypto';
import {
  hashPassword,
  verifyPassword,
  isValidPairUrl,
  isValidJpeg,
  isValidMp4,
  isValidClipName,
  zipHasNonEmptyEntry,
} from './security.ts';
import { createMotionCamApp } from './app.ts';

function buildMinimalZip(entries: Array<{ name: string; content: Buffer }>): Buffer {
  const localParts: Buffer[] = [];
  const cdParts: Buffer[] = [];
  let offset = 0;

  for (const entry of entries) {
    const nameBuf = Buffer.from(entry.name, 'utf8');
    const local = Buffer.alloc(30 + nameBuf.length + entry.content.length);
    local.writeUInt32LE(0x04034b50, 0);
    local.writeUInt16LE(20, 4);
    local.writeUInt16LE(0, 6);
    local.writeUInt16LE(0, 8);
    local.writeUInt32LE(0, 14);
    local.writeUInt32LE(entry.content.length, 18);
    local.writeUInt32LE(entry.content.length, 22);
    local.writeUInt16LE(nameBuf.length, 26);
    local.writeUInt16LE(0, 28);
    nameBuf.copy(local, 30);
    entry.content.copy(local, 30 + nameBuf.length);
    localParts.push(local);

    const cd = Buffer.alloc(46 + nameBuf.length);
    cd.writeUInt32LE(0x02014b50, 0);
    cd.writeUInt16LE(20, 4);
    cd.writeUInt16LE(20, 6);
    cd.writeUInt16LE(0, 8);
    cd.writeUInt16LE(0, 10);
    cd.writeUInt32LE(0, 16);
    cd.writeUInt32LE(entry.content.length, 20);
    cd.writeUInt32LE(entry.content.length, 24);
    cd.writeUInt16LE(nameBuf.length, 28);
    cd.writeUInt16LE(0, 30);
    cd.writeUInt16LE(0, 32);
    cd.writeUInt32LE(offset, 42);
    nameBuf.copy(cd, 46);
    cdParts.push(cd);

    offset += local.length;
  }

  const cdBuf = Buffer.concat(cdParts);
  const eocd = Buffer.alloc(22);
  eocd.writeUInt32LE(0x06054b50, 0);
  eocd.writeUInt16LE(entries.length, 8);
  eocd.writeUInt16LE(entries.length, 10);
  eocd.writeUInt32LE(cdBuf.length, 12);
  eocd.writeUInt32LE(offset, 16);

  return Buffer.concat([...localParts, cdBuf, eocd]);
}

class CookieClient {
  private readonly cookies = new Map<string, string>();
  csrfToken = '';

  constructor(private readonly baseUrl: string) {}

  private cookieHeader(): string {
    return [...this.cookies.entries()].map(([k, v]) => `${k}=${v}`).join('; ');
  }

  private captureCookies(res: Response): void {
    const raw = res.headers.getSetCookie?.() ?? [];
    for (const item of raw) {
      const first = item.split(';')[0];
      const idx = first.indexOf('=');
      if (idx > 0) {
        const key = first.slice(0, idx).trim();
        const val = first.slice(idx + 1).trim();
        if (val === '') this.cookies.delete(key);
        else this.cookies.set(key, val);
      }
    }
  }

  async request(path: string, init: RequestInit = {}): Promise<Response> {
    const headers = new Headers(init.headers);
    const cookie = this.cookieHeader();
    if (cookie) headers.set('Cookie', cookie);
    if (init.method && init.method !== 'GET' && !headers.has('X-CSRF-TOKEN') && this.csrfToken) {
      headers.set('X-CSRF-TOKEN', this.csrfToken);
    }
    const res = await fetch(`${this.baseUrl}${path}`, { ...init, headers });
    this.captureCookies(res);
    return res;
  }

  async fetchCsrf(): Promise<{
    token: string;
    suggestedUrl: string;
    needsAdminSetup: boolean;
  }> {
    const res = await this.request('/api/csrf');
    assert.equal(res.status, 200);
    const body = (await res.json()) as {
      token: string;
      suggestedUrl: string;
      needsAdminSetup: boolean;
    };
    this.csrfToken = body.token;
    return body;
  }

  async postJson(path: string, data: unknown): Promise<Response> {
    return this.request(path, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(data),
    });
  }
}

test('security helpers validate passwords, URLs, media signatures, and ZIP manifests', () => {
  const hash = hashPassword('super-secret-pass');
  assert.equal(verifyPassword('super-secret-pass', hash), true);
  assert.equal(verifyPassword('wrong-password', hash), false);

  assert.equal(isValidPairUrl('https://camera.example.com:8444', false), true);
  assert.equal(isValidPairUrl('javascript:alert(1)', false), false);
  assert.equal(isValidPairUrl('http://example.com', false), false);
  assert.equal(isValidPairUrl('http://example.com', true), true);
  assert.equal(isValidPairUrl('http://localhost:3000', false, 'http://localhost:3000'), true);
  assert.equal(isValidPairUrl('https://camera.example.com/path', false), false);

  assert.equal(isValidJpeg(Buffer.from([0xff, 0xd8, 0xff, 0xd9])), true);
  assert.equal(isValidJpeg(Buffer.from([0x00, 0xd8, 0xff, 0xd9])), false);

  const mp4 = Buffer.from([0, 0, 0, 12, 102, 116, 121, 112, 0, 0, 0, 0]);
  assert.equal(isValidMp4(mp4), true);
  assert.equal(isValidMp4(Buffer.from('not-an-mp4-buffer')), false);

  assert.equal(isValidClipName('motion_123_456.mp4'), true);
  assert.equal(isValidClipName('../evil.mp4'), false);

  const validApk = buildMinimalZip([
    { name: 'AndroidManifest.xml', content: Buffer.from('<manifest/>') },
  ]);
  const missingManifestApk = buildMinimalZip([
    { name: 'classes.dex', content: Buffer.from('dex') },
  ]);
  assert.equal(zipHasNonEmptyEntry(validApk, 'AndroidManifest.xml'), true);
  assert.equal(zipHasNonEmptyEntry(missingManifestApk, 'AndroidManifest.xml'), false);
  assert.equal(zipHasNonEmptyEntry(Buffer.from('not a zip'), 'AndroidManifest.xml'), false);
});

test('first-run admin setup works once and locks permanently', async () => {
  const { app, cleanup } = createMotionCamApp({ env: {}, allowRemoteHttp: false });
  const server = http.createServer(app);
  await new Promise<void>((resolve) => server.listen(0, '127.0.0.1', resolve));
  const address = server.address();
  assert(address && typeof address === 'object');
  const baseUrl = `http://127.0.0.1:${address.port}`;

  try {
    const client = new CookieClient(baseUrl);
    const csrfInfo = await client.fetchCsrf();
    assert.equal(csrfInfo.needsAdminSetup, true);

    const setupRes = await client.postJson('/api/setup/admin', {
      username: 'rootadmin',
      password: 'first-run-password-123',
    });
    assert.equal(setupRes.status, 200);

    const meRes = await client.request('/api/me');
    assert.equal(meRes.status, 200);
    const me = (await meRes.json()) as { username: string; admin: boolean };
    assert.equal(me.username, 'rootadmin');
    assert.equal(me.admin, true);

    const csrfAfter = await client.fetchCsrf();
    assert.equal(csrfAfter.needsAdminSetup, false);

    // Second setup attempt must be rejected with 409
    const secondRes = await client.postJson('/api/setup/admin', {
      username: 'attacker',
      password: 'attacker-password-123',
    });
    assert.equal(secondRes.status, 409);
  } finally {
    cleanup();
    server.close();
  }
});

test('full MotionCam server integration: ownership, admin, consent, pairing, clips, voice, APK', async () => {
  let clock = 1_750_000_000;
  const { app, cleanup } = createMotionCamApp({
    allowRemoteHttp: false,
    env: {
      MOTIONCAM_ADMIN_USER: 'rootadmin',
      MOTIONCAM_ADMIN_PASSWORD: 'test-password-12345',
    },
    now: () => clock,
  });
  const server = http.createServer(app);
  await new Promise<void>((resolve) => server.listen(0, '127.0.0.1', resolve));
  const address = server.address();
  assert(address && typeof address === 'object');
  const baseUrl = `http://127.0.0.1:${address.port}`;

  try {
    const admin = new CookieClient(baseUrl);
    const csrfInfo = await admin.fetchCsrf();
    assert.equal(csrfInfo.needsAdminSetup, false);

    // Login as env-configured Super Admin
    const loginAdmin = await admin.postJson('/api/login', {
      username: 'rootadmin',
      password: 'test-password-12345',
    });
    assert.equal(loginAdmin.status, 200);

    // Unauthenticated & non-existent register checks
    const anon = new CookieClient(baseUrl);
    await anon.fetchCsrf();
    assert.equal(
      (await anon.postJson('/api/admin/users', { username: 'intruder', password: 'password-12345' }))
        .status,
      401,
    );
    assert.equal(
      (await anon.postJson('/api/register', { username: 'intruder', password: 'password-12345' }))
        .status,
      404,
    );

    // CSRF rejection without header
    const noCsrf = await fetch(`${baseUrl}/api/login`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ username: 'rootadmin', password: 'test-password-12345' }),
    });
    assert.equal(noCsrf.status, 400);

    // Create alice and bob
    assert.equal(
      (await admin.postJson('/api/admin/users', { username: 'alice', password: 'alice-password-123' }))
        .status,
      200,
    );
    assert.equal(
      (await admin.postJson('/api/admin/users', { username: 'bob', password: 'bob-password-12345' }))
        .status,
      200,
    );
    const adminMe = (await (await admin.request('/api/me')).json()) as { admin: boolean };
    assert.equal(adminMe.admin, true);

    // Login as alice
    const alice = new CookieClient(baseUrl);
    await alice.fetchCsrf();
    assert.equal(
      (await alice.postJson('/api/login', { username: 'alice', password: 'alice-password-123' }))
        .status,
      200,
    );
    assert.equal(
      (await alice.postJson('/api/admin/users', { username: 'intruder', password: 'password-12345' }))
        .status,
      403,
    );

    // Reject javascript: URL, accept valid HTTPS camera pairing
    assert.equal(
      (await alice.postJson('/api/cameras', { name: 'invalid', serverUrl: 'javascript:alert(1)' }))
        .status,
      400,
    );
    const camRes = await alice.postJson('/api/cameras', {
      name: 'Alice camera',
      serverUrl: 'https://camera.example.com:8444',
    });
    assert.equal(camRes.status, 200);
    const cam = (await camRes.json()) as {
      id: string;
      name: string;
      token: string;
      serverUrl: string;
      qrSvg: string;
    };
    assert.equal(cam.token.length, 64);
    assert.equal(cam.serverUrl, 'https://camera.example.com:8444');
    assert.ok(cam.qrSvg.includes('<svg'));

    const qrRes = await alice.postJson('/api/cameras/qr', {
      name: 'Alice camera',
      token: cam.token,
      serverUrl: 'https://other.example.com',
    });
    assert.equal(qrRes.status, 200);
    assert.ok(((await qrRes.json()) as { qrSvg: string }).qrSvg.includes('<svg'));

    // Login as bob & verify strict ownership isolation
    const bob = new CookieClient(baseUrl);
    await bob.fetchCsrf();
    assert.equal(
      (await bob.postJson('/api/login', { username: 'bob', password: 'bob-password-12345' })).status,
      200,
    );
    assert.equal(
      (
        await bob.postJson('/api/cameras/qr', {
          name: 'Alice camera',
          token: cam.token,
          serverUrl: 'https://other.example.com',
        })
      ).status,
      404,
    );
    assert.deepEqual(await (await bob.request('/api/cameras')).json(), []);
    assert.equal((await bob.request(`/api/cameras/${cam.id}/frame`)).status, 404);
    assert.equal((await admin.request(`/api/cameras/${cam.id}/frame`)).status, 404);

    // Device poll + motion event
    const deviceHeaders = { Authorization: `Bearer ${cam.token}` };
    const motionId = crypto.randomUUID();
    assert.equal(
      (await fetch(`${baseUrl}/api/device/poll?motion=${motionId}`, { headers: deviceHeaders }))
        .status,
      200,
    );
    const aliceCams = (await (await alice.request('/api/cameras')).json()) as Array<{
      motion: string | null;
      clipCount: number;
    }>;
    assert.equal(aliceCams[0].motion, motionId);

    // Events feed records online + motion for alice only; bob cannot query alice's camera events
    const aliceEvents = (await (await alice.request('/api/events')).json()) as Array<{
      type: string;
      cameraId: string;
    }>;
    assert.ok(aliceEvents.some((e) => e.type === 'motion' && e.cameraId === cam.id));
    assert.equal((await bob.request(`/api/events?cameraId=${cam.id}`)).status, 404);
    assert.deepEqual(await (await bob.request('/api/events')).json(), []);

    // Quota & clips
    assert.equal((await admin.postJson('/api/admin/quota', { mib: 1 })).status, 204);
    assert.equal((await alice.postJson('/api/admin/quota', { mib: 2 })).status, 403);

    const clipName = 'motion_123_456.mp4';
    const clipPath = `/api/cameras/${cam.id}/clips/${clipName}`;
    const sampleMp4 = Buffer.from([0, 0, 0, 12, 102, 116, 121, 112, 0, 0, 0, 0]);
    assert.equal(
      (
        await fetch(`${baseUrl}/api/device/clips/${clipName}`, {
          method: 'POST',
          headers: { ...deviceHeaders, 'Content-Type': 'video/mp4' },
          body: sampleMp4,
        })
      ).status,
      204,
    );
    const clipsMeta = (await (
      await alice.request(`/api/cameras/${cam.id}/clips?meta=1`)
    ).json()) as Array<{ name: string; bytes: number }>;
    assert.equal(clipsMeta.length, 1);
    assert.equal(clipsMeta[0].name, clipName);
    assert.equal(clipsMeta[0].bytes, 12);

    const storageAlice = (await (await alice.request('/api/storage')).json()) as {
      ownerClips: number;
      ownerBytes: number;
      quotaMib: number;
      totalBytes?: number;
    };
    assert.equal(storageAlice.ownerClips, 1);
    assert.equal(storageAlice.ownerBytes, 12);
    assert.equal(storageAlice.totalBytes, undefined);

    const storageAdmin = (await (await admin.request('/api/storage')).json()) as {
      totalClips: number;
      totalBytes: number;
      quotaMib: number;
    };
    assert.equal(storageAdmin.totalClips, 1);
    assert.equal(storageAdmin.totalBytes, 12);

    assert.equal((await alice.postJson('/api/events/clear', {})).status, 200);
    assert.deepEqual(await (await alice.request('/api/events')).json(), []);

    assert.equal((await bob.postJson(`${clipPath}/delete`, {})).status, 404);
    const clipDownload = await alice.request(clipPath);
    assert.equal(clipDownload.status, 200);
    assert.equal((await clipDownload.arrayBuffer()).byteLength, 12);
    assert.equal((await alice.postJson(`${clipPath}/delete`, {})).status, 204);
    assert.equal((await alice.request(clipPath)).status, 404);

    // Rename & on-demand frame watching
    let poll = (await (
      await fetch(`${baseUrl}/api/device/poll?allow=0&threshold=80&tail=10&ack=0`, {
        headers: deviceHeaders,
      })
    ).json()) as {
      name: string;
      watching: boolean;
      threshold: number | null;
      tailSeconds: number | null;
    };
    assert.equal(poll.name, 'Alice camera');
    assert.equal(poll.watching, false);

    assert.equal(
      (await alice.postJson(`/api/cameras/${cam.id}/rename`, { name: 'Renamed camera' })).status,
      200,
    );
    poll = (await (
      await fetch(`${baseUrl}/api/device/poll?allow=0&threshold=80&tail=10&ack=0`, {
        headers: deviceHeaders,
      })
    ).json()) as typeof poll;
    assert.equal(poll.name, 'Renamed camera');

    // Remote settings rejected when allow=0
    assert.equal(
      (await alice.postJson(`/api/cameras/${cam.id}/settings`, { threshold: 1, tailSeconds: 30 }))
        .status,
      409,
    );

    // Viewer polls frame -> device sees watching=true -> uploads JPEG -> viewer gets 200 JPEG
    assert.equal((await alice.request(`/api/cameras/${cam.id}/frame`)).status, 204);
    poll = (await (
      await fetch(`${baseUrl}/api/device/poll?allow=1&threshold=80&tail=10&ack=0`, {
        headers: deviceHeaders,
      })
    ).json()) as typeof poll;
    assert.equal(poll.watching, true);

    const jpeg = Buffer.from([0xff, 0xd8, 0xff, 0xd9]);
    assert.equal(
      (
        await fetch(`${baseUrl}/api/device/frame`, {
          method: 'POST',
          headers: { ...deviceHeaders, 'Content-Type': 'image/jpeg' },
          body: jpeg,
        })
      ).status,
      204,
    );
    const frameRes = await alice.request(`/api/cameras/${cam.id}/frame`);
    assert.equal(frameRes.status, 200);
    assert.equal((await frameRes.arrayBuffer()).byteLength, 4);

    // Remote settings delivery & consent revocation & epoch change
    assert.equal(
      (await alice.postJson(`/api/cameras/${cam.id}/settings`, { threshold: 1, tailSeconds: 30 }))
        .status,
      200,
    );
    poll = (await (
      await fetch(`${baseUrl}/api/device/poll?allow=1&threshold=80&tail=10&ack=0`, {
        headers: deviceHeaders,
      })
    ).json()) as typeof poll;
    assert.equal(poll.threshold, 1);
    assert.equal(poll.tailSeconds, 30);

    // Consent off then on clears queued settings
    await fetch(`${baseUrl}/api/device/poll?allow=0&threshold=80&tail=10&ack=0`, {
      headers: deviceHeaders,
    });
    poll = (await (
      await fetch(`${baseUrl}/api/device/poll?allow=1&threshold=80&tail=10&ack=0`, {
        headers: deviceHeaders,
      })
    ).json()) as typeof poll;
    assert.equal(poll.threshold, null);

    // Consent epoch change clears queued settings
    assert.equal(
      (await alice.postJson(`/api/cameras/${cam.id}/settings`, { threshold: 2, tailSeconds: 40 }))
        .status,
      200,
    );
    poll = (await (
      await fetch(`${baseUrl}/api/device/poll?allow=1&threshold=80&tail=10&ack=0&epoch=2`, {
        headers: deviceHeaders,
      })
    ).json()) as typeof poll;
    assert.equal(poll.threshold, null);

    // Voice upload & device pickup
    const voiceRes = await alice.request(`/api/cameras/${cam.id}/voice`, {
      method: 'POST',
      headers: { 'Content-Type': 'audio/webm' },
      body: Buffer.from('voice-payload'),
    });
    assert.equal(voiceRes.status, 204);
    const pickup = await fetch(`${baseUrl}/api/device/voice`, { headers: deviceHeaders });
    assert.equal(pickup.status, 200);
    assert.equal(await pickup.text(), 'voice-payload');
    assert.equal(
      (await fetch(`${baseUrl}/api/device/voice`, { headers: deviceHeaders })).status,
      204,
    );

    // APK release publish & download
    assert.deepEqual(await (await admin.request('/api/app-release')).json(), { available: false });
    const badApk = await admin.request('/api/admin/app-release', {
      method: 'POST',
      headers: { 'Content-Type': 'application/vnd.android.package-archive' },
      body: Buffer.from('not-an-apk'),
    });
    assert.equal(badApk.status, 400);
    const validApk = buildMinimalZip([
      { name: 'AndroidManifest.xml', content: Buffer.from('binary-xml') },
    ]);
    const goodApk = await admin.request('/api/admin/app-release', {
      method: 'POST',
      headers: { 'Content-Type': 'application/vnd.android.package-archive' },
      body: new Uint8Array(validApk),
    });
    assert.equal(goodApk.status, 204);
    assert.deepEqual(await (await admin.request('/api/app-release')).json(), { available: true });
    assert.equal((await admin.request('/downloads/MotionCam.apk')).status, 200);

    // Disable bob -> bob immediately gets 401
    const users = (await (await admin.request('/api/admin/users')).json()) as Array<{
      id: number;
      username: string;
    }>;
    assert.equal(users.length, 3);
    const bobUser = users.find((u) => u.username === 'bob');
    assert(bobUser);
    assert.equal(
      (await admin.postJson(`/api/admin/users/${bobUser.id}/status`, { disabled: true })).status,
      200,
    );
    assert.equal((await bob.request('/api/cameras')).status, 401);

    // Token rotation invalidates old token & activates new token
    assert.equal(
      (await alice.postJson(`/api/cameras/${cam.id}/rotate`, { serverUrl: 'http://example.com' }))
        .status,
      400,
    );
    const rotated = (await (
      await alice.postJson(`/api/cameras/${cam.id}/rotate`, {
        serverUrl: 'https://camera.example.com:8444',
      })
    ).json()) as { token: string; name: string; qrSvg: string };
    assert.equal(rotated.name, 'Renamed camera');
    assert.ok(rotated.qrSvg.includes('<svg'));
    assert.equal(
      (await fetch(`${baseUrl}/api/device/poll?allow=0`, { headers: deviceHeaders })).status,
      401,
    );
    const newDeviceHeaders = { Authorization: `Bearer ${rotated.token}` };
    assert.equal(
      (await fetch(`${baseUrl}/api/device/poll?allow=0`, { headers: newDeviceHeaders })).status,
      200,
    );

    // Delete camera invalidates new token too
    assert.equal((await alice.postJson(`/api/cameras/${cam.id}/delete`, {})).status, 200);
    assert.equal(
      (await fetch(`${baseUrl}/api/device/poll?allow=0`, { headers: newDeviceHeaders })).status,
      401,
    );

    clock += 100;
  } finally {
    cleanup();
    server.close();
  }
});
