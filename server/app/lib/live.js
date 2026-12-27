'use strict';
// 주행 정보 중계: 차가 보낸 값을 메모리에서만 합쳐 폰으로 넘긴다. 디스크·로그에는 절대 쓰지 않는다.
const { parseJsonish } = require('./gear');
const MI = 1.609344;
const KEEP_MS = 5 * 60_000; // 폰 연결이 잠깐 끊겼을 때 이어 보내려고 메모리에 두는 시간
const ALIVE_MS = 5 * 60_000; // 차에서 아무 값도 안 오면(지하 등) 이 시간 뒤엔 다시 알리기를 멈춤

function num(raw) {
  let v = parseJsonish(raw);
  if (v && typeof v === 'object') v = Object.values(v).find((x) => typeof x === 'number' || typeof x === 'string');
  if (v == null || v === '') return null;
  const n = Number(v);
  return Number.isFinite(n) ? n : null;
}
function location(raw) {
  let v = parseJsonish(raw);
  if (v && typeof v === 'object' && v.locationValue) v = v.locationValue;
  const lat = Number(v?.latitude ?? v?.lat);
  const lng = Number(v?.longitude ?? v?.lng);
  return Number.isFinite(lat) && Number.isFinite(lng) && (lat || lng) && Math.abs(lat) <= 90 && Math.abs(lng) <= 180 ? { lat, lng } : null;
}
function charging(raw) {
  let v = parseJsonish(raw);
  if (v && typeof v === 'object') v = Object.values(v).find((x) => typeof x === 'string');
  if (typeof v !== 'string') return null;
  const s = v.replace(/^"+|"+$/g, '').replace(/^detailedchargestate/i, '');
  return !s || /^(unknown|invalid)$/i.test(s) ? null : /^charging$/i.test(s) ? 'Charging' : s;
}

class Live {
  /** send(vinHash, snapshot): 폰으로 보내기, isDriving(vinHash) */
  constructor({ send, isDriving, now = Date.now, settleMs = 300 }) {
    Object.assign(this, { send, isDriving, now, settleMs });
    this.cars = new Map();
  }
  car(h) {
    if (!this.cars.has(h)) this.cars.set(h, { v: {}, ring: [], heardAt: 0, sentAt: 0, timer: null });
    return this.cars.get(h);
  }
  field(h, name, raw) {
    const c = this.car(h);
    const v = c.v;
    let emit = false;
    if (name === 'Location') {
      const l = location(raw);
      if (l) {
        v.lat = l.lat;
        v.lng = l.lng;
        emit = this.moving(h, v);
      }
    } else if (name === 'VehicleSpeed') {
      const n = num(raw);
      if (n != null && n >= 0) {
        v.speed = Math.round(n * MI * 10) / 10;
        emit = this.moving(h, v);
      }
    } else if (name === 'Odometer') {
      const n = num(raw);
      if (n > 0) v.odo = Math.round(n * MI * 1000) / 1000;
    } else if (name === 'BatteryLevel') {
      const n = num(raw);
      if (n != null && n >= 0 && n <= 100) v.battery = Math.round(n * 10) / 10;
      emit = v.charge === 'Charging';
    } else if (name === 'EnergyRemaining') {
      const n = num(raw);
      if (n != null && n >= 0 && n < 200) v.energy = Math.round(n * 100) / 100;
      emit = v.charge === 'Charging';
    } else if (name === 'DetailedChargeState') {
      const s = charging(raw);
      if (s) {
        emit = (s === 'Charging') !== (v.charge === 'Charging');
        v.charge = s;
      }
    } else return;
    c.heardAt = this.now();
    // 한 묶음으로 온 값(위치·속도…)이 순서대로 들어오므로 잠깐 모아 한 번만 보냄
    if (emit && !c.timer) c.timer = setTimeout(() => ((c.timer = null), this.push(h)), this.settleMs);
  }
  moving(h, v) {
    return this.isDriving(h) || (v.speed || 0) > 1;
  }
  snapshot(h, extra) {
    return { at: this.now(), driving: this.isDriving(h), ...this.car(h).v, ...extra };
  }
  push(h) {
    const c = this.car(h);
    const s = this.snapshot(h);
    c.sentAt = s.at;
    c.ring = c.ring.filter((x) => s.at - x.at < KEEP_MS);
    c.ring.push(s);
    this.send(h, s);
  }
  /** 신호 대기처럼 값이 안 바뀌면 차가 아무것도 안 보냄 → 30초마다 마지막 값을 다시 알려 '주행 중'을 유지 */
  tick() {
    const t = this.now();
    for (const [h, c] of this.cars) {
      c.ring = c.ring.filter((x) => t - x.at < KEEP_MS);
      if (this.isDriving(h) && c.v.lat != null && t - c.sentAt >= 30_000 && t - c.heardAt < ALIVE_MS) this.push(h);
    }
  }
  since(h, at) {
    const t = this.now();
    return (this.cars.get(h)?.ring || []).filter((x) => x.at > at && t - x.at < KEEP_MS);
  }
  forget(h) {
    clearTimeout(this.cars.get(h)?.timer);
    this.cars.delete(h);
  }
}
module.exports = { Live, num, location, charging };
