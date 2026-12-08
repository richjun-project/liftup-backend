#!/usr/bin/env node
// 신규 가입자 첫 화면 콜드 경로 + 알림 기기 동시 등록 — 운영 스모크(2026-12-08). 테스트 기기 계정(x-test-device: 1)을 만들고 끝나면 지운다.
// 근거: 12-08 실가입자 472 의 온보딩 끝 — 템플릿 추천 6초(앱 제한 3초 → 499), 같은 FCM 토큰 동시 등록 500.
//  1) 템플릿 추천 3번 모두 3초 안(앱 제한), 성공 응답
//  2) 같은 가짜 토큰을 동시에 4번 등록 → 전부 201
//  3) 계정 삭제 200(기기 행도 함께 정리)
//   node scripts/smoke/cold-path-device-race-smoke.mjs → COLD_PATH_DEVICE_RACE_OK
const BASE = 'https://api.liftupai.net';
let token = null;
async function call(method, path, body) {
  const t0 = Date.now();
  const res = await fetch(BASE + path + (path.includes('?') ? '&' : '?') + 'locale=en', {
    method, headers: { 'content-type': 'application/json', 'x-test-device': '1', 'x-platform': 'android', 'x-app-version': '1.1.63+80', ...(token ? { authorization: 'Bearer ' + token } : {}) },
    body: body ? JSON.stringify(body) : undefined,
  });
  let json = null; try { json = await res.json(); } catch {}
  return { status: res.status, json, ms: Date.now() - t0 };
}
const out = { recommend_ms: [], recommend_codes: [] };
let ok = false;
try {
  const reg = await call('POST', '/api/auth/device/register', {
    device_id: `cold-path-smoke-${Date.now()}`, nickname: 'check', experience_level: 'beginner', goals: ['muscle_gain'],
    body_info: { gender: 'male', height: 175, weight: 70 },
    workout_preferences: { weekly_days: 4, workout_split: 'upper_lower', workout_duration: 90, available_equipment: ['BARBELL', 'DUMBBELL', 'MACHINE', 'CABLE'] },
    notification_enabled: false,
  });
  token = reg.json?.data?.access_token; out.register = reg.status;
  if (!token) throw new Error('register failed ' + reg.status);

  for (let i = 0; i < 3; i++) {
    const r = await call('POST', '/api/v2/templates/recommend', {
      experience_level: 'beginner', goals: ['muscle_gain'], weekly_days: 4, session_duration: 90,
      equipment: ['barbell', 'dumbbell', 'machine', 'cable'], injuries: [],
    });
    out.recommend_ms.push(r.ms); out.recommend_codes.push(r.json?.data?.template_code ?? r.status);
  }
  const fake = `smoke-${Date.now()}:APA91b-cold-path-race`;
  const regs = await Promise.all([1, 2, 3, 4].map(() => call('POST', '/api/notifications/register', { device_token: fake, platform: 'android', app_version: '1.1.63+80' })));
  out.device_register = regs.map(r => r.status);

  ok = out.recommend_ms.every(ms => ms < 3000) && out.recommend_codes.every(c => typeof c === 'string')
    && out.device_register.every(s => s === 201);
} catch (e) {
  out.error = String(e);
} finally {
  if (token) { const del = await call('DELETE', '/api/users/account'); out.deleted = del.status; if (del.status !== 200) ok = false; }
}
console.log(JSON.stringify(out));
if (ok) console.log('COLD_PATH_DEVICE_RACE_OK'); else process.exit(1);
