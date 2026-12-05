'use strict';

let csrf = '';
let me = null;
let cameras = [];
let users = [];
let events = [];
let storageInfo = null;
let suggestedUrl = '';
let needsAdminSetup = false;
let defaultAdminUser = 'admin';
let pair = null;
let qrObjectUrl = null;
let refreshing = false;
let currentView = 'cameras';
let cameraFilter = 'all';
let singleColumn = false;
let toastTimer = null;
let confirmAction = null;

const timers = new Map();
const alarmCameras = new Set();
const seenMotion = new Map();
let alarmAudio = null;

const el = (id) => document.getElementById(id);

const VIEW_META = {
  cameras: ['دوربین‌ها', 'پایش زندهٔ درخواستی، آرشیو و کنترل دستگاه‌ها'],
  events: ['رویدادها', 'تاریخچهٔ تشخیص حرکت، اتصال و ذخیرهٔ کلیپ‌ها'],
  users: ['مدیریت کاربران', 'ساخت حساب، محدودسازی دسترسی و بازنشانی رمز'],
  server: ['آرشیو و انتشار', 'سهمیهٔ فضای ذخیره و انتشار فایل APK اندروید'],
};

const EVENT_LABELS = {
  motion: 'تشخیص حرکت',
  clip: 'ذخیرهٔ کلیپ',
  online: 'اتصال دوربین',
  rotate: 'بازنشانی کلید',
  settings: 'تغییر تنظیمات',
};

// ======================== THEME ========================

function applyTheme(theme) {
  const isLight = theme === 'light';
  document.documentElement.dataset.theme = isLight ? 'light' : 'dark';
  try {
    localStorage.setItem('motioncam.theme', isLight ? 'light' : 'dark');
  } catch {}
  const label = isLight ? 'پوسته تاریک' : 'پوسته روشن';
  if (el('themeToggle')) el('themeToggle').textContent = label;
  if (el('authThemeToggle')) el('authThemeToggle').textContent = label;
}

(function initTheme() {
  let saved = 'dark';
  try {
    saved = localStorage.getItem('motioncam.theme') || 'dark';
  } catch {}
  applyTheme(saved);
})();

function toggleTheme() {
  const current = document.documentElement.dataset.theme === 'light' ? 'light' : 'dark';
  applyTheme(current === 'light' ? 'dark' : 'light');
}

el('themeToggle').onclick = toggleTheme;
el('authThemeToggle').onclick = toggleTheme;

// ======================== TOAST & CONFIRM ========================

function message(text) {
  el('toastText').textContent = text;
  el('toast').hidden = false;
  if (toastTimer) clearTimeout(toastTimer);
  toastTimer = setTimeout(() => {
    el('toast').hidden = true;
  }, 5000);
}

el('toastClose').onclick = () => {
  el('toast').hidden = true;
};

function openConfirm(title, body, okLabel, onConfirm) {
  confirmAction = onConfirm;
  el('confirmTitle').textContent = title;
  el('confirmBody').textContent = body;
  el('confirmOkBtn').textContent = okLabel || 'تأیید';
  el('confirmDialog').showModal();
}

function closeConfirm() {
  confirmAction = null;
  el('confirmDialog').close();
}

el('confirmCancelBtn').onclick = closeConfirm;
el('cancelConfirmX').onclick = closeConfirm;
el('confirmOkBtn').onclick = async () => {
  const fn = confirmAction;
  closeConfirm();
  if (!fn) return;
  try {
    await fn();
  } catch (err) {
    message(err.message);
  }
};

// ======================== API ========================

async function api(path, method = 'GET', data) {
  const options = { method, credentials: 'same-origin', cache: 'no-store', headers: {} };
  if (method !== 'GET') {
    options.headers['X-CSRF-TOKEN'] = csrf;
    options.headers['Content-Type'] = 'application/json';
    options.body = JSON.stringify(data || {});
  }
  const r = await fetch(path, options);
  const text = await r.text();
  let body = null;
  try {
    body = text ? JSON.parse(text) : null;
  } catch {}
  if (!r.ok) throw new Error(body?.error || 'خطای ارتباط: ' + r.status);
  return body;
}

function btn(text, fn, style = 'secondary') {
  const b = document.createElement('button');
  b.type = 'button';
  b.textContent = text;
  b.className = 'btn ' + style;
  b.onclick = () => Promise.resolve().then(fn).catch((e) => message(e.message));
  return b;
}

function formatBytes(bytes) {
  if (!bytes || bytes <= 0) return '۰ بایت';
  if (bytes < 1024) return bytes.toLocaleString('fa-IR') + ' بایت';
  if (bytes < 1024 * 1024) return (bytes / 1024).toFixed(1) + ' کیلوبایت';
  return (bytes / (1024 * 1024)).toFixed(2) + ' مگابایت';
}

function formatTime(epochSec) {
  if (!epochSec) return '—';
  return new Date(epochSec * 1000).toLocaleString('fa-IR');
}

// ======================== APK RELEASE ========================

api('/api/app-release')
  .then((info) => {
    const hidden = !info.available;
    el('downloadApk').hidden = hidden;
    el('authDownloadApk').hidden = hidden;
  })
  .catch(() => {});

