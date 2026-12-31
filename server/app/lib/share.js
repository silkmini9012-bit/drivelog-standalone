'use strict';
// 지인과 같이 보기: 주인이 만든 초대로 들어온 지인의 폰에 주인 차의 신호를 함께 보낸다 (보기 전용).
//  - 지인은 자기 열쇠(g-…)만 받는다. 주인의 테슬라 로그인·앱 키·연결 키는 이 서버에도 없고 지인에게도 안 간다
//  - 지난 기록은 서버에 저장하지 않는다. 지인이 물으면 주인 폰에 물어보고, 답을 메모리에서 바로 흘려보낸다
//  - 디스크에 남는 것: 지인 이름(주인이 적은 것), 열쇠의 해시, 들어온 때·마지막 접속, 안 쓴 초대의 해시
const crypto = require('crypto');
const MAX_GUESTS = 5;
const INVITE_MS = 24 * 3600e3;
const ANSWER_MS = Number(process.env.ANSWER_SECONDS || 40) * 1000;
const MAX_ANSWER = 8e6;
const sha = (s) => crypto.createHash('sha256').update(String(s)).digest('hex');
const rnd = (n) => [...crypto.randomBytes(n)].map((b) => 'abcdefghijkmnpqrstuvwxyz23456789'[b % 32]).join('');
const cleanName = (n) => String(n || '').replace(/[\u0000-\u001f<>]/g, '').trim().slice(0, 20) || '지인';

