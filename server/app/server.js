'use strict';
// DriveLog 개인 서버: 설치한 사람 한 명(폰 한 대)이 주인. 주인이 초대한 지인은 보기만 할 수 있다 (lib/share.js)
//  - 기본: 차 → 이 서버로 "기어(P/D/R/N)"만 받아 폰에 "출발" / "주차" 신호를 보냄 (SSE)
//  - 주인의 차 한 대만: 위치·속도·배터리도 받아 그대로 폰에 넘김. 메모리에서만 다루고(최대 5분) 디스크·로그에 쓰지 않음
//    (폰이 테슬라에 직접 물어보면 1번에 약 2.8원, 차가 보내면 약 0.01원이라 이 방식을 씀)
//  - 사용자마다 전용 주소 u-xxxxxx.<BASE_DOMAIN> 에서 테슬라 공개키 제공 (GitHub 불필요)
//  저장하는 것: 공간 ID, 기기 토큰의 해시, 공개/개인 키, VIN의 해시, 마지막 신호 종류·시각. 그 외 없음
const http = require('http');
const fs = require('fs');
const os = require('os');
const path = require('path');
const crypto = require('crypto');
const { execFileSync } = require('child_process');
const { normalizeGear } = require('./lib/gear');
const { Live } = require('./lib/live');
const { Share, JOIN_HTML } = require('./lib/share');

const PORT = Number(process.env.PORT || 8080);
const BASE = (process.env.BASE_DOMAIN || '').trim().toLowerCase();
const DATA = process.env.DATA_DIR || path.join(__dirname, 'data');
const TELEMETRY_PORT = Number(process.env.TELEMETRY_PUBLIC_PORT || 8443);
const API_BASE = process.env.TESLA_API_BASE || 'https://fleet-api.prd.na.vn.cloud.tesla.com';
const KEY_PATH = '/.well-known/appspecific/com.tesla.3p.public-key.pem';
const PARK_CONFIRM_MS = Number(process.env.PARK_CONFIRM_SECONDS || 60) * 1000;
const EXP_DAYS = 300;
const VERSION = 4;
const FIELDS = { Gear: { interval_seconds: 1 } }; // 기본: 위치 필드 없음
// 주인의 차에만 쓰는 설정. 간격은 기존 PC 앱과 같음
const LIVE_FIELDS = {
  ...FIELDS,
  Location: { interval_seconds: 10 },
  VehicleSpeed: { interval_seconds: 10 },
  Odometer: { interval_seconds: 30 },
  BatteryLevel: { interval_seconds: 60 },
  EnergyRemaining: { interval_seconds: 30 },
  DetailedChargeState: { interval_seconds: 60 },
};
const log = (...a) => console.log(new Date().toISOString(), ...a);
const sha = (s) => crypto.createHash('sha256').update(String(s)).digest('hex');

// ───────── 저장소 ─────────
const P = (...x) => path.join(DATA, ...x);
function readJson(f, d) {
  try {
    return JSON.parse(fs.readFileSync(P(f), 'utf8'));
  } catch {
    return d;
  }
}
function writeJson(f, v) {
  fs.mkdirSync(path.dirname(P(f)), { recursive: true });
  fs.writeFileSync(P(f) + '.tmp', JSON.stringify(v));
  fs.renameSync(P(f) + '.tmp', P(f));
}
const validId = (id) => /^u-[a-z0-9]{8}$/.test(id);
const spaceFile = (id) => `spaces/${id}/space.json`;
const getSpace = (id) => (validId(id) ? readJson(spaceFile(id), null) : null);
const saveSpace = (s) => (writeJson(spaceFile(s.id), s), s);
const keyFile = (s) => P('spaces', s.id, 'private-key.pem');
const publicKey = (s) => crypto.createPublicKey(fs.readFileSync(keyFile(s))).export({ type: 'spki', format: 'pem' });
const hostOf = (id) => `${id}.${BASE}`;
function spaceFromHost(host) {
  const h = String(host || '').toLowerCase().split(':')[0];
  if (!BASE || !h.endsWith(`.${BASE}`)) return null;
  return getSpace(h.slice(0, -(BASE.length + 1)));
}
function allSpaces() {
  try {
    return fs.readdirSync(P('spaces')).map(getSpace).filter(Boolean);
  } catch {
    return [];
  }
}
// VIN 해시 → 공간 목록 (VIN 원문은 저장하지 않음)
const vinIndex = () => readJson('vins.json', {});
function linkVin(s, vinHash) {
  const m = vinIndex();
  m[vinHash] = [...new Set([...(m[vinHash] || []), s.id])];
  writeJson('vins.json', m);
}
// 위치 중계는 주인의 차 한 대만. 처음 켠 차가 주인이 되고, 다른 차는 거절 (남의 위치를 다루지 않기 위해)
const ownerVin = () => readJson('owner.json', {}).vin || null;
const isLive = (vinHash) => ownerVin() === vinHash;
function unlinkSpace(s) {
  const m = vinIndex();
  for (const k of Object.keys(m)) {
    m[k] = m[k].filter((x) => x !== s.id);
    if (!m[k].length) delete m[k];
  }
  writeJson('vins.json', m);
}