el('apkForm').onsubmit = async (event) => {
  event.preventDefault();
  const file = el('apkFile').files[0];
  const status = el('apkStatus');
  const submit = el('apkForm').querySelector('button[type="submit"]');
  if (!file || !file.name.toLowerCase().endsWith('.apk') || file.size > 128 * 1024 * 1024) {
    status.textContent = 'یک فایل APK معتبر تا سقف ۱۲۸ مگابایت انتخاب کنید.';
    return;
  }
  submit.disabled = true;
  status.textContent = 'در حال بارگذاری…';
  try {
    const response = await fetch('/api/admin/app-release', {
      method: 'POST',
      credentials: 'same-origin',
      headers: {
        'X-CSRF-TOKEN': csrf,
        'Content-Type': 'application/vnd.android.package-archive',
      },
      body: file,
    });
    if (!response.ok) {
      throw new Error(
        response.status === 400 ? 'فایل APK معتبر نیست.' : 'بارگذاری ناموفق بود: ' + response.status,
      );
    }
    el('downloadApk').hidden = false;
    el('authDownloadApk').hidden = false;
    el('apkForm').reset();
    status.textContent = 'نسخهٔ جدید اندروید با موفقیت منتشر شد.';
    message('فایل APK جدید منتشر شد.');
  } catch (error) {
    status.textContent = error.message;
  } finally {
    submit.disabled = false;
  }
};

// ======================== NAVIGATION ========================

function setView(view) {
  if ((view === 'users' || view === 'server') && !me?.admin) {
    view = 'cameras';
  }
  currentView = view;

  el('camerasView').hidden = view !== 'cameras';
  el('eventsView').hidden = view !== 'events';
  el('usersView').hidden = view !== 'users';
  el('serverView').hidden = view !== 'server';

  const [title, meta] = VIEW_META[view] || VIEW_META.cameras;
  el('pageTitle').textContent = title;
  el('pageMeta').textContent = meta;

  for (const node of document.querySelectorAll('[data-view]')) {
    node.classList.toggle('active', node.dataset.view === view);
  }
}

for (const node of document.querySelectorAll('[data-view]')) {
  node.onclick = () => setView(node.dataset.view);
}

// ======================== AUTH & SESSION ========================

function renderShell() {
  const signedIn = Boolean(me);
  el('auth').hidden = signedIn;
  el('dashboard').hidden = !signedIn;
  el('setupCard').hidden = !needsAdminSetup || signedIn;
  el('loginCard').hidden = needsAdminSetup || signedIn;
  if (needsAdminSetup && !el('setupUsername').value) {
    el('setupUsername').value = defaultAdminUser;
  }

  const isAdmin = Boolean(me?.admin);
  el('navUsers').hidden = !isAdmin;
  el('navServer').hidden = !isAdmin;
  el('mobNavUsers').hidden = !isAdmin;
  el('mobNavServer').hidden = !isAdmin;
  el('statUsersCell').hidden = !isAdmin;

  if (me) {
    el('who').textContent = me.username;
    el('roleBadge').textContent = isAdmin ? 'سوپرادمین' : 'کاربر';
    el('sidebarServerUrl').textContent = suggestedUrl;
  }
  setView(currentView);
}

async function start() {
  const info = await api('/api/csrf');
  csrf = info.token;
  suggestedUrl = info.suggestedUrl;
  needsAdminSetup = Boolean(info.needsAdminSetup);
  defaultAdminUser = info.defaultAdminUser || 'admin';
  try {
    me = await api('/api/me');
  } catch {
    me = null;
  }
  renderShell();
  if (me) await refresh();
}

el('setupForm').onsubmit = async (e) => {
  e.preventDefault();
  if (el('setupPassword').value !== el('setupPasswordConfirm').value) {
    message('رمز عبور و تکرار آن یکسان نیستند.');
    return;
  }
  try {
    await api('/api/setup/admin', 'POST', {
      username: el('setupUsername').value,
      password: el('setupPassword').value,
    });
    el('setupForm').reset();
    message('حساب سوپر ادمین ایجاد شد.');
    await start();
  } catch (err) {
    message(err.message);
  }
};

el('authForm').onsubmit = async (e) => {
  e.preventDefault();
  try {
    await api('/api/login', 'POST', {
      username: el('username').value,
      password: el('password').value,
    });
    el('password').value = '';
    await start();
  } catch (err) {
    message(err.message);
  }
};

el('logout').onclick = async () => {
  try {
    await api('/api/logout', 'POST');
    for (const id of timers.keys()) stopStream(id);
    closePair();
    cameras = [];
    users = [];
    events = [];
    storageInfo = null;
    currentView = 'cameras';
    el('cameras').replaceChildren();
    el('users').replaceChildren();
    el('eventsBody').replaceChildren();
    await start();
  } catch (e) {
    message(e.message);
  }
};

// ======================== URL & QR HELPERS ========================

