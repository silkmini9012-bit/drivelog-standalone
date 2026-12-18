'use strict';
// 텔레메트리 기어 값 → 'P' | 'R' | 'N' | 'D' | null

function parseJsonish(raw) {
  if (raw == null) return null;
  if (Buffer.isBuffer(raw)) raw = raw.toString('utf8');
  if (typeof raw !== 'string') return raw;
  const s = raw.trim();
  try {
    return JSON.parse(s);
  } catch {
    return s;
  }
}

// "ShiftStateD", "D", {"shiftStateValue":"ShiftStateD"} 등 → 'P' | 'R' | 'N' | 'D' | null
function normalizeGear(raw) {
  let v = parseJsonish(raw);
  if (v && typeof v === 'object') {
    const first = Object.values(v).find((x) => typeof x === 'string');
    v = first ?? null;
  }
  if (typeof v !== 'string') return null;
  const s = v.replace(/^"+|"+$/g, '').replace(/^shift_?state/i, '').trim().toUpperCase();
  return ['P', 'R', 'N', 'D'].includes(s) ? s : null; // Invalid / SNA / 빈 값은 무시
}

module.exports = { parseJsonish, normalizeGear };