class Share {
  /** getSpace, allSpaces, saveSpace: 저장소 / listeners: 폰 연결 목록 */
  constructor({ getSpace, allSpaces, saveSpace, listeners, now = Date.now }) {
    Object.assign(this, { getSpace, allSpaces, saveSpace, listeners, now });
    this.pending = new Map(); // rid → { spaceId, res, timer }
  }
  online(id) {
    return (this.listeners.get(id)?.size || 0) > 0;
  }
  // ── 주인 ──
  invite(spaceId, { name, history }) {
    const s = this.getSpace(spaceId);
    if ((s.guests || []).length >= MAX_GUESTS) return { error: `같이 보는 사람은 ${MAX_GUESTS}명까지예요. 안 보는 사람을 먼저 빼 주세요.`, code: 'full' };
    const code = rnd(24);
    const exp = this.now() + INVITE_MS;
    s.invites = [...(s.invites || []).filter((i) => i.exp > this.now()).slice(-9), { h: sha(code), name: cleanName(name), history: history !== false, exp }];
    this.saveSpace(s);
    return { code, exp };
  }
  list(spaceId) {
    return (this.getSpace(spaceId).guests || []).map((g) => ({ id: g.id, name: g.name, history: g.history, joinedAt: g.joinedAt, seenAt: g.seenAt, online: this.online(g.id) }));
  }
  remove(spaceId, id) {
    const s = this.getSpace(spaceId);
    if (!s || !(s.guests || []).some((g) => g.id === id)) return false;
    s.guests = s.guests.filter((g) => g.id !== id);
    this.saveSpace(s);
    this.kick(id);
    return true;
  }
  kick(id) {
    for (const r of this.listeners.get(id) || []) {
      r.write('event: ended\ndata: {}\n\n');
      r.end();
    }
  }
  // ── 지인 ──
  /** 초대는 한 번만 쓸 수 있고 24시간 뒤 사라짐 */
  join(code) {
    const h = sha(code || '');
    for (const s of this.allSpaces()) {
      const inv = (s.invites || []).find((i) => i.h === h && i.exp > this.now());
      if (!inv || (s.guests || []).length >= MAX_GUESTS) continue;
      const id = `g-${rnd(8)}`;
      const token = crypto.randomBytes(32).toString('base64url');
      const t = this.now();
      s.invites = s.invites.filter((i) => i.h !== h);
      s.guests = [...(s.guests || []), { id, name: inv.name, history: inv.history, tokenHash: sha(token), joinedAt: t, seenAt: t }];
      this.saveSpace(s);
      for (const r of this.listeners.get(s.id) || []) r.write(`event: joined\ndata: ${JSON.stringify({ name: inv.name })}\n\n`);
      return { token: `${id}.${token}`, name: inv.name };
    }
    return null;
  }
  auth(header) {
    const m = /^Bearer (g-[a-z0-9]{8})\.([\w-]{20,})$/.exec(header || '');
    if (!m) return null;
    for (const s of this.allSpaces()) {
      const g = (s.guests || []).find((x) => x.id === m[1]);
      if (!g) continue;
      if (g.tokenHash !== sha(m[2])) return null;
      if (this.now() - g.seenAt > 3600e3) {
        g.seenAt = this.now();
        this.saveSpace(s);
      }
      return { s, g };
    }
    return null;
  }
  /** 지난 기록: 주인 폰에 물어보고 답이 오면 그대로 흘려보냄. starts가 없으면 목록 */
  ask({ s, g }, starts, res, fail) {
    if (!this.online(s.id)) return fail(503, { error: '주인 폰이 지금 연결돼 있지 않아요. 연결되면 저절로 이어서 받아요.', code: 'owner_offline' });
    if ([...this.pending.values()].filter((p) => p.guest === g.id).length >= 2) return fail(429, { error: '잠시 후 다시 시도해 주세요.', code: 'busy' });
    const rid = rnd(20);
    const timer = setTimeout(() => {
      this.pending.delete(rid);
      fail(504, { error: '주인 폰이 대답하지 않아요. 나중에 저절로 다시 받아요.', code: 'owner_offline' });
    }, ANSWER_MS);
    this.pending.set(rid, { spaceId: s.id, guest: g.id, res, timer });
    res.on('close', () => {
      clearTimeout(timer);
      this.pending.delete(rid);
    });
    const data = JSON.stringify({ rid, from: g.history ? 0 : g.joinedAt, ...(starts.length ? { starts } : {}) });
    for (const r of this.listeners.get(s.id)) r.write(`event: ask\ndata: ${data}\n\n`);
  }
  /** 주인 폰의 답. 자기 공간의 요청에만 답할 수 있음. 내용은 읽거나 저장하지 않음 */
  answer(spaceId, rid, req, done) {
    const p = this.pending.get(rid);
    if (!p || p.spaceId !== spaceId) {
      req.resume();
      return done(404, { error: '이미 끝난 요청이에요.' });
    }
    this.pending.delete(rid);
    clearTimeout(p.timer);
    let n = 0;
    p.res.writeHead(200, { 'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'no-store', 'X-Content-Type-Options': 'nosniff' });
    req.on('data', (c) => {
      n += c.length;
      if (n > MAX_ANSWER) {
        p.res.destroy();
        req.destroy();
      } else p.res.write(c);
    });
    req.on('error', () => p.res.destroy());
    req.on('end', () => {
      p.res.end();
      done(200, { ok: true });
    });
  }
  cleanup(maxMs) {
    for (const s of this.allSpaces()) {
      const guests = (s.guests || []).filter((g) => this.now() - g.seenAt < maxMs || this.online(g.id));
      const invites = (s.invites || []).filter((i) => i.exp > this.now());
      if (guests.length !== (s.guests || []).length || invites.length !== (s.invites || []).length) this.saveSpace(Object.assign(s, { guests, invites }));
    }
  }
}

// 초대 링크를 눌렀을 때 나오는 화면. 초대 코드는 주소의 # 뒤에 있어서 서버로 오지 않는다
const APK = 'https://github.com/silkmini9012-bit/drivelog-standalone/releases/download/debug-build/app-debug.apk';
const JOIN_HTML = `<!doctype html><html lang="ko"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><meta name="referrer" content="no-referrer"><title>DriveLog 초대</title>
<style>body{font-family:system-ui,sans-serif;max-width:460px;margin:0 auto;padding:36px 20px 60px;background:#111214;color:#eceef1;line-height:1.6;font-size:16px}h1{font-size:23px;margin:0 0 6px}p{margin:0;color:#a9afb8}.c{background:#1b1d21;border:1px solid #2a2d33;border-radius:18px;padding:18px;margin-top:14px}.c b{display:block;font-size:17px;margin-bottom:4px}a,button{display:block;width:100%;box-sizing:border-box;margin-top:14px;padding:15px;border:0;border-radius:14px;background:#3e7bfa;color:#fff;font:700 16px system-ui,sans-serif;text-align:center;text-decoration:none}.g{background:#2a2d33}</style></head>
<body><h1>차를 같이 보자는 초대예요</h1><p>순서대로 누르세요. 안드로이드 폰에서만 돼요.</p>
<div class="c"><b>1. 앱 설치</b><p>이미 깔려 있으면 건너뛰세요. 설치를 막으면 '이 출처 허용'을 켜 주세요.</p><a class="g" href="${APK}">DriveLog 받기</a></div>
<div class="c"><b>2. 초대 받기</b><p>설치가 끝나면 이 화면으로 돌아와 누르세요.</p><a id="o" href="#">앱에서 초대 열기</a></div>
<div class="c"><b>안 되면</b><p>링크를 복사해서 앱 첫 화면의 '초대 링크로 들어가기'에 붙여넣으세요. 받기가 안 되면 크롬에 붙여넣어 여세요.</p><button class="g" id="c">링크 복사</button></div>
<script>var k=location.hash.slice(1),b=encodeURIComponent(location.origin);if(!/^[a-z0-9]{24}$/.test(k))document.querySelector('h1').textContent='초대 링크가 잘렸어요. 다시 받아 주세요.';
document.getElementById('o').href='intent://join?base='+b+'&code='+k+'#Intent;scheme=drivelog;package=com.mini.drivelog;end';
document.getElementById('c').onclick=function(){var t=this;function ok(){t.textContent='복사했어요'}if(navigator.clipboard)navigator.clipboard.writeText(location.href).then(ok);else{var i=document.createElement('textarea');i.value=location.href;document.body.appendChild(i);i.select();document.execCommand('copy');i.remove();ok()}}</script></body></html>`;
module.exports = { Share, JOIN_HTML, MAX_GUESTS };