function createSpace() {
  let id;
  do id = 'u-' + [...crypto.randomBytes(8)].map((b) => 'abcdefghijklmnopqrstuvwxyz0123456789'[b % 36]).join('');
  while (getSpace(id));
  fs.mkdirSync(P('spaces', id), { recursive: true });
  const { privateKey } = crypto.generateKeyPairSync('ec', { namedCurve: 'prime256v1' });
  fs.writeFileSync(keyFile({ id }), privateKey.export({ type: 'sec1', format: 'pem' }), { mode: 0o600 });
  const token = crypto.randomBytes(32).toString('base64url');
  const s = saveSpace({ id, tokenHash: sha(token), createdAt: Date.now(), vins: [], last: null, seenAt: Date.now() });
  return { s, token };
}
// 이 서버의 연결 코드: 주인이 my-server.sh를 실행할 때 구글 서버 정보(metadata)에 넣어 둔 값.
// 디스크에 저장하지 않고 필요할 때마다 읽으므로, 명령을 다시 실행하면 새 폰의 코드로 바로 바뀐다
async function setupCode() {
  if (process.env.SETUP_CODE != null) return process.env.SETUP_CODE;
  try {
    const r = await fetch('http://169.254.169.254/computeMetadata/v1/instance/attributes/drivelog-code', { headers: { 'Metadata-Flavor': 'Google' }, signal: AbortSignal.timeout(3000) });
    return r.ok ? (await r.text()).trim() : '';
  } catch {
    return '';
  }
}
/** 폰 연결. 코드가 맞으면 주인. 주인이 앱을 다시 깔았으면 예전 공간을 그대로 이어 쓴다(차 열쇠를 다시 안 넣어도 됨) */
async function registerPhone(given) {
  const code = await setupCode();
  if (code) {
    if (sha(given || '') !== sha(code)) return null;
    const old = allSpaces().filter((x) => x.owner || x.vins.some(isLive)).sort((a, b) => (b.seenAt || 0) - (a.seenAt || 0))[0];
    if (!old) {
      const n = createSpace();
      return { s: saveSpace(Object.assign(n.s, { owner: true })), token: n.token };
    }
    const token = crypto.randomBytes(32).toString('base64url'); // 예전 폰의 연결은 끊김
    for (const r of listeners.get(old.id) || []) r.end();
    return { s: saveSpace(Object.assign(old, { owner: true, tokenHash: sha(token), seenAt: Date.now() })), token };
  }
  return Object.keys(vinIndex()).length ? null : createSpace(); // 코드 없는 서버: 이미 차가 연결돼 있으면 아무도 새로 못 들어옴
}
function removeSpace(s) {
  for (const g of s.guests || []) share.kick(g.id);
  unlinkSpace(s);
  for (const h of s.vins) if (isLive(h) && !vinIndex()[h]) {
    writeJson('owner.json', {});
    live.forget(h);
  }
  fs.rmSync(P('spaces', s.id), { recursive: true, force: true });
}