function normalizeServerUrl(raw) {
  const u = new URL(raw);
  if (
    !(u.protocol === 'https:' || (u.protocol === 'http:' && u.origin === location.origin)) ||
    u.username ||
    u.password ||
    u.search ||
    u.hash ||
    u.pathname !== '/'
  ) {
    throw new Error('آدرس HTTPS یا آدرس HTTP همین پنل را بدون مسیر وارد کنید.');
  }
  return u.origin;
}

function drawQr(svg) {
  if (qrObjectUrl) URL.revokeObjectURL(qrObjectUrl);
  qrObjectUrl = URL.createObjectURL(new Blob([svg], { type: 'image/svg+xml' }));
  const img = document.createElement('img');
  img.src = qrObjectUrl;
  img.alt = 'QR اتصال دوربین';
  el('qrContainer').replaceChildren(img);
}

function showPair(result) {
  pair = result;
  el('pairToken').value = result.token;
  el('pairCameraName').value = result.name;
  el('pairServerUrl').value = result.serverUrl;
  drawQr(result.qrSvg);
  el('pairDialog').showModal();
}

function clearPair() {
  pair = null;
  el('pairToken').value = '';
  el('pairCameraName').value = '';
  el('pairServerUrl').value = '';
  el('qrContainer').replaceChildren();
  if (qrObjectUrl) URL.revokeObjectURL(qrObjectUrl);
  qrObjectUrl = null;
}

function closePair() {
  el('pairDialog').close();
  clearPair();
}

async function copyText(text) {
  try {
    await navigator.clipboard.writeText(text);
    message('در حافظه کپی شد.');
  } catch {
    message('مرورگر اجازهٔ کپی خودکار نداد؛ متن را دستی کپی کنید.');
  }
}

el('copyServerUrl').onclick = () => copyText(suggestedUrl);
el('copyToken').onclick = () => copyText(el('pairToken').value);
el('copyAllConfig').onclick = () => {
  if (pair) copyText(JSON.stringify({ url: pair.serverUrl, name: pair.name, token: pair.token }));
};
el('closePair').onclick = closePair;
el('closePairX').onclick = closePair;
el('pairDialog').addEventListener('close', clearPair);

el('updateQrUrl').onclick = async () => {
  try {
    if (!pair) return;
    const url = normalizeServerUrl(el('pairServerUrl').value);
    const result = await api('/api/cameras/qr', 'POST', {
      serverUrl: url,
      name: pair.name,
      token: pair.token,
    });
    pair.serverUrl = url;
    drawQr(result.qrSvg);
    message('بارکد QR بروزرسانی شد.');
  } catch (e) {
    message(e.message);
  }
};

// ======================== LIVE STREAMING & SNAPSHOT ========================

function stopStream(id) {
  const s = timers.get(id);
  if (!s) return;
  s.alive = false;
  clearTimeout(s.timer);
  s.controller?.abort();
  timers.delete(id);
  if (s.url) URL.revokeObjectURL(s.url);
  s.img.removeAttribute('src');
  s.img.hidden = true;
  s.placeholder.hidden = false;
  s.placeholder.textContent = 'نمایش زنده متوقف است';
  s.playBtn.textContent = 'پخش زنده';
  s.snapBtn.disabled = true;
}

function toggleWatch(cam, img, placeholder, playBtn, snapBtn) {
  if (timers.has(cam.id)) {
    stopStream(cam.id);
    return;
  }
  const s = { alive: true, img, placeholder, playBtn, snapBtn, url: null };
  timers.set(cam.id, s);
  playBtn.textContent = 'توقف پخش';
  placeholder.textContent = 'در انتظار دریافت تصویر دوربین…';

  const tick = async () => {
    if (!s.alive) return;
    try {
      s.controller = new AbortController();
      const r = await fetch('/api/cameras/' + encodeURIComponent(cam.id) + '/frame', {
        cache: 'no-store',
        credentials: 'same-origin',
        signal: s.controller.signal,
      });
      if (r.status === 200) {
        const blob = await r.blob();
        if (!s.alive) return;
        const url = URL.createObjectURL(blob);
        if (s.url) URL.revokeObjectURL(s.url);
        s.url = url;
        img.src = url;
        img.hidden = false;
        placeholder.hidden = true;
        snapBtn.disabled = false;
      } else if (r.status !== 204) {
        throw new Error('دسترسی به تصویر قطع شد.');
      }
    } catch (e) {
      if (s.alive) {
        message(e.message);
        stopStream(cam.id);
      }
      return;
    }
    if (s.alive) s.timer = setTimeout(tick, 350);
  };
  tick();
}

function downloadSnapshot(cam, img) {
  if (!img.naturalWidth || !img.naturalHeight) return;
  const canvas = document.createElement('canvas');
  canvas.width = img.naturalWidth;
  canvas.height = img.naturalHeight;
  const ctx = canvas.getContext('2d');
  if (!ctx) return;
  ctx.drawImage(img, 0, 0);
  canvas.toBlob((blob) => {
    if (!blob) return;
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = `${cam.name.replace(/\s+/g, '_')}_${Date.now()}.jpg`;
    a.click();
    setTimeout(() => URL.revokeObjectURL(url), 1000);
    message('عکس لحظه‌ای ذخیره شد.');
  }, 'image/jpeg', 0.92);
}

