import {
  generateCameraId,
  generateCameraToken,
  hashPassword,
  hashToken,
  isValidPassword,
  isValidUsername,
  verifyPassword,
} from './security.ts';

export interface UserRecord {
  id: number;
  username: string;
  passwordHash: string;
  admin: boolean;
  disabled: boolean;
}

export interface CameraRecord {
  id: string;
  owner: number;
  name: string;
  tokenHash: string;
  lastSeen: number;
  allowRemote: boolean;
  threshold: number;
  tailSeconds: number;
  desiredThreshold: number | null;
  desiredTail: number | null;
  revision: number;
  consentEpoch: number;
}

export interface ClipRecord {
  camera: string;
  name: string;
  created: number;
  bytes: number;
  video: Buffer;
}

export interface FrameState {
  image: Buffer | null;
  voice: Buffer | null;
  motion: string | null;
  lastViewer: number;
  lastFrame: number;
  voiceTime: number;
  motionTime: number;
}

export type ActivityEventType = 'motion' | 'clip' | 'online' | 'rotate' | 'settings';

export interface ActivityEvent {
  id: string;
  owner: number;
  cameraId: string;
  cameraName: string;
  type: ActivityEventType;
  detail: string;
  timestamp: number;
}

const MAX_EVENTS_PER_OWNER = 100;

export class MotionCamStore {
  private nextUserId = 1;
  private nextEventId = 1;
  private readonly users = new Map<number, UserRecord>();
  private readonly cameras = new Map<string, CameraRecord>();
  private readonly clips = new Map<string, Map<string, ClipRecord>>();
  private readonly frames = new Map<string, FrameState>();
  private readonly events = new Map<number, ActivityEvent[]>();
  private archiveQuotaMib = 1024;
  private apkRelease: Buffer | null = null;
  private envAdminConfigured = false;
  private defaultAdminUsername = 'admin';

  constructor(env: NodeJS.ProcessEnv = process.env) {
    this.initFromEnv(env);
  }

  private initFromEnv(env: NodeJS.ProcessEnv): void {
    const configuredName = env.MOTIONCAM_ADMIN_USER?.trim();
    const configuredPassword = env.MOTIONCAM_ADMIN_PASSWORD;
    this.defaultAdminUsername =
      configuredName && isValidUsername(configuredName) ? configuredName : 'admin';

    if (configuredPassword && configuredPassword.length > 0) {
      if (!isValidUsername(this.defaultAdminUsername) || !isValidPassword(configuredPassword)) {
        throw new Error(
          'Use a valid MOTIONCAM_ADMIN_USER (3-64 chars) and MOTIONCAM_ADMIN_PASSWORD (6-256 chars).',
        );
      }
      const existing = this.findUserByUsername(this.defaultAdminUsername);
      if (existing) {
        if (!existing.admin) {
          throw new Error(
            'The configured administrator username already belongs to an existing account. Choose a different MOTIONCAM_ADMIN_USER.',
          );
        }
        existing.passwordHash = hashPassword(configuredPassword);
        existing.disabled = false;
      } else {
        this.insertUser(this.defaultAdminUsername, configuredPassword, true);
      }
      this.envAdminConfigured = true;
    }
  }

  needsAdminSetup(): boolean {
    if (this.envAdminConfigured) return false;
    for (const user of this.users.values()) {
      if (user.admin) return false;
    }
    return true;
  }

  getDefaultAdminUsername(): string {
    return this.defaultAdminUsername;
  }

  claimInitialAdmin(username: string, password: string): UserRecord | null {
    if (!this.needsAdminSetup()) return null;
    if (this.findUserByUsername(username)) return null;
    return this.insertUser(username, password, true);
  }

  private insertUser(username: string, password: string, admin: boolean): UserRecord {
    const record: UserRecord = {
      id: this.nextUserId++,
      username,
      passwordHash: hashPassword(password),
      admin,
      disabled: false,
    };
    this.users.set(record.id, record);
    return record;
  }

  findUserById(id: number): UserRecord | null {
    return this.users.get(id) ?? null;
  }

  findUserByUsername(username: string): UserRecord | null {
    const needle = username.toLowerCase();
    for (const user of this.users.values()) {
      if (user.username.toLowerCase() === needle) return user;
    }
    return null;
  }

  authenticateUser(
    username: string,
    password: string,
  ): { ok: true; user: UserRecord } | { ok: false; status: 401 | 403; error: string } {
    const user = this.findUserByUsername(username);
    if (!user) {
      return { ok: false, status: 401, error: 'نام کاربری یا رمز عبور اشتباه است.' };
    }
    if (user.disabled) {
      return { ok: false, status: 403, error: 'این حساب کاربری توسط سوپر ادمین غیرفعال شده است.' };
    }
    if (!verifyPassword(password, user.passwordHash)) {
      return { ok: false, status: 401, error: 'نام کاربری یا رمز عبور اشتباه است.' };
    }
    return { ok: true, user };
  }

