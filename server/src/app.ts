import os from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import express, { type NextFunction, type Request, type Response } from 'express';
import QRCode from 'qrcode';
import {
  FixedWindowRateLimiter,
  SessionStore,
  generateRandomToken,
  isValidCameraName,
  isValidClipName,
  isValidHexToken,
  isValidJpeg,
  isValidMp4,
  isValidPairUrl,
  isValidPassword,
  isValidUsername,
  isValidUuid,
  parseCookies,
  safeEqualStrings,
  zipHasNonEmptyEntry,
} from './security.ts';
import { MotionCamStore, type UserRecord } from './store.ts';

const SESSION_COOKIE = 'motioncam.session';
const CSRF_COOKIE = 'motioncam.csrf';

export interface MotionCamAppOptions {
  allowRemoteHttp?: boolean;
  staticDir?: string;
  env?: NodeJS.ProcessEnv;
  now?: () => number;
}

declare global {
  namespace Express {
    interface Request {
      authUser?: UserRecord;
      sessionToken?: string;
    }
  }
}

function paramStr(value: string | string[] | undefined): string {
  return Array.isArray(value) ? (value[0] ?? '') : (value ?? '');
}

function isSecureRequest(req: Request): boolean {
  if (req.secure) return true;
  const proto = req.headers['x-forwarded-proto'];
  if (typeof proto === 'string') {
    return proto.split(',')[0].trim().toLowerCase() === 'https';
  }
  return false;
}

function buildCookieHeader(
  name: string,
  value: string,
  secure: boolean,
  maxAgeSeconds?: number,
): string {
  const parts = [`${name}=${encodeURIComponent(value)}`, 'Path=/', 'HttpOnly'];
  if (maxAgeSeconds !== undefined) {
    parts.push(`Max-Age=${maxAgeSeconds}`);
  }
  if (secure) {
    // Allow cookies inside HTTPS third-party iframes (e.g., AI Studio preview)
    parts.push('Secure', 'SameSite=None', 'Partitioned');
  } else {
    parts.push('SameSite=Lax');
  }
  return parts.join('; ');
}

function appendCookie(res: Response, cookieHeader: string): void {
  const existing = res.getHeader('Set-Cookie');
  if (!existing) {
    res.setHeader('Set-Cookie', [cookieHeader]);
  } else if (Array.isArray(existing)) {
    res.setHeader('Set-Cookie', [...existing.map(String), cookieHeader]);
  } else {
    res.setHeader('Set-Cookie', [String(existing), cookieHeader]);
  }
}

function getRequestHost(req: Request): string {
  const forwardedHost = req.headers['x-forwarded-host'];
  if (typeof forwardedHost === 'string' && forwardedHost.trim().length > 0) {
    return forwardedHost.split(',')[0].trim();
  }
  return req.headers.host || 'localhost:3000';
}

function getRequestOrigin(req: Request): string {
  const scheme = isSecureRequest(req) ? 'https' : 'http';
  return `${scheme}://${getRequestHost(req)}`;
}

function suggestBaseUrl(req: Request): string {
  const scheme = isSecureRequest(req) ? 'https' : 'http';
  const rawHost = getRequestHost(req);
  let hostname = rawHost;
  let port = '';

  try {
    const parsed = new URL(`${scheme}://${rawHost}`);
    hostname = parsed.hostname;
    port = parsed.port;
  } catch {
    // Keep rawHost fallback
  }

  if (
    scheme === 'https' &&
    (hostname === 'localhost' ||
      hostname === '127.0.0.1' ||
      hostname === '0.0.0.0' ||
      hostname === '::1')
  ) {
    try {
      const nets = os.networkInterfaces();
      outer: for (const entries of Object.values(nets)) {
        if (!entries) continue;
        for (const info of entries) {
          if (info.family === 'IPv4' && !info.internal) {
            hostname = info.address;
            break outer;
          }
        }
      }
    } catch {
      // Keep original hostname
    }
  }

  const isDefaultPort =
    !port || (scheme === 'https' && port === '443') || (scheme === 'http' && port === '80');
  return `${scheme}://${hostname}${isDefaultPort ? '' : `:${port}`}`;
}