// ======================== MOTION ALARM ========================

function checkMotion(items) {
  for (const camera of items) {
    if (!camera.motion || seenMotion.get(camera.id) === camera.motion) continue;
    seenMotion.set(camera.id, camera.motion);
    if (!alarmCameras.has(camera.id)) continue;
    message('تشخیص حرکت در دوربین: ' + camera.name);
    if (alarmAudio?.state !== 'running') continue;
    const startAt = alarmAudio.currentTime;
    const tone = alarmAudio.createOscillator();
    const volume = alarmAudio.createGain();
    tone.connect(volume);
    volume.connect(alarmAudio.destination);
    volume.gain.value = 0.14;
    for (let pulse = 0; pulse < 3; pulse++) {
      tone.frequency.setValueAtTime(650, startAt + pulse * 0.4);
      tone.frequency.linearRampToValueAtTime(1100, startAt + pulse * 0.4 + 0.3);
    }
    volume.gain.linearRampToValueAtTime(0, startAt + 1.2);
    tone.start(startAt);
    tone.stop(startAt + 1.2);
  }
}

// ======================== CLIPS ARCHIVE MODAL ========================

async function openClipsModal(cam) {
  el('clipsTitle').textContent = 'آرشیو فیلم‌ها · ' + cam.name;
  el('clipPlayerWrap').hidden = true;
  el('clipVideo').pause();
  el('clipVideo').removeAttribute('src');
  el('clipsList').replaceChildren();
  el('clipsEmpty').hidden = true;
  el('clipsDialog').showModal();
  await loadClipsIntoModal(cam);
}

async function loadClipsIntoModal(cam) {
  const basePath = '/api/cameras/' + encodeURIComponent(cam.id);
  const items = await api(basePath + '/clips?meta=1');
  el('clipsList').replaceChildren();
  el('clipsEmpty').hidden = items.length > 0;
  for (const item of items) {
    const clipUrl = basePath + '/clips/' + encodeURIComponent(item.name);
    const row = document.createElement('div');
    row.className = 'clip-row';

    const info = document.createElement('div');
    info.className = 'clip-info';
    const title = document.createElement('strong');
    const tsPart = Number(item.name.split('_')[1]);
    title.textContent = Number.isFinite(tsPart) && tsPart > 1e11
      ? new Date(tsPart).toLocaleString('fa-IR')
      : formatTime(item.created);
    const sub = document.createElement('span');
    sub.textContent = `${formatBytes(item.bytes)} · ${item.name}`;
    info.append(title, sub);

    const actions = document.createElement('div');
    actions.className = 'table-actions';
    actions.append(
      btn('پخش', () => {
        el('clipPlayerWrap').hidden = false;
        el('clipPlayerName').textContent = item.name;
        el('clipDownloadLink').href = clipUrl;
        el('clipDownloadLink').download = item.name;
        el('clipVideo').src = clipUrl;
        el('clipVideo').play().catch(() => {});
      }, 'primary sm'),
      btn('حذف', () => {
        openConfirm('حذف فیلم از سرور', `فیلم «${item.name}» برای همیشه حذف شود؟`, 'حذف فیلم', async () => {
          await api(clipUrl + '/delete', 'POST');
          if (el('clipPlayerName').textContent === item.name) {
            el('clipVideo').pause();
            el('clipVideo').removeAttribute('src');
            el('clipPlayerWrap').hidden = true;
          }
          await loadClipsIntoModal(cam);
          await refresh();
          message('فیلم حذف شد.');
        });
      }, 'danger-ghost sm'),
    );

    row.append(info, actions);
    el('clipsList').append(row);
  }
}

el('closeClips').onclick = () => {
  el('clipVideo').pause();
  el('clipVideo').removeAttribute('src');
  el('clipsDialog').close();
};

// ======================== CAMERA CARDS ========================