  changeOwnPassword(
    userId: number,
    currentPassword: string,
    newPassword: string,
  ): { ok: true } | { ok: false; status: 400 | 401; error: string } {
    const user = this.users.get(userId);
    if (!user) return { ok: false, status: 401, error: 'نشست کاربری معتبر نیست.' };
    if (!verifyPassword(currentPassword, user.passwordHash)) {
      return { ok: false, status: 400, error: 'رمز عبور فعلی اشتباه است.' };
    }
    user.passwordHash = hashPassword(newPassword);
    return { ok: true };
  }

  createUser(username: string, password: string): UserRecord | null {
    if (this.findUserByUsername(username)) return null;
    return this.insertUser(username, password, false);
  }

  setUserDisabled(targetId: number, disabled: boolean): boolean {
    const user = this.users.get(targetId);
    if (!user || user.admin) return false;
    user.disabled = disabled;
    return true;
  }

  resetUserPassword(targetId: number, newPassword: string): boolean {
    const user = this.users.get(targetId);
    if (!user) return false;
    user.passwordHash = hashPassword(newPassword);
    return true;
  }

  deleteUser(targetId: number): boolean {
    const user = this.users.get(targetId);
    if (!user || user.admin) return false;
    for (const cam of [...this.cameras.values()]) {
      if (cam.owner === targetId) {
        this.cameras.delete(cam.id);
        this.clips.delete(cam.id);
        this.frames.delete(cam.id);
      }
    }
    this.events.delete(targetId);
    this.users.delete(targetId);
    return true;
  }

  listUsersWithStats(nowSec: number): Array<{
    id: number;
    username: string;
    admin: boolean;
    disabled: boolean;
    cameras: number;
    onlineCameras: number;
  }> {
    const list = [...this.users.values()].map((u) => {
      let cameras = 0;
      let onlineCameras = 0;
      for (const cam of this.cameras.values()) {
        if (cam.owner === u.id) {
          cameras += 1;
          if (nowSec - cam.lastSeen < 15) onlineCameras += 1;
        }
      }
      return {
        id: u.id,
        username: u.username,
        admin: u.admin,
        disabled: u.disabled,
        cameras,
        onlineCameras,
      };
    });
    list.sort((a, b) => {
      if (a.admin !== b.admin) return a.admin ? -1 : 1;
      return a.username.localeCompare(b.username, undefined, { sensitivity: 'base' });
    });
    return list;
  }

  // ======================== ACTIVITY EVENTS ========================

  recordEvent(
    owner: number,
    cameraId: string,
    cameraName: string,
    type: ActivityEventType,
    detail: string,
    timestamp: number,
  ): void {
    let list = this.events.get(owner);
    if (!list) {
      list = [];
      this.events.set(owner, list);
    }
    list.unshift({
      id: String(this.nextEventId++),
      owner,
      cameraId,
      cameraName,
      type,
      detail,
      timestamp,
    });
    if (list.length > MAX_EVENTS_PER_OWNER) {
      list.length = MAX_EVENTS_PER_OWNER;
    }
  }

  listEventsForOwner(owner: number, cameraId?: string): ActivityEvent[] {
    const list = this.events.get(owner) ?? [];
    if (!cameraId) return list.slice();
    return list.filter((e) => e.cameraId === cameraId);
  }

  clearEventsForOwner(owner: number): void {
    this.events.delete(owner);
  }

  // ======================== CAMERAS ========================

  ownsCamera(userId: number, cameraId: string): boolean {
    const cam = this.cameras.get(cameraId);
    return cam !== undefined && cam.owner === userId;
  }

  findCameraByToken(rawToken: string): CameraRecord | null {
    const normalized = rawToken.trim().toUpperCase();
    const digest = hashToken(normalized);
    for (const cam of this.cameras.values()) {
      if (cam.tokenHash === digest) {
        const owner = this.users.get(cam.owner);
        if (!owner || owner.disabled) return null;
        return cam;
      }
    }
    return null;
  }

  findOwnedCameraByToken(userId: number, rawToken: string): CameraRecord | null {
    const normalized = rawToken.trim().toUpperCase();
    const digest = hashToken(normalized);
    for (const cam of this.cameras.values()) {
      if (cam.owner === userId && cam.tokenHash === digest) return cam;
    }
    return null;
  }