async function generateQrSvg(url: string, name: string, token: string): Promise<string> {
  const payload = JSON.stringify({ url, name, token });
  return QRCode.toString(payload, {
    type: 'svg',
    errorCorrectionLevel: 'M',
    margin: 2,
    color: {
      dark: '#09121f',
      light: '#ffffff',
    },
  });
}

function sendBinaryWithRange(
  req: Request,
  res: Response,
  buf: Buffer,
  contentType: string,
  downloadFilename?: string,
): void {
  res.setHeader('Content-Type', contentType);
  res.setHeader('Accept-Ranges', 'bytes');
  res.setHeader('Cache-Control', 'no-store');
  if (downloadFilename) {
    res.setHeader('Content-Disposition', `attachment; filename="${downloadFilename}"`);
  }

  const range = req.headers.range;
  if (range && range.startsWith('bytes=')) {
    const [startStr, endStr] = range.slice(6).split('-');
    const start = startStr ? Number.parseInt(startStr, 10) : 0;
    const end = endStr ? Number.parseInt(endStr, 10) : buf.length - 1;
    if (
      Number.isNaN(start) ||
      Number.isNaN(end) ||
      start < 0 ||
      end < start ||
      start >= buf.length
    ) {
      res.status(416).setHeader('Content-Range', `bytes */${buf.length}`).end();
      return;
    }
    const clampedEnd = Math.min(end, buf.length - 1);
    const chunk = buf.subarray(start, clampedEnd + 1);
    res
      .status(206)
      .setHeader('Content-Range', `bytes ${start}-${clampedEnd}/${buf.length}`)
      .setHeader('Content-Length', String(chunk.length))
      .end(chunk);
    return;
  }

  res.status(200).setHeader('Content-Length', String(buf.length)).end(buf);
}