function buildCameraCard(cam) {
  const card = document.createElement('article');
  card.className = 'camera-card' + (cam.motion ? ' motion-active' : '');

  const header = document.createElement('div');
  header.className = 'camera-header';
  const titleWrap = document.createElement('div');
  const title = document.createElement('h2');
  title.textContent = cam.name;

  const metaLine = document.createElement('div');
  metaLine.className = 'camera-meta-line';

  const dot = document.createElement('span');
  dot.className = 'live-dot' + (cam.motion ? ' motion' : cam.online ? ' online' : '');
  const statusText = document.createElement('span');
  if (cam.motion) {
    statusText.className = 'status-motion';
    statusText.textContent = 'تحریک حسگر';
  } else if (cam.online) {
    statusText.className = 'status-online';
    statusText.textContent = 'آنلاین';
  } else {
    statusText.textContent = 'آفلاین';
  }
  const sep1 = document.createElement('span');
  sep1.textContent = '·';
  const clipsInfo = document.createElement('span');
  clipsInfo.textContent = `${(cam.clipCount || 0).toLocaleString('fa-IR')} کلیپ`;
  const sep2 = document.createElement('span');
  sep2.textContent = '·';
  const remoteInfo = document.createElement('span');
  remoteInfo.textContent = cam.allowRemote ? 'تنظیم از راه دور مجاز' : 'تنظیم از راه دور بسته';

  metaLine.append(dot, statusText, sep1, clipsInfo, sep2, remoteInfo);
  titleWrap.append(title, metaLine);
  header.append(titleWrap);

  // 16:9 Live Preview Stage
  const stage = document.createElement('div');
  stage.className = 'preview-stage';
  const placeholder = document.createElement('span');
  placeholder.className = 'preview-empty';
  placeholder.textContent = cam.online ? 'برای شروع نمایش زنده کلیک کنید' : 'دوربین آفلاین است';
  const img = document.createElement('img');
  img.alt = 'تصویر زنده ' + cam.name;
  img.hidden = true;

  let angle = 0;
  let scale = 1;
  function sizeImage() {
    const turned = angle % 180 !== 0;
    img.style.width = turned ? '100cqh' : '100%';
    img.style.height = turned ? '100cqw' : '100%';
    img.style.transform = `rotate(${angle}deg) scale(${scale})`;
  }

  const overlay = document.createElement('div');
  overlay.className = 'preview-overlay';
  const tools = document.createElement('div');
  tools.className = 'preview-tools';

  const rotateBtn = document.createElement('button');
  rotateBtn.type = 'button';
  rotateBtn.className = 'overlay-btn';
  rotateBtn.textContent = 'چرخش ۹۰°';
  rotateBtn.onclick = () => {
    angle = (angle + 90) % 360;
    sizeImage();
  };

  const zoomBtn = document.createElement('button');
  zoomBtn.type = 'button';
  zoomBtn.className = 'overlay-btn';
  zoomBtn.textContent = '۱×';
  zoomBtn.onclick = () => {
    scale = scale === 3 ? 1 : scale + 1;
    sizeImage();
    zoomBtn.textContent = scale.toLocaleString('fa-IR') + '×';
  };

  const snapBtn = document.createElement('button');
  snapBtn.type = 'button';
  snapBtn.className = 'overlay-btn';
  snapBtn.textContent = 'عکس لحظه‌ای';
  snapBtn.disabled = true;
  snapBtn.onclick = () => downloadSnapshot(cam, img);

  tools.append(rotateBtn, zoomBtn, snapBtn);
  if (stage.requestFullscreen) {
    const fsBtn = document.createElement('button');
    fsBtn.type = 'button';
    fsBtn.className = 'overlay-btn';
    fsBtn.textContent = 'تمام‌صفحه';
    fsBtn.onclick = () => stage.requestFullscreen().catch(() => {});
    tools.append(fsBtn);
  }
  overlay.append(tools);
  stage.append(placeholder, img, overlay);

  // Primary Controls
  const actions = document.createElement('div');
  actions.className = 'action-row';
  const playBtn = btn('پخش زنده', () => toggleWatch(cam, img, placeholder, playBtn, snapBtn), 'primary sm');
  playBtn.disabled = !cam.online;

  const archiveBtn = btn('آرشیو فیلم‌ها', () => openClipsModal(cam), 'secondary sm');

  const alarmLabel = () => (alarmCameras.has(cam.id) ? 'خاموش کردن هشدار' : 'هشدار صوتی');
  const alarmBtn = btn(alarmLabel(), async () => {
    if (alarmCameras.has(cam.id)) {
      alarmCameras.delete(cam.id);
    } else {
      alarmAudio ??= new (window.AudioContext || window.webkitAudioContext)();
      await alarmAudio.resume();
      alarmCameras.add(cam.id);
    }
    alarmBtn.textContent = alarmLabel();
    alarmBtn.setAttribute('aria-pressed', String(alarmCameras.has(cam.id)));
  }, 'secondary sm');
  alarmBtn.setAttribute('aria-pressed', String(alarmCameras.has(cam.id)));

  const camPath = '/api/cameras/' + encodeURIComponent(cam.id);
  const talkBtn = btn('پیام صوتی', async () => {
    if (!navigator.mediaDevices?.getUserMedia || !window.MediaRecorder) {
      throw new Error('برای ارسال صدا، پنل را با HTTPS و در مرورگر سازگار باز کنید.');
    }
    talkBtn.disabled = true;
    let stream;
    try {
      stream = await navigator.mediaDevices.getUserMedia({ audio: true });
      const mimeType = ['audio/mp4', 'audio/webm;codecs=opus'].find((t) =>
        MediaRecorder.isTypeSupported(t),
      );
      if (!mimeType) throw new Error('قالب صوتی پشتیبانی نمی‌شود.');
      const recorder = new MediaRecorder(stream, { mimeType, audioBitsPerSecond: 32000 });
      const parts = [];
      recorder.ondataavailable = (ev) => parts.push(ev.data);
      await new Promise((resolve, reject) => {
        const timer = setTimeout(() => {
          if (recorder.state === 'recording') recorder.stop();
        }, 5000);
        recorder.onstop = () => {
          clearTimeout(timer);
          resolve();
        };
        recorder.onerror = () => {
          clearTimeout(timer);
          reject(new Error('ضبط صدا ناموفق بود.'));
        };
        recorder.start();
        talkBtn.textContent = 'در حال ضبط (۵ث)…';
      });
      const response = await fetch(camPath + '/voice', {
        method: 'POST',
        credentials: 'same-origin',
        headers: { 'X-CSRF-TOKEN': csrf },
        body: new Blob(parts, { type: mimeType }),
      });
      if (!response.ok) throw new Error('ارسال پیام صوتی ناموفق بود.');
      message('پیام صوتی برای دوربین ارسال شد.');
    } finally {
      stream?.getTracks().forEach((track) => track.stop());
      talkBtn.disabled = !cam.online;
      talkBtn.textContent = 'پیام صوتی';
    }
  }, 'secondary sm');
  talkBtn.disabled = !cam.online;

  actions.append(playBtn, archiveBtn, talkBtn, alarmBtn);

  // Remote Settings Strip
  const settingsStrip = document.createElement('div');
  settingsStrip.className = 'settings-strip';
  function numField(labelText, value, max) {
    const wrap = document.createElement('label');
    wrap.className = 'field';
    const sp = document.createElement('span');
    sp.textContent = labelText;
    const inp = document.createElement('input');
    inp.type = 'number';
    inp.dir = 'ltr';
    inp.min = 1;
    inp.max = max;
    inp.step = 1;
    inp.value = value;
    wrap.append(sp, inp);
    settingsStrip.append(wrap);
    return inp;
  }
  const thresholdInput = numField('آستانه حرکت (۰٫۱٪)', cam.threshold, 200);
  const tailInput = numField('ادامه ضبط (ثانیه)', cam.tailSeconds, 86400);
  const saveSettingsBtn = btn('اعمال', async () => {
    if (!thresholdInput.checkValidity() || !tailInput.checkValidity()) {
      throw new Error('مقدار تنظیمات معتبر نیست.');
    }
    await api(camPath + '/settings', 'POST', {
      threshold: Number(thresholdInput.value),
      tailSeconds: Number(tailInput.value),
    });
    message('تنظیمات جدید برای دوربین ارسال شد.');
    await refresh();
  }, 'secondary sm');
  saveSettingsBtn.disabled = !cam.online || !cam.allowRemote;
  settingsStrip.append(saveSettingsBtn);

  // Footer Tools (all modal-backed, zero prompt/confirm)
  const footer = document.createElement('div');
  footer.className = 'card-footer-actions';
  const leftGroup = document.createElement('div');
  leftGroup.className = 'table-actions';

  leftGroup.append(
    btn('تغییر نام', () => {
      el('renameCameraId').value = cam.id;
      el('renameCameraInput').value = cam.name;
      el('renameDialog').showModal();
    }, 'ghost sm'),
    btn('کلید و QR جدید', () => {
      el('rotateCameraId').value = cam.id;
      el('rotateServerUrl').value = suggestedUrl;
      el('rotateDialog').showModal();
    }, 'ghost sm'),
  );

  const delBtn = btn('حذف دوربین', () => {
    openConfirm(
      'حذف دوربین',
      `آیا دوربین «${cam.name}» و کلیپ‌های ذخیره شده آن حذف شوند؟`,
      'حذف دوربین',
      async () => {
        await api(camPath + '/delete', 'POST');
        stopStream(cam.id);
        await refresh();
        message('دوربین حذف شد.');
      },
    );
  }, 'danger-ghost sm');

  footer.append(leftGroup, delBtn);
  card.append(header, stage, actions, settingsStrip, footer);
  return card;
}