  listCamerasForOwner(userId: number, nowSec: number): Array<{
    motion: string | null;
    id: string;
    name: string;
    online: boolean;
    lastSeen: number;
    allowRemote: boolean;
    threshold: number;
    tailSeconds: number;
    clipCount: number;
  }> {
    const list = [...this.cameras.values()]
      .filter((c) => c.owner === userId)
      .sort((a, b) => a.name.localeCompare(b.name))
      .map((c) => {
        const state = this.frames.get(c.id);
        const motion = state && nowSec - state.motionTime < 12 ? state.motion : null;
        const clipCount = this.clips.get(c.id)?.size ?? 0;
        return {
          motion,
          id: c.id,
          name: c.name,
          online: nowSec - c.lastSeen < 15,
          lastSeen: c.lastSeen,
          allowRemote: c.allowRemote,
          threshold: c.threshold,
          tailSeconds: c.tailSeconds,
          clipCount,
        };
      });
    return list;
  }

  createCamera(ownerId: number, name: string): { camera: CameraRecord; token: string } {
    const id = generateCameraId();
    const token = generateCameraToken();
    const camera: CameraRecord = {
      id,
      owner: ownerId,
      name,
      tokenHash: hashToken(token),
      lastSeen: 0,
      allowRemote: false,
      threshold: 80,
      tailSeconds: 10,
      desiredThreshold: null,
      desiredTail: null,
      revision: 0,
      consentEpoch: 0,
    };
    this.cameras.set(id, camera);
    return { camera, token };
  }

  renameCamera(ownerId: number, cameraId: string, name: string): boolean {
    const cam = this.cameras.get(cameraId);
    if (!cam || cam.owner !== ownerId) return false;
    cam.name = name;
    return true;
  }

  rotateCameraToken(
    ownerId: number,
    cameraId: string,
    nowSec?: number,
  ): { camera: CameraRecord; token: string } | null {
    const cam = this.cameras.get(cameraId);
    if (!cam || cam.owner !== ownerId) return null;
    const token = generateCameraToken();
    cam.tokenHash = hashToken(token);
    cam.lastSeen = 0;
    cam.allowRemote = false;
    cam.desiredThreshold = null;
    cam.desiredTail = null;
    cam.revision += 1;
    this.frames.delete(cameraId);
    if (nowSec !== undefined) {
      this.recordEvent(ownerId, cam.id, cam.name, 'rotate', 'کلید امنیتی دوربین بازنشانی شد', nowSec);
    }
    return { camera: cam, token };
  }

  deleteCamera(ownerId: number, cameraId: string): boolean {
    const cam = this.cameras.get(cameraId);
    if (!cam || cam.owner !== ownerId) return false;
    this.cameras.delete(cameraId);
    this.clips.delete(cameraId);
    this.frames.delete(cameraId);
    return true;
  }

  updateCameraDesiredSettings(
    ownerId: number,
    cameraId: string,
    threshold: number,
    tailSeconds: number,
    nowSec: number,
  ): 'ok' | 'not_found' | 'conflict' {
    const cam = this.cameras.get(cameraId);
    if (!cam || cam.owner !== ownerId) return 'not_found';
    if (!cam.allowRemote || nowSec - cam.lastSeen >= 15) return 'conflict';
    cam.desiredThreshold = threshold;
    cam.desiredTail = tailSeconds;
    cam.revision += 1;
    this.recordEvent(
      ownerId,
      cam.id,
      cam.name,
      'settings',
      `تنظیمات جدید ارسال شد (آستانه ${threshold}، ادامه ${tailSeconds}ث)`,
      nowSec,
    );
    return 'ok';
  }

  // ======================== FRAMES, DEVICE POLL, VOICE ========================

  getOrCreateFrameState(cameraId: string): FrameState {
    let state = this.frames.get(cameraId);
    if (!state) {
      state = {
        image: null,
        voice: null,
        motion: null,
        lastViewer: 0,
        lastFrame: 0,
        voiceTime: 0,
        motionTime: 0,
      };
      this.frames.set(cameraId, state);
    }
    return state;
  }

  getFrameState(cameraId: string): FrameState | undefined {
    return this.frames.get(cameraId);
  }

  devicePoll(
    camera: CameraRecord,
    params: {
      allow: boolean;
      threshold: number;
      tail: number;
      ack: number;
      epoch: number;
      motion: string | null;
    },
    nowSec: number,
  ): {
    name: string;
    watching: boolean;
    revision: number;
    threshold: number | null;
    tailSeconds: number | null;
  } {
    const wasOffline = nowSec - camera.lastSeen >= 15;
    const clampedThreshold = Math.min(200, Math.max(1, params.threshold));
    const clampedTail = Math.min(86400, Math.max(1, params.tail));

    if (!params.allow || camera.consentEpoch !== params.epoch) {
      camera.desiredThreshold = null;
      camera.desiredTail = null;
    }
    camera.lastSeen = nowSec;
    camera.allowRemote = params.allow;
    camera.threshold = clampedThreshold;
    camera.tailSeconds = clampedTail;
    camera.consentEpoch = params.epoch;

    if (wasOffline) {
      this.recordEvent(camera.owner, camera.id, camera.name, 'online', 'دوربین به سرور متصل شد', nowSec);
    }

    const wantedThreshold =
      params.allow && camera.revision > params.ack && camera.desiredThreshold !== null
        ? camera.desiredThreshold
        : null;
    const wantedTail =
      params.allow && camera.revision > params.ack && camera.desiredTail !== null
        ? camera.desiredTail
        : null;

    const state = this.getOrCreateFrameState(camera.id);
    const watching = nowSec - state.lastViewer < 6;
    if (params.motion && params.motion !== state.motion) {
      state.motion = params.motion;
      state.motionTime = nowSec;
      this.recordEvent(camera.owner, camera.id, camera.name, 'motion', 'تشخیص حرکت در محدودهٔ فعال', nowSec);
    }

    return {
      name: camera.name,
      watching,
      revision: camera.revision,
      threshold: wantedThreshold,
      tailSeconds: wantedTail,
    };
  }