// ───────── 텔레메트리 서버용 자체 인증서 (차가 이 CA만 믿도록 설정에 넣음) ─────────
function ensureTelemetryCerts() {
  const dir = P('telemetry');
  fs.mkdirSync(dir, { recursive: true });
  const conf = {
    host: '0.0.0.0',
    port: 4443,
    log_level: 'info',
    json_log_enable: true,
    namespace: 'tesla_telemetry',
    reliable_ack: false,
    records: { V: ['mqtt'], alerts: ['logger'], errors: ['logger'] },
    mqtt: { broker: 'mosquitto:1883', client_id: 'fleet-telemetry', topic_base: 'tesla', qos: 1, retained: false },
    tls: { server_cert: '/etc/fleet-telemetry/server.crt', server_key: '/etc/fleet-telemetry/server.key' },
  };
  fs.writeFileSync(path.join(dir, 'config.json'), JSON.stringify(conf, null, 2));
  if (!BASE || fs.existsSync(path.join(dir, 'server.crt'))) return;
  const ossl = (args) => execFileSync('openssl', args, { cwd: dir, stdio: 'pipe' });
  ossl(['ecparam', '-name', 'prime256v1', '-genkey', '-noout', '-out', 'ca.key']);
  ossl(['req', '-x509', '-new', '-key', 'ca.key', '-sha256', '-days', '3650', '-subj', '/CN=DriveLog Telemetry CA', '-out', 'ca.crt']);
  ossl(['ecparam', '-name', 'prime256v1', '-genkey', '-noout', '-out', 'server.key']);
  ossl(['req', '-new', '-key', 'server.key', '-subj', `/CN=${BASE}`, '-out', 'server.csr']);
  fs.writeFileSync(path.join(dir, 'ext.cnf'), `subjectAltName=DNS:${BASE}\nextendedKeyUsage=serverAuth\n`);
  ossl(['x509', '-req', '-in', 'server.csr', '-CA', 'ca.crt', '-CAkey', 'ca.key', '-CAcreateserial', '-days', '3650', '-sha256', '-extfile', 'ext.cnf', '-out', 'server.crt']);
  fs.chmodSync(path.join(dir, 'ca.key'), 0o600);
  fs.chmodSync(path.join(dir, 'server.key'), 0o644); // 텔레메트리 컨테이너가 읽어야 함
  log('텔레메트리 인증서 생성');
}

// ───────── 테슬라: 텔레메트리 설정 (폰이 준 토큰으로 한 번 호출, 토큰은 저장하지 않음) ─────────
async function teslaApi(method, p, token, body) {
  const res = await fetch(API_BASE + p, {
    method,
    headers: { Authorization: `Bearer ${token}`, 'Content-Type': 'application/json' },
    body: body ? JSON.stringify(body) : undefined,
    signal: AbortSignal.timeout(30000),
  });
  const text = await res.text();
  if (!res.ok) throw Object.assign(new Error(`테슬라 응답 ${res.status}: ${text.slice(0, 300)}`), { status: res.status });
  try {
    return JSON.parse(text);
  } catch {
    return {};
  }
}
function signConfig(s, config) {
  const tmp = path.join(os.tmpdir(), `cfg-${crypto.randomBytes(6).toString('hex')}.json`);
  fs.writeFileSync(tmp, JSON.stringify(config));
  try {
    return execFileSync(process.env.TESLA_JWS || 'tesla-jws', ['-key-file', keyFile(s), '-fleet', 'sign', 'TelemetryClient', tmp], { encoding: 'utf8', timeout: 20000 }).trim();
  } finally {
    fs.rmSync(tmp, { force: true });
  }
}
const SKIP_HINTS = {
  missing_key: '차에 이 앱의 열쇠(가상 키)가 아직 없어요. 앱에서 "차에 열쇠 추가"를 먼저 해 주세요.',
  unsupported_firmware: '차 소프트웨어가 오래됐어요. 차를 최신으로 업데이트해 주세요.',
  unsupported_hardware: '이 차는 실시간 알림을 지원하지 않아요.',
  max_configs: '이 차에 연결된 다른 앱이 너무 많아요. 안 쓰는 앱 연결을 해제해 주세요.',
};
async function configureVehicle(s, vin, accessToken, wantLive = false) {
  const vinHash = sha(vin);
  // 연결 코드로 들어온 주인은 차를 바꿀 수 있음
  if (wantLive && ownerVin() && !isLive(vinHash) && !s.owner) throw Object.assign(new Error('위치 받기는 서버 주인의 차에서만 돼요.'), { code: 'owner_only' });
  const exp = Math.floor(Date.now() / 1000) + EXP_DAYS * 86400;
  const ca = fs.readFileSync(P('telemetry', 'ca.crt'), 'utf8');
  const token = signConfig(s, { hostname: BASE, port: TELEMETRY_PORT, ca, exp, fields: wantLive ? LIVE_FIELDS : FIELDS });
  const res = await teslaApi('POST', '/api/1/vehicles/fleet_telemetry_config_jws', accessToken, { vins: [vin], token });
  const r = res.response || res;
  const skipped = Object.entries(r.skipped_vehicles || {}).find(([, list]) => Array.isArray(list) && list.includes(vin));
  if (skipped) throw Object.assign(new Error(SKIP_HINTS[skipped[0]] || `테슬라가 거절했어요 (${skipped[0]})`), { code: skipped[0] });
  const h = sha(vin);
  Object.assign(s, getSpace(s.id) || {}); // 테슬라 응답을 기다리는 사이 바뀐 것(초대 등)을 덮어쓰지 않게
  if (!s.vins.includes(h)) s.vins.push(h);
  s.exp = exp;
  saveSpace(s);
  linkVin(s, h);
  if (wantLive) writeJson('owner.json', { vin: h });
  else if (isLive(h)) {
    writeJson('owner.json', {});
    live.forget(h);
  }
  return { exp, live: wantLive };
}