function renderCameras() {
  const query = el('cameraSearch').value.trim().toLowerCase();
  const filtered = cameras.filter((cam) => {
    if (cameraFilter === 'online' && !cam.online) return false;
    if (cameraFilter === 'offline' && cam.online) return false;
    if (query && !cam.name.toLowerCase().includes(query)) return false;
    return true;
  });

  for (const id of timers.keys()) stopStream(id);
  el('cameras').classList.toggle('single-col', singleColumn);
  el('cameras').replaceChildren(...filtered.map(buildCameraCard));
  el('empty').hidden = cameras.length > 0;
}

// ======================== EVENTS & USERS & STORAGE RENDER ========================

function renderEvents() {
  const selectedCam = el('eventCameraFilter').value;
  const select = el('eventCameraFilter');
  const currentOptions = [
    { value: '', label: 'همهٔ دوربین‌ها' },
    ...cameras.map((c) => ({ value: c.id, label: c.name })),
  ];
  select.replaceChildren(
    ...currentOptions.map((o) => {
      const opt = document.createElement('option');
      opt.value = o.value;
      opt.textContent = o.label;
      return opt;
    }),
  );
  select.value = selectedCam;

  const list = selectedCam ? events.filter((ev) => ev.cameraId === selectedCam) : events;
  el('eventsEmpty').hidden = list.length > 0;
  el('eventsBody').replaceChildren(
    ...list.map((ev) => {
      const tr = document.createElement('tr');
      for (const val of [
        formatTime(ev.timestamp),
        ev.cameraName,
        EVENT_LABELS[ev.type] || ev.type,
        ev.detail,
      ]) {
        const td = document.createElement('td');
        td.textContent = val;
        tr.append(td);
      }
      return tr;
    }),
  );
}