  pruneStaleFrames(nowSec: number): void {
    for (const [id, state] of this.frames.entries()) {
      if (nowSec - state.lastViewer > 30 && nowSec - state.lastFrame > 30) {
        this.frames.delete(id);
      }
    }
  }

  // ======================== CLIPS & QUOTA ========================

  getQuotaMib(): number {
    return this.archiveQuotaMib;
  }

  setQuotaMib(mib: number): void {
    this.archiveQuotaMib = mib;
  }

  getTotalClipBytes(): number {
    let total = 0;
    for (const camClips of this.clips.values()) {
      for (const clip of camClips.values()) total += clip.bytes;
    }
    return total;
  }

  getStorageSummary(ownerId: number, includeGlobal: boolean): {
    ownerClips: number;
    ownerBytes: number;
    quotaMib: number;
    totalBytes?: number;
    totalClips?: number;
  } {
    let ownerClips = 0;
    let ownerBytes = 0;
    let totalClips = 0;
    let totalBytes = 0;
    for (const [camId, camClips] of this.clips.entries()) {
      const cam = this.cameras.get(camId);
      for (const clip of camClips.values()) {
        totalClips += 1;
        totalBytes += clip.bytes;
        if (cam && cam.owner === ownerId) {
          ownerClips += 1;
          ownerBytes += clip.bytes;
        }
      }
    }
    if (includeGlobal) {
      return {
        ownerClips,
        ownerBytes,
        quotaMib: this.archiveQuotaMib,
        totalBytes,
        totalClips,
      };
    }
    return {
      ownerClips,
      ownerBytes,
      quotaMib: this.archiveQuotaMib,
    };
  }

  saveClip(cameraId: string, name: string, video: Buffer, nowSec: number): 'ok' | 'duplicate' | 'quota' {
    let camClips = this.clips.get(cameraId);
    if (!camClips) {
      camClips = new Map();
      this.clips.set(cameraId, camClips);
    }
    if (camClips.has(name)) return 'duplicate';
    const remaining = this.archiveQuotaMib * 1024 * 1024 - this.getTotalClipBytes();
    if (remaining < video.length) return 'quota';
    camClips.set(name, {
      camera: cameraId,
      name,
      created: nowSec,
      bytes: video.length,
      video,
    });
    const cam = this.cameras.get(cameraId);
    if (cam) {
      const kb = Math.max(1, Math.round(video.length / 1024));
      this.recordEvent(cam.owner, cam.id, cam.name, 'clip', `کلیپ جدید در آرشیو ذخیره شد (${kb} کیلوبایت)`, nowSec);
    }
    return 'ok';
  }

  listClips(cameraId: string): string[] {
    const camClips = this.clips.get(cameraId);
    if (!camClips) return [];
    return [...camClips.values()]
      .sort((a, b) => (b.created !== a.created ? b.created - a.created : b.name.localeCompare(a.name)))
      .map((c) => c.name);
  }

  listClipsWithMeta(cameraId: string): Array<{ name: string; created: number; bytes: number }> {
    const camClips = this.clips.get(cameraId);
    if (!camClips) return [];
    return [...camClips.values()]
      .sort((a, b) => (b.created !== a.created ? b.created - a.created : b.name.localeCompare(a.name)))
      .map((c) => ({ name: c.name, created: c.created, bytes: c.bytes }));
  }

  getClip(cameraId: string, name: string): ClipRecord | null {
    return this.clips.get(cameraId)?.get(name) ?? null;
  }

  deleteClip(cameraId: string, name: string): boolean {
    return this.clips.get(cameraId)?.delete(name) ?? false;
  }

  // ======================== APK RELEASE ========================

  hasApkRelease(): boolean {
    return this.apkRelease !== null;
  }

  getApkRelease(): Buffer | null {
    return this.apkRelease;
  }

  setApkRelease(data: Buffer): void {
    this.apkRelease = data;
  }
}