// ───────── 기어 → 출발 / 주차 ─────────
const listeners = new Map(); // spaceId → Set(res)
const share = new Share({ getSpace, allSpaces, saveSpace, listeners });
const phase = new Map(); // vinHash → { phase, timer }
const live = new Live({
  send: (h, snap) => broadcast(h, 'pos', snap),
  isDriving: (h) => phase.get(h)?.phase === 'driving',
  settleMs: Number(process.env.LIVE_SETTLE_MS || 300),
});
function broadcast(vinHash, type, data) {
  const msg = `event: ${type}\ndata: ${JSON.stringify(data)}\n\n`;
  for (const id of vinIndex()[vinHash] || []) {
    for (const to of [id, ...(getSpace(id)?.guests || []).map((g) => g.id)]) for (const res of listeners.get(to) || []) res.write(msg);
  }
}
function emit(vinHash, type) {
  const at = Date.now();
  for (const id of vinIndex()[vinHash] || []) {
    const s = getSpace(id);
    if (!s) continue;
    s.last = { type, at };
    saveSpace(s);
  }
  broadcast(vinHash, type, { type, at, ...(isLive(vinHash) ? { snap: live.snapshot(vinHash) } : {}) });
  log(`신호 ${type} → ${(vinIndex()[vinHash] || []).length}명`);
}
function onGear(vin, raw) {
  const g = normalizeGear(raw);
  if (!g) return;
  const h = sha(vin);
  if (!vinIndex()[h]) return; // 등록 안 된 차는 무시
  const st = phase.get(h) || { phase: 'unknown', timer: null };
  phase.set(h, st);
  if (g !== 'P') {
    if (st.timer) {
      clearTimeout(st.timer); // P에 잠깐 넣었다 다시 출발 → 주행 계속 (주차 확정 전이었으므로)
      st.timer = null;
    }
    if (st.phase !== 'driving') {
      st.phase = 'driving';
      emit(h, 'drive');
    }
  } else if (st.phase !== 'parked' && !st.timer) {
    st.timer = setTimeout(() => {
      st.timer = null;
      st.phase = 'parked';
      emit(h, 'park');
    }, PARK_CONFIRM_MS);
  }
}
function onTelemetry(topic, payload) {
  const [, vin, kind, field] = topic.split('/');
  if (kind !== 'v') return;
  if (field === 'Gear') return onGear(vin, payload);
  const h = sha(vin);
  if (isLive(h)) live.field(h, field, payload); // 본인 차가 아니면 다른 필드는 와도 버림
}