function renderUsers() {
  const q = el('userSearch').value.trim().toLowerCase();
  el('users').replaceChildren(
    ...users
      .filter((u) => u.username.toLowerCase().includes(q))
      .map((u) => {
        const tr = document.createElement('tr');
        for (const val of [
          String(u.id),
          u.username,
          u.admin ? 'سوپرادمین' : 'کاربر',
          u.disabled ? 'مسدود' : 'فعال',
          `${u.cameras} (${u.onlineCameras})`,
        ]) {
          const td = document.createElement('td');
          td.textContent = val;
          tr.append(td);
        }
        const td = document.createElement('td');
        td.className = 'table-actions';
        if (!u.admin) {
          td.append(
            btn(
              u.disabled ? 'فعال‌سازی' : 'مسدود کردن',
              async () => {
                await api('/api/admin/users/' + u.id + '/status', 'POST', { disabled: !u.disabled });
                await refresh();
                message(u.disabled ? 'حساب کاربری فعال شد.' : 'حساب کاربری مسدود شد.');
              },
              'secondary sm',
            ),
            btn(
              'تغییر رمز',
              () => {
                el('resetUserId').value = u.id;
                el('resetPassTitle').textContent = 'رمز جدید برای ' + u.username;
                el('resetPassDialog').showModal();
              },
              'ghost sm',
            ),
            btn(
              'حذف',
              () => {
                openConfirm(
                  'حذف کاربر',
                  `حساب «${u.username}» و تمام دوربین‌های آن برای همیشه حذف شوند؟`,
                  'حذف کاربر',
                  async () => {
                    await api('/api/admin/users/' + u.id + '/delete', 'POST');
                    await refresh();
                    message('حساب کاربری حذف شد.');
                  },
                );
              },
              'danger-ghost sm',
            ),
          );
        } else {
          td.textContent = 'مدیر سامانه';
        }
        tr.append(td);
        return tr;
      }),
  );
}

function renderStorage() {
  if (!storageInfo) return;
  el('statTotalClips').textContent = (storageInfo.ownerClips || 0).toLocaleString('fa-IR');
  if (me?.admin) {
    const usedBytes = storageInfo.totalBytes || 0;
    const quotaBytes = Math.max(1, (storageInfo.quotaMib || 1024) * 1024 * 1024);
    const pct = Math.min(100, Math.round((usedBytes / quotaBytes) * 100));
    el('storageUsedLabel').textContent = `${formatBytes(usedBytes)} مصرف‌شده (${storageInfo.totalClips || 0} کلیپ)`;
    el('storageQuotaLabel').textContent = `${storageInfo.quotaMib} MiB`;
    el('storageProgressBar').style.width = pct + '%';
    if (document.activeElement !== el('quotaInput')) {
      el('quotaInput').value = storageInfo.quotaMib;
    }
  }
}

// ======================== REFRESH LOOP ========================

async function refresh() {
  if (refreshing || !me) return;
  refreshing = true;
  try {
    const [nextCameras, nextEvents, nextStorage] = await Promise.all([
      api('/api/cameras'),
      api('/api/events'),
      api('/api/storage'),
    ]);

    const key = (list) =>
      JSON.stringify(
        list.map((c) => [c.id, c.name, c.online, c.allowRemote, c.motion, c.clipCount]),
      );
    checkMotion(nextCameras);
    const camerasChanged = key(nextCameras) !== key(cameras) || !el('cameras').children.length;
    cameras = nextCameras;
    events = nextEvents;
    storageInfo = nextStorage;

    if (camerasChanged) renderCameras();
    renderEvents();
    renderStorage();

    el('statTotalCameras').textContent = cameras.length.toLocaleString('fa-IR');
    el('statOnlineCameras').textContent = cameras.filter((c) => c.online).length.toLocaleString('fa-IR');
    el('statTotalEvents').textContent = events.length.toLocaleString('fa-IR');
    el('sidebarServerUrl').textContent = suggestedUrl;

    if (me.admin) {
      users = await api('/api/admin/users');
      el('statTotalUsers').textContent = users.length.toLocaleString('fa-IR');
      renderUsers();
    }
  } finally {
    refreshing = false;
  }
}

// ======================== FORM & CONTROL WIRING ========================

el('refreshBtn').onclick = () => refresh().catch((e) => message(e.message));
el('cameraSearch').oninput = renderCameras;
el('eventCameraFilter').onchange = renderEvents;
el('userSearch').oninput = renderUsers;

for (const btnNode of document.querySelectorAll('[data-filter]')) {
  btnNode.onclick = () => {
    cameraFilter = btnNode.dataset.filter;
    for (const b of document.querySelectorAll('[data-filter]')) {
      b.classList.toggle('active', b === btnNode);
    }
    renderCameras();
  };
}

el('gridTwoBtn').onclick = () => {
  singleColumn = false;
  el('gridTwoBtn').classList.add('active');
  el('gridOneBtn').classList.remove('active');
  el('cameras').classList.remove('single-col');
};

