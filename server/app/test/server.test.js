'use strict';
// 실행: node test/server.test.js   (가짜 테슬라 API, 가짜 tesla-jws, MQTT 없이)
const assert = require('assert');
const fs = require('fs');
const os = require('os');
const path = require('path');
const http = require('http');

const tmp = fs.mkdtempSync(path.join(os.tmpdir(), 'dl-'));
const jws = path.join(tmp, 'jws.sh');
fs.writeFileSync(jws, '#!/bin/sh\ncat "$6" > "' + tmp + '/signed.json"\necho signed-token\n', { mode: 0o755 });
let teslaCalls = [];
let skip = null;
const fake = http.createServer((req, res) => {
  let b = '';
  req.on('data', (c) => (b += c));
  req.on('end', () => {
    teslaCalls.push({ url: req.url, auth: req.headers.authorization, body: JSON.parse(b || '{}') });
    res.end(JSON.stringify({ response: { updated_vehicles: skip ? 0 : 1, skipped_vehicles: skip ? { [skip]: ['5YJ3E1EA1KF000001'] } : {} } }));
  });
});

Object.assign(process.env, { DATA_DIR: tmp, BASE_DOMAIN: '1-2-3-4.sslip.io', MQTT_URL: 'none', TESLA_JWS: jws, PARK_CONFIRM_SECONDS: '0.3', WARM_CERT: '0', ANSWER_SECONDS: '0.4', SETUP_CODE: 'code1code1code1code1', LIVE_SETTLE_MS: '20', PORT: '0' });

const req = (port, method, p, { host = '1-2-3-4.sslip.io', token, body } = {}) =>
  new Promise((ok, no) => {
    const r = http.request({ port, method, path: p, headers: { host, ...(token ? { authorization: `Bearer ${token}` } : {}), 'content-type': 'application/json' } }, (res) => {
      let d = '';
      res.on('data', (c) => (d += c));
      res.on('end', () => ok({ status: res.statusCode, text: d, json: (() => { try { return JSON.parse(d); } catch { return null; } })() }));
    });
    r.on('error', no);
    if (body) r.write(JSON.stringify(body));
    r.end();
  });
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

