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

Object.assign(process.env, { DATA_DIR: tmp, BASE_DOMAIN: '1-2-3-4.sslip.io', MQTT_URL: 'none', TESLA_JWS: jws, PARK_CONFIRM_SECONDS: '0.3', WARM_CERT: '0', PORT: '0' });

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
  const reg = await req(port, 'POST', '/api/register');
  assert.strictEqual(reg.status, 200);
  const { id, host, token } = reg.json;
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

  // 9) 개인정보 처리방침
  assert.match((await req(port, 'GET', '/privacy')).text, /위치를 받지도, 저장하지도 않습니다/);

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