// ───────── 웹 ─────────
function send(res, code, body, type = 'application/json; charset=utf-8') {
  res.writeHead(code, { 'Content-Type': type, 'Cache-Control': 'no-store', 'X-Content-Type-Options': 'nosniff' });
  res.end(typeof body === 'string' ? body : JSON.stringify(body));
}
async function readBody(req) {
  let s = '';
  for await (const c of req) {
    s += c;
    if (s.length > 2e4) throw new Error('too large');
  }
  try {
    return JSON.parse(s || '{}');
  } catch {
    return {};
  }
}
function auth(req) {
  const m = /^Bearer (u-[a-z0-9]{8})\.([\w-]{20,})$/.exec(req.headers.authorization || '');
  if (!m) return null;
  const s = getSpace(m[1]);
  if (!s || s.tokenHash !== sha(m[2])) return null;
  if (Date.now() - (s.seenAt || 0) > 3600e3) saveSpace(Object.assign(s, { seenAt: Date.now() }));
  return s;
}
const clientIp = (req) => String(req.headers['x-forwarded-for'] || req.socket.remoteAddress || '').split(',')[0].trim();
const regLog = new Map(); // ip → [시각...]  (하루 10개까지)
function regAllowed(ip) {
  const now = Date.now();
  const list = (regLog.get(ip) || []).filter((t) => now - t < 86400e3);
  if (list.length >= 10) return false;
  list.push(now);
  regLog.set(ip, list);
  return true;
}
const me = (s) => ({ v: VERSION, live: s.vins.some(isLive), id: s.id, host: hostOf(s.id), cars: s.vins.length, exp: s.exp || null, last: s.last });

const CALLBACK_HTML = `<!doctype html><html lang="ko"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width"><title>DriveLog 연결</title></head>
<body style="font-family:sans-serif;padding:40px 24px;text-align:center;font-size:20px"><p>DriveLog 앱으로 돌아가는 중이에요…</p>
<p><a id="open" href="#" style="display:inline-block;padding:16px 28px;background:#3e7bfa;color:#fff;border-radius:12px;text-decoration:none">앱 열기</a></p>
<script>var t='drivelog://auth-callback'+location.search;document.getElementById('open').href=t;location.replace(t);</script></body></html>`;
const CONNECT_HTML = `<!doctype html><html lang="ko"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width"><title>DriveLog 연결</title></head>
<body style="font-family:sans-serif;padding:40px 24px;text-align:center;font-size:20px"><p>내 서버가 준비됐어요 ✅</p>
<p><a href="drivelog://server?base=${encodeURIComponent('https://' + BASE)}" style="display:inline-block;padding:16px 28px;background:#3e7bfa;color:#fff;border-radius:12px;text-decoration:none">DriveLog 앱에 연결</a></p>
<p style="font-size:16px;color:#666">앱이 안 열리면 앱에 이 숫자를 넣으세요<br><b style="font-size:24px;color:#111">${BASE.split('.')[0].replace(/-/g, '.')}</b></p></body></html>`;
const PRIVACY = fs.readFileSync(path.join(__dirname, 'privacy.html'), 'utf8');