(async () => {
  await new Promise((r) => fake.listen(0, r));
  process.env.TESLA_API_BASE = `http://127.0.0.1:${fake.address().port}`;
  const app = require('../server');
  const server = app.start();
  await new Promise((r) => server.once('listening', r));
  const port = server.address().port;
  const VIN = '5YJ3E1EA1KF000001';

  // 1) 텔레메트리 인증서가 만들어짐
  assert.ok(fs.existsSync(path.join(tmp, 'telemetry/ca.crt')), 'CA 인증서');
  assert.ok(fs.readFileSync(path.join(tmp, 'telemetry/config.json'), 'utf8').includes('server.crt'));

  // 2) 등록 → 전용 주소, 토큰
  assert.strictEqual((await req(port, 'POST', '/api/register')).status, 403, '코드 없이는 못 들어옴');
  assert.strictEqual((await req(port, 'POST', '/api/register', { body: { code: 'code1code1code1code2' } })).json.code, 'bad_code');
  const reg = await req(port, 'POST', '/api/register', { body: { code: 'code1code1code1code1' } });
  assert.strictEqual(reg.status, 200);
  const { id, host } = reg.json;
  let { token } = reg.json;
  assert.match(id, /^u-[a-z0-9]{8}$/);
  assert.strictEqual(host, `${id}.1-2-3-4.sslip.io`);

  // 3) 전용 주소에서 공개키, 다른 경로는 404, 없는 주소도 404
  const key = await req(port, 'GET', '/.well-known/appspecific/com.tesla.3p.public-key.pem', { host });
  assert.strictEqual(key.status, 200);
  assert.match(key.text, /BEGIN PUBLIC KEY/);
  assert.strictEqual((await req(port, 'GET', '/api/me', { host })).status, 404);
  assert.match((await req(port, 'GET', '/auth/callback.html?code=x&state=y', { host })).text, /drivelog:\/\/auth-callback/);
  assert.strictEqual((await req(port, 'GET', '/.well-known/appspecific/com.tesla.3p.public-key.pem', { host: 'u-zzzzzzzz.1-2-3-4.sslip.io' })).status, 404);

  // 4) Caddy 인증서 허락: 기본 주소와 있는 공간만
  assert.strictEqual((await req(port, 'GET', '/caddy/ask?domain=1-2-3-4.sslip.io')).status, 200);
  assert.strictEqual((await req(port, 'GET', `/caddy/ask?domain=${host}`)).status, 200);
  assert.strictEqual((await req(port, 'GET', '/caddy/ask?domain=u-zzzzzzzz.1-2-3-4.sslip.io')).status, 404);
  assert.strictEqual((await req(port, 'GET', '/caddy/ask?domain=evil.com')).status, 404);

  // 5) 인증 없으면 401, 틀린 토큰도 401
  assert.strictEqual((await req(port, 'GET', '/api/me')).status, 401);
  assert.strictEqual((await req(port, 'GET', '/api/me', { token: `${id}.wrongwrongwrongwrongwrong` })).status, 401);
  assert.strictEqual((await req(port, 'GET', '/api/me', { token })).json.cars, 0);

  // 6) 차 설정: Gear만 담긴 설정에 서명 → 테슬라로 전송. 토큰은 저장 안 함
  const v = await req(port, 'POST', '/api/vehicle', { token, body: { vin: VIN, accessToken: 'AT-1' } });
  assert.strictEqual(v.status, 200, v.text);
  const signed = JSON.parse(fs.readFileSync(path.join(tmp, 'signed.json'), 'utf8'));
  assert.deepStrictEqual(Object.keys(signed.fields), ['Gear'], '위치 등 다른 필드가 없어야 함');
  assert.strictEqual(signed.hostname, '1-2-3-4.sslip.io');
  assert.match(signed.ca, /BEGIN CERTIFICATE/);
  assert.strictEqual(teslaCalls[0].url, '/api/1/vehicles/fleet_telemetry_config_jws');
  assert.strictEqual(teslaCalls[0].auth, 'Bearer AT-1');
  assert.deepStrictEqual(teslaCalls[0].body, { vins: [VIN], token: 'signed-token' });
  const allData = execAll(tmp);
  assert.ok(!allData.includes(VIN), 'VIN 원문이 저장되면 안 됨');
  assert.ok(!allData.includes('AT-1'), '테슬라 토큰이 저장되면 안 됨');

  // 7) 거절 사유 안내
  skip = 'missing_key';
  const bad = await req(port, 'POST', '/api/vehicle', { token, body: { vin: VIN, accessToken: 'AT-1' } });
  assert.strictEqual(bad.status, 409);
  assert.match(bad.json.error, /열쇠/);
  skip = null;

  // 8) SSE: hello → D(출발) → P 잠깐 후 D (주행 계속, 신호 없음) → P 유지(주차)
  const events = [];
  const sse = http.get({ port, path: '/api/events', headers: { host: '1-2-3-4.sslip.io', authorization: `Bearer ${token}` } }, (res) => {
    res.setEncoding('utf8');
    res.on('data', (c) => {
      for (const m of c.matchAll(/event: (\w+)/g)) events.push(m[1]);
    });
  });
  await sleep(100);
  app.onTelemetry(`tesla/${VIN}/v/Gear`, Buffer.from('"ShiftStateP"'));
  await sleep(50);
  app.onTelemetry(`tesla/${VIN}/v/Gear`, Buffer.from('"ShiftStateD"'));
  await sleep(50);
  assert.deepStrictEqual(events, ['hello', 'drive'], '처음 P 직후 D여도 바로 출발 신호');
  app.onTelemetry(`tesla/${VIN}/v/Gear`, Buffer.from('"ShiftStateR"')); // 주행 중 R: 신호 없음
  app.onTelemetry(`tesla/${VIN}/v/Location`, Buffer.from('{"latitude":37.5,"longitude":127}')); // 와도 무시
  app.onTelemetry(`tesla/${VIN}/v/Gear`, Buffer.from('"ShiftStateP"'));
  await sleep(100);
  app.onTelemetry(`tesla/${VIN}/v/Gear`, Buffer.from('"ShiftStateD"')); // P 잠깐 → 다시 출발
  await sleep(400);
  assert.deepStrictEqual(events, ['hello', 'drive'], `잠깐 P는 주차 아님: ${events}`);
  app.onTelemetry(`tesla/${VIN}/v/Gear`, Buffer.from('"ShiftStateP"'));
  await sleep(450);
  assert.deepStrictEqual(events, ['hello', 'drive', 'park']);
  app.onTelemetry('tesla/5YJ3E1EA1KF999999/v/Gear', Buffer.from('"ShiftStateD"')); // 등록 안 된 차
  await sleep(50);
  assert.deepStrictEqual(events, ['hello', 'drive', 'park']);
  assert.strictEqual((await req(port, 'GET', '/api/me', { token })).json.last.type, 'park');
  assert.ok(!execAll(tmp).includes('37.5'), '위치가 저장되면 안 됨');

  // 8-2) 본인 차 위치 중계: 켜기 → 설정에 위치 포함, 값은 폰으로만 가고 디스크에 안 남음, 다른 차는 거절
  const lv = await req(port, 'POST', '/api/vehicle', { token, body: { vin: VIN, accessToken: 'AT-1', live: true } });
  assert.deepStrictEqual([lv.status, lv.json.live], [200, true], lv.text);
  assert.deepStrictEqual(JSON.parse(fs.readFileSync(path.join(tmp, 'signed.json'), 'utf8')).fields, app.LIVE_FIELDS);
  const sf = path.join(tmp, 'spaces', id, 'space.json');
  const saved = fs.readFileSync(sf, 'utf8');
  fs.writeFileSync(sf, JSON.stringify({ ...JSON.parse(saved), owner: false })); // 코드로 들어오지 않은 폰
  const other = await req(port, 'POST', '/api/vehicle', { token, body: { vin: '5YJ3E1EA1KF999998', accessToken: 'AT-1', live: true } });
  assert.deepStrictEqual([other.status, other.json.code], [409, 'owner_only']);
  fs.writeFileSync(sf, saved);
  const got = [];
  const open = (since) => new Promise((ok) => {
    const r = http.get({ port, path: `/api/events?since=${since}`, headers: { host: '1-2-3-4.sslip.io', authorization: `Bearer ${token}` } }, (res) => {
      res.setEncoding('utf8');
      let buf = '';
      res.on('error', () => {});
      res.on('data', (c) => {
        buf += c;
        let i;
        while ((i = buf.indexOf('\n\n')) >= 0) {
          const m = /event: (\w+)\ndata: (.*)/.exec(buf.slice(0, i));
          buf = buf.slice(i + 2);
          if (m) got.push([m[1], JSON.parse(m[2])]);
        }
      });
      ok(r);
    });
    r.on('error', () => {});
  });
  const T = (f, v) => app.onTelemetry(`tesla/${VIN}/v/${f}`, Buffer.from(v));
  const l1 = await open(0);
  await sleep(50);
  T('Location', '{"latitude":37.511111,"longitude":127.1}'); // 주차 중 위치는 폰으로도 안 보냄
  await sleep(80);
  assert.deepStrictEqual(got.map((x) => x[0]), ['hello']);
  T('Gear', '"ShiftStateD"');
  T('Location', '{"latitude":37.522222,"longitude":127.11}');
  T('VehicleSpeed', '37.28');
  T('Odometer', '15343.0');
  T('BatteryLevel', '55.7');
  T('EnergyRemaining', '34.9');
  await sleep(80);
  assert.deepStrictEqual(got.map((x) => x[0]), ['hello', 'drive', 'pos'], '한 묶음은 한 번만');
  const pos = got[2][1];
  assert.deepStrictEqual([pos.lat, pos.lng, pos.speed, pos.battery, pos.energy, pos.driving], [37.522222, 127.11, 60, 55.7, 34.9, true]);
  assert.ok(Math.abs(pos.odo - 24692.165) < 0.01, `마일→km ${pos.odo}`);
  l1.destroy(); // 끊긴 사이의 위치를 다시 이어 받음
  await sleep(50);
  T('Location', '{"latitude":37.533333,"longitude":127.12}');
  await sleep(80);
  got.length = 0;
  const l2 = await open(pos.at);
  await sleep(60);
  assert.deepStrictEqual(got.map((x) => [x[0], x[1].lat]), [['hello', undefined], ['pos', 37.533333]]);
  T('Gear', '"ShiftStateP"');
  await sleep(450);
  assert.strictEqual(got.at(-1)[0], 'park');
  assert.deepStrictEqual([got.at(-1)[1].snap.lat, got.at(-1)[1].snap.driving], [37.533333, false]);
  got.length = 0; // 충전
  T('DetailedChargeState', '"DetailedChargeStateCharging"');
  await sleep(60);
  assert.deepStrictEqual([got[0][0], got[0][1].charge], ['pos', 'Charging']);
  const disk = execAll(tmp);
  for (const x of ['37.51', '37.52', '37.53', '127.1', VIN]) assert.ok(!disk.includes(x), `디스크에 ${x}가 남으면 안 됨`);
  // 다시 기어만으로 돌리면 위치는 버림
  assert.strictEqual((await req(port, 'POST', '/api/vehicle', { token, body: { vin: VIN, accessToken: 'AT-1' } })).json.live, false);
  got.length = 0;
  T('Gear', '"ShiftStateD"');
  T('Location', '{"latitude":37.544444,"longitude":127.13}');
  await sleep(80);
  assert.deepStrictEqual(got.map((x) => x[0]), ['drive']);
  assert.ok(!('snap' in got[0][1]));
  l2.destroy();

  // 8-3) 값이 안 바뀌어도(신호 대기) 주행 중이면 30초마다 다시 알리고, 차가 5분 조용하면 멈춤. 메모리는 5분치만
  {
    const { Live } = require('../lib/live');
    let t = 1e12;
    const out = [];
    const L = new Live({ send: (_, s) => out.push(s), isDriving: () => true, now: () => t, settleMs: 0 });
    L.field('h', 'Location', '{"latitude":37.5,"longitude":127}');
    await sleep(10);
    for (let i = 0; i < 120; i++) (t += 10_000), L.tick(); // 20분
    assert.strictEqual(out.length, 1 + 9);
    assert.strictEqual(L.since('h', 0).length, 0);
    L.forget('h');
  }

  // 8-4) 지인과 같이 보기
  {
    assert.strictEqual((await req(port, 'POST', '/api/vehicle', { token, body: { vin: VIN, accessToken: 'AT-1', live: true } })).json.live, true);
    assert.strictEqual((await req(port, 'POST', '/api/invite')).status, 401, '주인만 초대');
    const inv = (await req(port, 'POST', '/api/invite', { token, body: { name: '<b>엄마</b>', history: true } })).json;
    assert.match(inv.link, /^https:\/\/1-2-3-4\.sslip\.io\/join#[a-z0-9]{24}$/);
    assert.ok(!execAll(tmp).includes(inv.code), '초대 코드 원문은 저장 안 함');
    assert.match((await req(port, 'GET', '/join')).text, /intent:\/\/join/);
    assert.strictEqual((await req(port, 'POST', '/api/join', { body: { code: 'x'.repeat(24) } })).json.code, 'bad_invite');
    const g = (await req(port, 'POST', '/api/join', { body: { code: inv.code } })).json;
    assert.match(g.token, /^g-[a-z0-9]{8}\./);
    assert.strictEqual(g.name, 'b엄마/b');
    assert.strictEqual((await req(port, 'POST', '/api/join', { body: { code: inv.code } })).status, 403, '한 번만 쓸 수 있음');
    // 지인은 주인 권한이 하나도 없음
    for (const [m, p] of [['POST', '/api/vehicle'], ['POST', '/api/invite'], ['GET', '/api/guests'], ['DELETE', '/api/guests?id=x'], ['POST', '/api/answer?rid=x'], ['GET', '/api/me']])
      assert.strictEqual((await req(port, m, p, { token: g.token, body: m === 'POST' ? { vin: VIN, accessToken: 'x', live: true } : undefined })).status, 403, `${m} ${p}`);
    const stream = (tk, on) => new Promise((ok) => {
      const r = http.get({ port, path: '/api/events', headers: { host: '1-2-3-4.sslip.io', authorization: `Bearer ${tk}` } }, (res) => {
        let buf = '';
        res.setEncoding('utf8');
        res.on('error', () => {});
        res.on('data', (c) => {
          buf += c;
          for (let i; (i = buf.indexOf('\n\n')) >= 0; buf = buf.slice(i + 2)) {
            const m = /event: (\w+)\ndata: (.*)/.exec(buf.slice(0, i));
            if (m) on(m[1], JSON.parse(m[2]));
          }
        });
        ok(r);
      });
      r.on('error', () => {});
    });
    // 주인 폰이 꺼져 있으면 바로 알려줌
    assert.strictEqual((await req(port, 'GET', '/api/history', { token: g.token })).json.code, 'owner_offline');
    const asks = [];
    const own = await stream(token, (t, d) => {
      if (t !== 'ask') return;
      asks.push(d);
      if (d.starts?.[0] === 999) return; // 대답 안 함
      req(port, 'POST', `/api/answer?rid=${d.rid}`, { token, body: { secretPlace: '37.987654', starts: d.starts || null } });
    });
    const seen = [];
    const gs = await stream(g.token, (t, d) => seen.push([t, d]));
    await sleep(60);
    T('Gear', '"ShiftStateP"');
    await sleep(400);
    T('Gear', '"ShiftStateD"');
    T('Location', '{"latitude":37.555555,"longitude":127.14}');
    await sleep(80);
    assert.deepStrictEqual(seen.filter((x) => x[0] !== 'park').map((x) => x[0]), ['hello', 'drive', 'pos'], '지인도 같은 신호를 받음');
    assert.strictEqual(seen.at(-1)[1].lat, 37.555555);
    assert.ok(!JSON.stringify(seen).includes(VIN) && !JSON.stringify(seen).includes(id), 'VIN이나 주인 공간 번호는 안 보냄');
    // 지난 기록: 주인 폰의 답이 그대로 지나감
    assert.deepStrictEqual((await req(port, 'GET', '/api/history', { token: g.token })).json, { secretPlace: '37.987654', starts: null });
    assert.deepStrictEqual((await req(port, 'GET', '/api/history?starts=1,2,abc,-3', { token: g.token })).json.starts, [1, 2]);
    assert.strictEqual(asks[0].from, 0);
    assert.strictEqual((await req(port, 'GET', '/api/history?starts=999', { token: g.token })).json.code, 'owner_offline', '대답 없으면 시간 초과');
    assert.strictEqual((await req(port, 'POST', `/api/answer?rid=${asks[0].rid}`, { token, body: {} })).status, 404);
    // 지난 기록을 끈 초대: 들어온 때부터만 물어봄
    const inv2 = (await req(port, 'POST', '/api/invite', { token, body: { name: '친구', history: false } })).json;
    const g2 = (await req(port, 'POST', '/api/join', { body: { code: inv2.code } })).json;
    await req(port, 'GET', '/api/history', { token: g2.token });
    assert.ok(asks.at(-1).from > Date.now() - 5000);
    const gl = (await req(port, 'GET', '/api/guests', { token })).json.guests;
    assert.deepStrictEqual(gl.map((x) => [x.name, x.online, x.history]), [['b엄마/b', true, true], ['친구', false, false]]);
    assert.ok(!JSON.stringify(gl).includes('tokenHash'));
    // 빼면 즉시 끊기고 다시 못 들어옴. 스스로 그만 보기도 됨
    assert.strictEqual((await req(port, 'DELETE', `/api/guests?id=${gl[0].id}`, { token })).status, 200);
    await sleep(50);
    assert.strictEqual(seen.at(-1)[0], 'ended');
    assert.strictEqual((await req(port, 'GET', '/api/history', { token: g.token })).json.code, 'guest_ended');
    assert.strictEqual((await req(port, 'DELETE', '/api/me', { token: g2.token })).status, 200);
    assert.strictEqual((await req(port, 'GET', '/api/me', { token })).status, 200, '지인이 나가도 주인은 그대로');
    assert.deepStrictEqual((await req(port, 'GET', '/api/guests', { token })).json.guests, []);
    const d2 = execAll(tmp);
    for (const x of ['37.98', '37.55', '127.14', g.token.split('.')[1]]) assert.ok(!d2.includes(x), `디스크에 ${x}가 남으면 안 됨`);
    // 5명까지
    for (let i = 0; i < 5; i++) {
      const c = (await req(port, 'POST', '/api/invite', { token, body: { name: `n${i}` } })).json.code;
      const { Share } = require('../lib/share');
      assert.ok(Share && c);
      const sp = path.join(tmp, 'spaces', id, 'space.json');
      const o = JSON.parse(fs.readFileSync(sp, 'utf8'));
      o.guests = [...(o.guests || []), { id: `g-aaaaaaa${i}`, name: 'x', tokenHash: 'x', joinedAt: 1, seenAt: Date.now() }];
      fs.writeFileSync(sp, JSON.stringify(o));
    }
    assert.strictEqual((await req(port, 'POST', '/api/invite', { token, body: { name: 'n6' } })).json.code, 'full');
    own.destroy();
    gs.destroy();
    T('Gear', '"ShiftStateP"');
    await sleep(400);
  }

  // 9) 개인정보 처리방침
  assert.match((await req(port, 'GET', '/privacy')).text, /위치를 저장하지 않습니다/);

  assert.match((await req(port, 'GET', '/connect')).text, /drivelog:\/\/server\?base=https%3A%2F%2F1-2-3-4\.sslip\.io[\s\S]*1\.2\.3\.4/);

  // 9-2) 앱을 다시 깔면(새 코드) 예전 공간을 이어 쓰고, 예전 폰은 끊김. 코드 없는 옛 서버는 차가 있으면 닫힘
  process.env.SETUP_CODE = 'code2code2code2code2';
  assert.strictEqual((await req(port, 'POST', '/api/register', { body: { code: 'code1code1code1code1' } })).status, 403);
  const again = await req(port, 'POST', '/api/register', { body: { code: 'code2code2code2code2' } });
  assert.deepStrictEqual([again.json.id, again.json.cars], [id, 1]);
  assert.strictEqual((await req(port, 'GET', '/api/me', { token })).status, 401);
  process.env.SETUP_CODE = '';
  assert.strictEqual((await req(port, 'POST', '/api/register')).status, 403);
  token = again.json.token;

  // 10) 연결 해제 → 모두 삭제
  assert.strictEqual((await req(port, 'DELETE', '/api/me', { token })).status, 200);
  assert.strictEqual((await req(port, 'GET', '/api/me', { token })).status, 401);
  assert.strictEqual((await req(port, 'GET', '/.well-known/appspecific/com.tesla.3p.public-key.pem', { host })).status, 404);
  assert.deepStrictEqual(JSON.parse(fs.readFileSync(path.join(tmp, 'vins.json'), 'utf8')), {});

  sse.destroy();
  server.close();
  fake.close();
  console.log('✅ 서버 테스트 통과');
  process.exit(0);
})().catch((e) => {
  console.error('❌', e);
  process.exit(1);
});

function execAll(dir) {
  let s = '';
  for (const f of fs.readdirSync(dir, { recursive: true })) {
    const p = path.join(dir, f);
    if (fs.statSync(p).isFile() && !p.endsWith('.sh')) s += fs.readFileSync(p, 'utf8');
  }
  return s;
}