el('gridOneBtn').onclick = () => {
  singleColumn = true;
  el('gridOneBtn').classList.add('active');
  el('gridTwoBtn').classList.remove('active');
  el('cameras').classList.add('single-col');
};

function openNewCameraDialog() {
  el('cameraServerUrl').value = suggestedUrl;
  el('cameraDialog').showModal();
}

el('newCamera').onclick = openNewCameraDialog;
el('emptyNewCamera').onclick = openNewCameraDialog;
el('cancelCamera').onclick = () => el('cameraDialog').close();
el('cancelCameraX').onclick = () => el('cameraDialog').close();

el('cameraForm').onsubmit = async (e) => {
  e.preventDefault();
  try {
    const result = await api('/api/cameras', 'POST', {
      name: el('cameraName').value,
      serverUrl: normalizeServerUrl(el('cameraServerUrl').value),
    });
    el('cameraDialog').close();
    el('cameraName').value = '';
    showPair(result);
    await refresh();
  } catch (err) {
    message(err.message);
  }
};

el('cancelRename').onclick = () => el('renameDialog').close();
el('cancelRenameX').onclick = () => el('renameDialog').close();
el('renameForm').onsubmit = async (e) => {
  e.preventDefault();
  try {
    const id = el('renameCameraId').value;
    await api('/api/cameras/' + encodeURIComponent(id) + '/rename', 'POST', {
      name: el('renameCameraInput').value,
    });
    el('renameDialog').close();
    await refresh();
    message('نام دوربین تغییر کرد.');
  } catch (err) {
    message(err.message);
  }
};

el('cancelRotate').onclick = () => el('rotateDialog').close();
el('cancelRotateX').onclick = () => el('rotateDialog').close();
el('rotateForm').onsubmit = async (e) => {
  e.preventDefault();
  try {
    const id = el('rotateCameraId').value;
    const result = await api('/api/cameras/' + encodeURIComponent(id) + '/rotate', 'POST', {
      serverUrl: normalizeServerUrl(el('rotateServerUrl').value),
    });
    el('rotateDialog').close();
    stopStream(id);
    showPair(result);
    await refresh();
  } catch (err) {
    message(err.message);
  }
};

el('clearEventsBtn').onclick = () => {
  openConfirm('پاک‌سازی رویدادها', 'تمام رویدادهای ثبت‌شده برای حساب شما پاک شوند؟', 'پاک‌سازی', async () => {
    await api('/api/events/clear', 'POST');
    await refresh();
    message('تاریخچهٔ رویدادها پاک شد.');
  });
};

el('quotaForm').onsubmit = async (e) => {
  e.preventDefault();
  try {
    await api('/api/admin/quota', 'POST', { mib: Number(el('quotaInput').value) });
    await refresh();
    message('سقف فضای آرشیو ذخیره شد.');
  } catch (err) {
    message(err.message);
  }
};

el('newUserBtn').onclick = () => {
  if (me?.admin) el('userDialog').showModal();
};
el('cancelUser').onclick = () => el('userDialog').close();
el('cancelUserX').onclick = () => el('userDialog').close();
el('userForm').onsubmit = async (e) => {
  e.preventDefault();
  try {
    await api('/api/admin/users', 'POST', {
      username: el('newUsername').value,
      password: el('newUserPassword').value,
    });
    el('userForm').reset();
    el('userDialog').close();
    await refresh();
    message('کاربر جدید ساخته شد.');
  } catch (err) {
    message(err.message);
  }
};

el('cancelResetPass').onclick = () => el('resetPassDialog').close();
el('cancelResetPassX').onclick = () => el('resetPassDialog').close();
el('resetPassForm').onsubmit = async (e) => {
  e.preventDefault();
  try {
    await api('/api/admin/users/' + el('resetUserId').value + '/password', 'POST', {
      password: el('resetUserPassword').value,
    });
    el('resetPassForm').reset();
    el('resetPassDialog').close();
    message('رمز عبور کاربر تغییر کرد.');
  } catch (err) {
    message(err.message);
  }
};

el('changePassBtn').onclick = () => el('myPassDialog').showModal();
el('cancelMyPass').onclick = () => el('myPassDialog').close();
el('cancelMyPassX').onclick = () => el('myPassDialog').close();
el('myPassForm').onsubmit = async (e) => {
  e.preventDefault();
  try {
    await api('/api/me/password', 'POST', {
      currentPassword: el('currentPassInput').value,
      newPassword: el('newPassInput').value,
    });
    el('myPassForm').reset();
    el('myPassDialog').close();
    message('رمز عبور شما با موفقیت تغییر کرد.');
  } catch (err) {
    message(err.message);
  }
};

for (const id of ['userDialog', 'resetPassDialog', 'myPassDialog', 'renameDialog', 'rotateDialog']) {
  el(id).addEventListener('close', () => el(id).querySelector('form')?.reset());
}

setInterval(() => {
  if (me && (!document.hidden || alarmCameras.size)) {
    refresh().catch((e) => message(e.message));
  }
}, 5000);

document.addEventListener('visibilitychange', () => {
  if (document.hidden) {
    for (const id of timers.keys()) stopStream(id);
  }
});

start().catch((e) => message(e.message));