export function createMotionCamApp(options: MotionCamAppOptions = {}) {
  const env = options.env ?? process.env;
  const allowRemoteHttp =
    options.allowRemoteHttp ??
    (env.ALLOW_REMOTE_HTTP?.toLowerCase() === 'true' || env.ALLOW_REMOTE_HTTP === '1');
  const defaultStaticDir = path.resolve(
    path.dirname(fileURLToPath(import.meta.url)),
    '..',
    'wwwroot',
  );
  const staticDir = options.staticDir ?? defaultStaticDir;
  const now = options.now ?? (() => Math.floor(Date.now() / 1000));

  const store = new MotionCamStore(env);
  const sessions = new SessionStore(24 * 60 * 60);
  const loginLimiter = new FixedWindowRateLimiter(15, 60_000);

  const pruneTimer = setInterval(() => {
    const current = now();
    store.pruneStaleFrames(current);
    sessions.prune(current);
  }, 30_000);
  pruneTimer.unref();

  const app = express();
  app.set('trust proxy', 1);
  app.disable('x-powered-by');

  // Security headers (iframe-compatible for AI Studio preview)
  app.use((req, res, next) => {
    res.setHeader('X-Content-Type-Options', 'nosniff');
    if (req.path.startsWith('/api')) {
      res.setHeader('Cache-Control', 'no-store');
    }
    res.setHeader(
      'Content-Security-Policy',
      "default-src 'self'; img-src 'self' blob: data:; media-src 'self' blob:; style-src 'self' 'unsafe-inline' https://fonts.googleapis.com; font-src 'self' https://fonts.gstatic.com; script-src 'self'; base-uri 'none'",
    );
    next();
  });

  // Static dashboard assets
  app.use(express.static(staticDir));

  // Parse JSON for standard API calls (2 MiB limit matching Kestrel config)
  const jsonParser = express.json({ limit: '2mb' });

  // Authenticate session cookie on every API request
  app.use('/api', (req, res, next) => {
    const cookies = parseCookies(req.headers.cookie);
    const token = cookies[SESSION_COOKIE];
    if (token) {
      const session = sessions.get(token, now());
      if (session) {
        const user = store.findUserById(session.userId);
        if (!user || user.disabled) {
          sessions.revoke(token);
          appendCookie(res, buildCookieHeader(SESSION_COOKIE, '', isSecureRequest(req), 0));
          res.status(401).json({ error: 'حساب کاربری غیرفعال یا حذف شده است.' });
          return;
        }
        req.authUser = user;
        req.sessionToken = token;
      }
    }
    next();
  });

  // CSRF + Origin check for non-GET browser API routes (excluding /api/device/*)
  app.use('/api', (req, res, next) => {
    if (req.method === 'GET' || req.method === 'HEAD' || req.path.startsWith('/device')) {
      next();
      return;
    }

    const originHeader = req.headers.origin;
    if (typeof originHeader === 'string' && originHeader.length > 0 && originHeader !== 'null') {
      try {
        const originHost = new URL(originHeader).host.toLowerCase();
        const expectedHost = getRequestHost(req).toLowerCase();
        if (originHost !== expectedHost) {
          res.status(403).json({ error: 'درخواست از مبدأ نامعتبر رد شد.' });
          return;
        }
      } catch {
        res.status(403).json({ error: 'درخواست از مبدأ نامعتبر رد شد.' });
        return;
      }
    }

    const cookies = parseCookies(req.headers.cookie);
    const cookieToken = cookies[CSRF_COOKIE];
    const headerToken = req.headers['x-csrf-token'];
    if (
      !cookieToken ||
      typeof headerToken !== 'string' ||
      headerToken.length === 0 ||
      !safeEqualStrings(cookieToken, headerToken)
    ) {
      res.status(400).json({ error: 'نشست امنیتی منقضی شده؛ صفحه را رفرش کنید.' });
      return;
    }
    next();
  });

  function requireAuth(req: Request, res: Response, next: NextFunction): void {
    if (!req.authUser) {
      res.status(401).json({ error: 'ابتدا وارد حساب کاربری شوید.' });
      return;
    }
    next();
  }

  function requireAdmin(req: Request, res: Response, next: NextFunction): void {
    if (!req.authUser) {
      res.status(401).json({ error: 'ابتدا وارد حساب کاربری شوید.' });
      return;
    }
    if (!req.authUser.admin) {
      res.status(403).json({ error: 'فقط سوپر ادمین به این بخش دسترسی دارد.' });
      return;
    }
    next();
  }

  function getDeviceCamera(req: Request) {
    const auth = req.headers.authorization;
    if (!auth || !auth.toLowerCase().startsWith('bearer ') || auth.length > 256) return null;
    const rawToken = auth.slice(7);
    return store.findCameraByToken(rawToken);
  }

  // ======================== AUTH & SETUP ========================

  app.get('/api/csrf', (req, res) => {
    const cookies = parseCookies(req.headers.cookie);
    let token = cookies[CSRF_COOKIE];
    if (!token || token.length < 32) {
      token = generateRandomToken(32);
      appendCookie(res, buildCookieHeader(CSRF_COOKIE, token, isSecureRequest(req)));
    }
    res.json({
      token,
      suggestedUrl: suggestBaseUrl(req),
      needsAdminSetup: store.needsAdminSetup(),
      defaultAdminUser: store.getDefaultAdminUsername(),
    });
  });

  app.post('/api/setup/admin', jsonParser, (req, res) => {
    if (!store.needsAdminSetup()) {
      res.status(409).json({ error: 'حساب سوپر ادمین قبلاً راه‌اندازی شده است.' });
      return;
    }
    const username = typeof req.body?.username === 'string' ? req.body.username.trim() : '';
    const password = typeof req.body?.password === 'string' ? req.body.password : '';
    if (!isValidUsername(username)) {
      res.status(400).json({
        error: 'نام کاربری باید بین ۳ تا ۶۴ نویسه و فقط شامل حروف انگلیسی، عدد یا . _ - باشد.',
      });
      return;
    }
    if (!isValidPassword(password)) {
      res.status(400).json({ error: 'رمز عبور باید بین ۶ تا ۲۵۶ کاراکتر باشد.' });
      return;
    }
    const admin = store.claimInitialAdmin(username, password);
    if (!admin) {
      res.status(409).json({ error: 'حساب سوپر ادمین قبلاً راه‌اندازی شده است.' });
      return;
    }
    const sessionToken = sessions.create(admin.id, now());
    appendCookie(
      res,
      buildCookieHeader(SESSION_COOKIE, sessionToken, isSecureRequest(req), 24 * 60 * 60),
    );
    res.json({ ok: true, username: admin.username, admin: true });
  });

  app.get('/api/me', (req, res) => {
    if (!req.authUser) {
      res.status(401).end();
      return;
    }
    res.json({
      id: req.authUser.id,
      username: req.authUser.username,
      admin: req.authUser.admin,
      suggestedUrl: suggestBaseUrl(req),
    });
  });

  app.post('/api/login', jsonParser, (req, res) => {
    const ip = req.ip || req.socket.remoteAddress || 'unknown';
    if (!loginLimiter.allow(ip)) {
      res.status(429).json({ error: 'تعداد تلاش‌های ورود بیش از حد مجاز است. کمی بعد تلاش کنید.' });
      return;
    }

    const username = typeof req.body?.username === 'string' ? req.body.username.trim() : '';
    const password = typeof req.body?.password === 'string' ? req.body.password : '';
    if (username.length < 3 || username.length > 64 || !isValidPassword(password)) {
      res.status(400).json({ error: 'نام کاربری یا رمز عبور معتبر نیست.' });
      return;
    }

    const auth = store.authenticateUser(username, password);
    if (!auth.ok) {
      res.status(auth.status).json({ error: auth.error });
      return;
    }

    const sessionToken = sessions.create(auth.user.id, now());
    appendCookie(
      res,
      buildCookieHeader(SESSION_COOKIE, sessionToken, isSecureRequest(req), 24 * 60 * 60),
    );
    res.json({ ok: true, username: auth.user.username, admin: auth.user.admin });
  });

  app.post('/api/logout', requireAuth, (req, res) => {
    sessions.revoke(req.sessionToken);
    appendCookie(res, buildCookieHeader(SESSION_COOKIE, '', isSecureRequest(req), 0));
    res.json({ ok: true });
  });

  app.post('/api/me/password', requireAuth, jsonParser, (req, res) => {
    const currentPassword =
      typeof req.body?.currentPassword === 'string' ? req.body.currentPassword : '';
    const newPassword = typeof req.body?.newPassword === 'string' ? req.body.newPassword : '';
    if (!isValidPassword(newPassword)) {
      res.status(400).json({ error: 'رمز عبور جدید باید حداقل ۶ کاراکتر باشد.' });
      return;
    }
    const result = store.changeOwnPassword(req.authUser!.id, currentPassword, newPassword);
    if (!result.ok) {
      res.status(result.status).json({ error: result.error });
      return;
    }
    res.json({ ok: true });
  });

  // ======================== CAMERAS ========================

  app.get('/api/cameras', requireAuth, (req, res) => {
    res.json(store.listCamerasForOwner(req.authUser!.id, now()));
  });

  app.post('/api/cameras', requireAuth, jsonParser, async (req, res) => {
    const rawUrl = typeof req.body?.serverUrl === 'string' ? req.body.serverUrl.trim() : '';
    const baseUrl = (rawUrl || suggestBaseUrl(req)).replace(/\/+$/, '');
    if (!isValidPairUrl(baseUrl, allowRemoteHttp, getRequestOrigin(req))) {
      res.status(400).json({ error: 'آدرس HTTPS قابل دسترس برای گوشی وارد کنید.' });
      return;
    }
    const name = typeof req.body?.name === 'string' ? req.body.name.trim() : '';
    if (!isValidCameraName(name)) {
      res.status(400).json({ error: 'نام دوربین باید بین ۱ تا ۸۰ نویسه باشد.' });
      return;
    }
    const { camera, token } = store.createCamera(req.authUser!.id, name);
    const qrSvg = await generateQrSvg(baseUrl, camera.name, token);
    res.json({ id: camera.id, name: camera.name, token, serverUrl: baseUrl, qrSvg });
  });

  app.post('/api/cameras/qr', requireAuth, jsonParser, async (req, res) => {
    const url = (typeof req.body?.serverUrl === 'string' ? req.body.serverUrl : '')
      .trim()
      .replace(/\/+$/, '');
    const name = (typeof req.body?.name === 'string' ? req.body.name : '').trim();
    const token = (typeof req.body?.token === 'string' ? req.body.token : '')
      .trim()
      .toUpperCase();
    if (
      !isValidPairUrl(url, allowRemoteHttp, getRequestOrigin(req)) ||
      !isValidCameraName(name) ||
      !isValidHexToken(token)
    ) {
      res.status(400).json({ error: 'اطلاعات ساخت QR ناقص است.' });
      return;
    }
    const cam = store.findOwnedCameraByToken(req.authUser!.id, token);
    if (!cam) {
      res.status(404).end();
      return;
    }
    const qrSvg = await generateQrSvg(url, cam.name, token);
    res.json({ qrSvg });
  });

  app.post('/api/cameras/:id/rename', requireAuth, jsonParser, (req, res) => {
    const camId = paramStr(req.params.id);
    const name = typeof req.body?.name === 'string' ? req.body.name.trim() : '';
    if (!isValidCameraName(name)) {
      res.status(400).json({ error: 'نام دوربین معتبر نیست.' });
      return;
    }
    if (!store.renameCamera(req.authUser!.id, camId, name)) {
      res.status(404).end();
      return;
    }
    res.json({ ok: true });
  });

  app.post('/api/cameras/:id/rotate', requireAuth, jsonParser, async (req, res) => {
    const camId = paramStr(req.params.id);
    if (!store.ownsCamera(req.authUser!.id, camId)) {
      res.status(404).end();
      return;
    }
    const rawUrl = typeof req.body?.serverUrl === 'string' ? req.body.serverUrl.trim() : '';
    const baseUrl = (rawUrl || suggestBaseUrl(req)).replace(/\/+$/, '');
    if (!isValidPairUrl(baseUrl, allowRemoteHttp, getRequestOrigin(req))) {
      res.status(400).json({ error: 'آدرس HTTPS قابل دسترس برای گوشی وارد کنید.' });
      return;
    }
    const rotated = store.rotateCameraToken(req.authUser!.id, camId, now());
    if (!rotated) {
      res.status(404).end();
      return;
    }
    const qrSvg = await generateQrSvg(baseUrl, rotated.camera.name, rotated.token);
    res.json({
      id: rotated.camera.id,
      name: rotated.camera.name,
      token: rotated.token,
      serverUrl: baseUrl,
      qrSvg,
    });
  });

  app.post('/api/cameras/:id/delete', requireAuth, (req, res) => {
    if (!store.deleteCamera(req.authUser!.id, paramStr(req.params.id))) {
      res.status(404).end();
      return;
    }
    res.json({ ok: true });
  });

  app.post('/api/cameras/:id/settings', requireAuth, jsonParser, (req, res) => {
    const threshold = Number(req.body?.threshold);
    const tailSeconds = Number(req.body?.tailSeconds);
    if (
      !Number.isInteger(threshold) ||
      threshold < 1 ||
      threshold > 200 ||
      !Number.isInteger(tailSeconds) ||
      tailSeconds < 1 ||
      tailSeconds > 86400
    ) {
      res.status(400).json({ error: 'مقدار تنظیمات معتبر نیست.' });
      return;
    }
    const result = store.updateCameraDesiredSettings(
      req.authUser!.id,
      paramStr(req.params.id),
      threshold,
      tailSeconds,
      now(),
    );
    if (result === 'not_found') {
      res.status(404).end();
      return;
    }
    if (result === 'conflict') {
      res.status(409).json({
        error: 'دوربین آفلاین است یا اجازهٔ تغییر تنظیمات از سرور در گوشی فعال نیست.',
      });
      return;
    }
    res.json({ ok: true });
  });

  app.get('/api/cameras/:id/frame', requireAuth, (req, res) => {
    const camId = paramStr(req.params.id);
    if (!store.ownsCamera(req.authUser!.id, camId)) {
      res.status(404).end();
      return;
    }
    const state = store.getOrCreateFrameState(camId);
    const current = now();
    state.lastViewer = current;
    res.setHeader('Cache-Control', 'no-store');
    if (state.image && current - state.lastFrame < 10) {
      res.status(200).setHeader('Content-Type', 'image/jpeg').end(state.image);
      return;
    }
    res.status(204).end();
  });

  // ======================== EVENTS & STORAGE ========================

  app.get('/api/events', requireAuth, (req, res) => {
    const cameraFilter = typeof req.query.cameraId === 'string' ? req.query.cameraId.trim() : '';
    if (cameraFilter && !store.ownsCamera(req.authUser!.id, cameraFilter)) {
      res.status(404).end();
      return;
    }
    res.json(store.listEventsForOwner(req.authUser!.id, cameraFilter || undefined));
  });

  app.post('/api/events/clear', requireAuth, (req, res) => {
    store.clearEventsForOwner(req.authUser!.id);
    res.json({ ok: true });
  });

  app.get('/api/storage', requireAuth, (req, res) => {
    res.json(store.getStorageSummary(req.authUser!.id, req.authUser!.admin));
  });

  // ======================== CLIPS & VOICE (OWNER) ========================

  app.get('/api/cameras/:id/clips', requireAuth, (req, res) => {
    const camId = paramStr(req.params.id);
    if (!store.ownsCamera(req.authUser!.id, camId)) {
      res.status(404).end();
      return;
    }
    if (req.query.meta === '1') {
      res.json(store.listClipsWithMeta(camId));
      return;
    }
    res.json(store.listClips(camId));
  });

  app.get('/api/cameras/:id/clips/:name', requireAuth, (req, res) => {
    const camId = paramStr(req.params.id);
    const clipName = paramStr(req.params.name);
    if (!store.ownsCamera(req.authUser!.id, camId)) {
      res.status(404).end();
      return;
    }
    const clip = store.getClip(camId, clipName);
    if (!clip) {
      res.status(404).end();
      return;
    }
    sendBinaryWithRange(req, res, clip.video, 'video/mp4');
  });

  app.post('/api/cameras/:id/clips/:name/delete', requireAuth, (req, res) => {
    const camId = paramStr(req.params.id);
    const clipName = paramStr(req.params.name);
    if (!store.ownsCamera(req.authUser!.id, camId)) {
      res.status(404).end();
      return;
    }
    if (!store.deleteClip(camId, clipName)) {
      res.status(404).end();
      return;
    }
    res.status(204).end();
  });

  app.post(
    '/api/cameras/:id/voice',
    requireAuth,
    express.raw({ type: '*/*', limit: 262_144 }),
    (req, res) => {
      const camId = paramStr(req.params.id);
      if (!store.ownsCamera(req.authUser!.id, camId)) {
        res.status(404).end();
        return;
      }
      const data = Buffer.isBuffer(req.body) ? req.body : Buffer.alloc(0);
      if (data.length < 1 || data.length > 262_144) {
        res.status(400).end();
        return;
      }
      const state = store.getOrCreateFrameState(camId);
      state.voice = data;
      state.voiceTime = now();
      res.status(204).end();
    },
  );

  // ======================== DEVICE ENDPOINTS (BEARER TOKEN) ========================

  app.get('/api/device/poll', (req, res) => {
    const camera = getDeviceCamera(req);
    if (!camera) {
      res.status(401).end();
      return;
    }
    const allow = req.query.allow === '1';
    const threshold = Number.parseInt(String(req.query.threshold ?? '0'), 10) || 0;
    const tail = Number.parseInt(String(req.query.tail ?? '0'), 10) || 0;
    const ack = Number.parseInt(String(req.query.ack ?? '0'), 10) || 0;
    const epoch = Number.parseInt(String(req.query.epoch ?? '0'), 10) || 0;
    const rawMotion = typeof req.query.motion === 'string' ? req.query.motion.trim() : '';
    const motion = isValidUuid(rawMotion) ? rawMotion.toLowerCase() : null;

    const payload = store.devicePoll(
      camera,
      { allow, threshold, tail, ack, epoch, motion },
      now(),
    );
    res.json(payload);
  });

  app.post(
    '/api/device/frame',
    express.raw({ type: '*/*', limit: 1_500_000 }),
    (req, res) => {
      const camera = getDeviceCamera(req);
      if (!camera) {
        res.status(401).end();
        return;
      }
      const state = store.getOrCreateFrameState(camera.id);
      const current = now();
      if (current - state.lastViewer >= 6) {
        res.status(204).end();
        return;
      }
      const contentType = (req.headers['content-type'] || '').split(';')[0].trim().toLowerCase();
      const image = Buffer.isBuffer(req.body) ? req.body : Buffer.alloc(0);
      if (
        contentType !== 'image/jpeg' ||
        image.length < 4 ||
        image.length > 1_500_000 ||
        !isValidJpeg(image)
      ) {
        res.status(400).end();
        return;
      }
      if (now() - state.lastViewer < 6) {
        state.image = image;
        state.lastFrame = now();
      }
      res.status(204).end();
    },
  );

  app.post(
    '/api/device/clips/:name',
    express.raw({ type: '*/*', limit: 32 * 1024 * 1024 }),
    (req, res) => {
      const camera = getDeviceCamera(req);
      if (!camera) {
        res.status(401).end();
        return;
      }
      const name = paramStr(req.params.name);
      const contentType = (req.headers['content-type'] || '').split(';')[0].trim().toLowerCase();
      const video = Buffer.isBuffer(req.body) ? req.body : Buffer.alloc(0);
      if (
        !isValidClipName(name) ||
        contentType !== 'video/mp4' ||
        video.length < 12 ||
        video.length > 32 * 1024 * 1024 ||
        !isValidMp4(video)
      ) {
        res.status(400).end();
        return;
      }
      const result = store.saveClip(camera.id, name, video, now());
      if (result === 'quota') {
        res.status(507).end();
        return;
      }
      res.status(204).end();
    },
  );

  app.get('/api/device/voice', (req, res) => {
    const camera = getDeviceCamera(req);
    if (!camera) {
      res.status(401).end();
      return;
    }
    const state = store.getFrameState(camera.id);
    if (!state || !state.voice) {
      res.status(204).end();
      return;
    }
    const data = state.voice;
    state.voice = null;
    res.setHeader('Cache-Control', 'no-store');
    if (now() - state.voiceTime < 15) {
      res.status(200).setHeader('Content-Type', 'application/octet-stream').end(data);
      return;
    }
    res.status(204).end();
  });

  // ======================== APP RELEASE (APK) ========================

  app.get('/api/app-release', (_req, res) => {
    res.json({ available: store.hasApkRelease() });
  });

  app.get('/downloads/MotionCam.apk', (req, res) => {
    const apk = store.getApkRelease();
    if (!apk) {
      res.status(404).end();
      return;
    }
    sendBinaryWithRange(req, res, apk, 'application/vnd.android.package-archive', 'MotionCam.apk');
  });

  app.post(
    '/api/admin/app-release',
    requireAdmin,
    express.raw({ type: '*/*', limit: 128 * 1024 * 1024 }),
    (req, res) => {
      const data = Buffer.isBuffer(req.body) ? req.body : Buffer.alloc(0);
      if (data.length === 0 || !zipHasNonEmptyEntry(data, 'AndroidManifest.xml')) {
        res.status(400).end();
        return;
      }
      store.setApkRelease(data);
      res.status(204).end();
    },
  );

  // ======================== SUPER ADMIN ENDPOINTS ========================

  app.get('/api/admin/quota', requireAdmin, (_req, res) => {
    res.json(store.getQuotaMib());
  });

  app.post('/api/admin/quota', requireAdmin, jsonParser, (req, res) => {
    const mib = Number(req.body?.mib);
    if (!Number.isInteger(mib) || mib < 1 || mib > 1_048_576) {
      res.status(400).json({ error: 'مقدار سهمیه معتبر نیست.' });
      return;
    }
    store.setQuotaMib(mib);
    res.status(204).end();
  });

  app.get('/api/admin/users', requireAdmin, (_req, res) => {
    res.json(store.listUsersWithStats(now()));
  });

  app.post('/api/admin/users', requireAdmin, jsonParser, (req, res) => {
    const username = typeof req.body?.username === 'string' ? req.body.username.trim() : '';
    const password = typeof req.body?.password === 'string' ? req.body.password : '';
    if (!isValidUsername(username)) {
      res.status(400).json({
        error: 'نام کاربری باید بین ۳ تا ۶۴ نویسه و فقط شامل حروف انگلیسی، عدد یا . _ - باشد.',
      });
      return;
    }
    if (!isValidPassword(password)) {
      res.status(400).json({ error: 'رمز عبور باید حداقل ۶ کاراکتر باشد.' });
      return;
    }
    const created = store.createUser(username, password);
    if (!created) {
      res.status(409).json({ error: 'این نام کاربری قبلاً ثبت شده است.' });
      return;
    }
    res.json({ ok: true });
  });

  app.post('/api/admin/users/:id/status', requireAdmin, jsonParser, (req, res) => {
    const targetId = Number.parseInt(paramStr(req.params.id), 10);
    if (!Number.isSafeInteger(targetId)) {
      res.status(404).end();
      return;
    }
    if (targetId === req.authUser!.id) {
      res.status(400).json({ error: 'نمی‌توانید حساب خودتان را مسدود کنید.' });
      return;
    }
    const disabled = Boolean(req.body?.disabled);
    if (!store.setUserDisabled(targetId, disabled)) {
      res.status(404).json({ error: 'کاربر یافت نشد یا مدیرکل است.' });
      return;
    }
    if (disabled) {
      sessions.revokeForUser(targetId);
    }
    res.json({ ok: true });
  });

  app.post('/api/admin/users/:id/password', requireAdmin, jsonParser, (req, res) => {
    const targetId = Number.parseInt(paramStr(req.params.id), 10);
    if (!Number.isSafeInteger(targetId)) {
      res.status(404).end();
      return;
    }
    const password = typeof req.body?.password === 'string' ? req.body.password : '';
    if (!isValidPassword(password)) {
      res.status(400).json({ error: 'رمز عبور جدید باید حداقل ۶ کاراکتر باشد.' });
      return;
    }
    if (!store.resetUserPassword(targetId, password)) {
      res.status(404).json({ error: 'کاربر پیدا نشد.' });
      return;
    }
    res.json({ ok: true });
  });

  app.post('/api/admin/users/:id/delete', requireAdmin, (req, res) => {
    const targetId = Number.parseInt(paramStr(req.params.id), 10);
    if (!Number.isSafeInteger(targetId)) {
      res.status(404).end();
      return;
    }
    if (targetId === req.authUser!.id) {
      res.status(400).json({ error: 'نمی‌توانید حساب خودتان را حذف کنید.' });
      return;
    }
    if (!store.deleteUser(targetId)) {
      res.status(404).json({ error: 'کاربر یافت نشد یا سوپر ادمین است.' });
      return;
    }
    sessions.revokeForUser(targetId);
    res.json({ ok: true });
  });

  // Handle payload-too-large errors cleanly
  app.use((err: unknown, _req: Request, res: Response, next: NextFunction) => {
    if (
      err &&
      typeof err === 'object' &&
      'type' in err &&
      (err as { type?: string }).type === 'entity.too.large'
    ) {
      res.status(413).json({ error: 'حجم فایل یا درخواست بیش از حد مجاز است.' });
      return;
    }
    if (
      err &&
      typeof err === 'object' &&
      'type' in err &&
      (err as { type?: string }).type === 'entity.parse.failed'
    ) {
      res.status(400).json({ error: 'ساختار JSON درخواست نامعتبر است.' });
      return;
    }
    next(err);
  });

  return {
    app,
    store,
    cleanup: () => clearInterval(pruneTimer),
  };
}