/** 폰과 계속 이어 두는 연결. s: 차 주인의 공간, id: 이 폰(주인 또는 지인) */
function openEvents(req, res, url, s, id, hello) {
  res.writeHead(200, { 'Content-Type': 'text/event-stream', 'Cache-Control': 'no-store', Connection: 'keep-alive', 'X-Accel-Buffering': 'no' });
  res.write(`event: hello\ndata: ${JSON.stringify(hello)}\n\n`);
  // 끊겨 있던 동안의 위치를 이어서 보냄 (메모리에 남은 최대 5분)
  const since = Number(url.searchParams.get('since') || 0);
  if (since > 0) for (const h of s.vins.filter(isLive)) for (const x of live.since(h, since)) res.write(`event: pos\ndata: ${JSON.stringify(x)}\n\n`);
  const set = listeners.get(id) || new Set();
  set.add(res);
  listeners.set(id, set);
  const ping = setInterval(() => res.write(': ping\n\n'), 25000);
  req.on('close', () => {
    clearInterval(ping);
    set.delete(res);
  });
}
/** 지인 폰이 할 수 있는 것은 이 셋뿐: 신호 받기, 지난 기록 물어보기, 그만 보기 */
function guestApi(req, res, url) {
  const a = share.auth(req.headers.authorization);
  if (!a) return send(res, 401, { error: '같이 보기가 끝났어요.', code: 'guest_ended' });
  const k = `${req.method} ${url.pathname}`;
  if (k === 'GET /api/events') return openEvents(req, res, url, a.s, a.g.id, { v: VERSION, guest: true, live: a.s.vins.some(isLive), last: a.s.last, owner: share.online(a.s.id) });
  if (k === 'GET /api/history') {
    const starts = (url.searchParams.get('starts') || '').split(',').map(Number).filter((n) => Number.isSafeInteger(n) && n > 0).slice(0, 10);
    return share.ask(a, starts, res, (c, b) => send(res, c, b));
  }
  if (k === 'DELETE /api/me') {
    share.remove(a.s.id, a.g.id);
    return send(res, 200, { ok: true });
  }
  return send(res, 403, { error: '보기만 할 수 있어요.', code: 'guest' });
}

async function handle(req, res) {
  const url = new URL(req.url, 'http://x');
  const p = url.pathname;
  const host = String(req.headers.host || '').toLowerCase().split(':')[0];

  // Caddy가 인증서 발급 전에 묻는 곳: 실제로 있는 공간 주소만 허락
  if (p === '/caddy/ask') {
    const d = (url.searchParams.get('domain') || '').toLowerCase();
    return send(res, d === BASE || spaceFromHost(d) ? 200 : 404, 'ok', 'text/plain');
  }

  // 사용자 전용 주소: 공개키만 제공
  if (host !== BASE && host.endsWith(`.${BASE}`)) {
    const s = spaceFromHost(host);
    if (s && p === KEY_PATH) return send(res, 200, publicKey(s), 'application/x-pem-file');
    // 테슬라 로그인 후 돌아오는 곳 → 앱으로 넘김 (코드는 서버에 남기지 않음)
    if (s && p === '/auth/callback.html') return send(res, 200, CALLBACK_HTML, 'text/html; charset=utf-8');
    return send(res, 404, 'not found', 'text/plain');
  }

  if (p === '/' || p === '/privacy') return send(res, 200, PRIVACY, 'text/html; charset=utf-8');
  if (p === '/join') return send(res, 200, JOIN_HTML, 'text/html; charset=utf-8');
  if (p === '/connect') return send(res, 200, CONNECT_HTML, 'text/html; charset=utf-8');
  if (p === '/health') return send(res, 200, { ok: true, v: VERSION });

  try {
    if (p === '/api/register' && req.method === 'POST') {
      if (!regAllowed(clientIp(req))) return send(res, 429, { error: '잠시 후 다시 시도해 주세요.' });
      const reg = await registerPhone((await readBody(req)).code);
      if (!reg) return send(res, 403, { error: '이 서버와 연결할 수 없어요. 앱에서 명령을 다시 복사해 구글 창에 붙여넣어 주세요.', code: 'bad_code' });
      const { s, token } = reg;
      log('새 공간', s.id);
      // 공개키 주소의 HTTPS 인증서를 미리 받아 둠 (테슬라가 가져가기 전에)
      if (process.env.WARM_CERT !== '0') fetch(`https://${hostOf(s.id)}${KEY_PATH}`, { signal: AbortSignal.timeout(60000) }).catch(() => {});
      return send(res, 200, { ...me(s), token: `${s.id}.${token}` });
    }
    if (p === '/api/join' && req.method === 'POST') {
      if (!regAllowed(clientIp(req))) return send(res, 429, { error: '잠시 후 다시 시도해 주세요.' });
      const j = share.join((await readBody(req)).code);
      if (!j) return send(res, 403, { error: '초대가 끝났거나 이미 쓴 링크예요. 새 초대 링크를 받아 주세요.', code: 'bad_invite' });
      return send(res, 200, { v: VERSION, ...j });
    }
    if (/^Bearer g-/.test(req.headers.authorization || '')) return guestApi(req, res, url);
    const s = auth(req);
    if (!s) return send(res, 401, { error: '기기 인증이 안 됐어요. 앱에서 다시 연결해 주세요.' });

    if (p === '/api/me' && req.method === 'GET') {
      let keyReady = false;
      if (url.searchParams.get('check') === 'key') {
        try {
          keyReady = (await fetch(`https://${hostOf(s.id)}${KEY_PATH}`, { signal: AbortSignal.timeout(20000) })).ok;
        } catch {}
      }
      return send(res, 200, { ...me(s), keyReady });
    }
    if (p === '/api/me' && req.method === 'DELETE') {
      removeSpace(s);
      for (const r of listeners.get(s.id) || []) r.end();
      return send(res, 200, { ok: true });
    }
    if (p === '/api/vehicle' && req.method === 'POST') {
      const { vin, accessToken, live: wantLive } = await readBody(req);
      if (!/^[A-HJ-NPR-Z0-9]{17}$/.test(String(vin || '')) || !accessToken) return send(res, 400, { error: 'VIN 또는 로그인 정보가 없어요.' });
      try {
        return send(res, 200, await configureVehicle(s, vin, accessToken, wantLive === true));
      } catch (e) {
        log('차 설정 실패', e.message.replace(/[A-HJ-NPR-Z0-9]{17}/g, '***'));
        return send(res, e.code ? 409 : 502, { error: e.message, code: e.code || null });
      }
    }
    if (p === '/api/events' && req.method === 'GET') return openEvents(req, res, url, s, s.id, me(s));
    // 지인과 같이 보기 (주인만)
    if (p === '/api/guests' && req.method === 'GET') return send(res, 200, { guests: share.list(s.id) });
    if (p === '/api/guests' && req.method === 'DELETE') return send(res, share.remove(s.id, url.searchParams.get('id')) ? 200 : 404, { ok: true });
    if (p === '/api/invite' && req.method === 'POST') {
      const body = await readBody(req);
      const i = share.invite(s.id, body);
      return send(res, i.error ? 409 : 200, i.error ? i : { ...i, link: `https://${BASE}/join#${i.code}` });
    }
    if (p === '/api/answer' && req.method === 'POST') return share.answer(s.id, url.searchParams.get('rid') || '', req, (c, b) => send(res, c, b));
    return send(res, 404, { error: 'not found' });
  } catch (e) {
    log('오류', p, e.message);
    return send(res, 500, { error: e.message });
  }
}

// 90일 넘게 앱이 한 번도 접속하지 않은 공간 정리 (앱을 지운 사람)
function cleanup() {
  share.cleanup(90 * 86400e3);
  for (const s of allSpaces()) if (Date.now() - (s.seenAt || s.createdAt) > 90 * 86400e3) removeSpace(s);
}

function start() {
  if (!BASE) log('⚠ BASE_DOMAIN이 비어 있어요');
  ensureTelemetryCerts();
  const server = http.createServer((req, res) => handle(req, res).catch((e) => send(res, 500, { error: e.message })));
  server.listen(PORT, '0.0.0.0', () => log(`신호 서버 :${PORT}  https://${BASE}`));
  if (process.env.MQTT_URL !== 'none') {
    const mqtt = require('mqtt');
    const c = mqtt.connect(process.env.MQTT_URL || 'mqtt://mosquitto:1883', { reconnectPeriod: 3000 });
    c.on('connect', () => c.subscribe('tesla/+/v/+'));
    c.on('message', (t, m) => {
      try {
        onTelemetry(t, m);
      } catch (e) {
        log('텔레메트리 오류', e.message);
      }
    });
  }
  setInterval(cleanup, 24 * 3600e3);
  setInterval(() => live.tick(), 10_000);
  return server;
}

if (require.main === module) start();
module.exports = { start, handle, onTelemetry, configureVehicle, FIELDS, LIVE_FIELDS, sha };
