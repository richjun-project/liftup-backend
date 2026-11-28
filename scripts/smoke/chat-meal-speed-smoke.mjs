#!/usr/bin/env node
// 채팅 식단 기록 속도 스모크(2026-11-28). 테스트 기기 계정으로 "먹었다" 3번(서로 다른 음식) → log_meal changed 와 응답 시간,
// 앱 이벤트 chat_send_result 가 받아들여지는지(accepted 1 — 배포 전엔 허용 목록에 없어 dropped) 확인, 계정 삭제.  node scripts/smoke/chat-meal-speed-smoke.mjs [최대 중간값 ms] → CHAT_MEAL_SPEED_OK
const BASE = 'https://api.liftupai.net';
const LIMIT = Number(process.argv[2] || 999999);
let token = null;
async function call(method, path, body) {
  const t = Date.now();
  const res = await fetch(BASE + path + (path.includes('?') ? '&' : '?') + 'locale=ko', {
    method, headers: { 'content-type': 'application/json', 'x-test-device': '1', 'x-platform': 'android', 'x-app-version': '1.1.55+72', ...(token ? { authorization: 'Bearer ' + token } : {}) },
    body: body ? JSON.stringify(body) : undefined,
  });
  let json = null; try { json = await res.json(); } catch {}
  return { status: res.status, json, ms: Date.now() - t };
}
const out = { meals: [] }; let ok = false;
try {
  const reg = await call('POST', '/api/auth/device/register', {
    device_id: `chat-meal-speed-${Date.now()}`, nickname: '점검', experience_level: 'beginner', goals: ['general_fitness'],
    body_info: { gender: 'male', height: 175, weight: 70 },
    workout_preferences: { weekly_days: 3, workout_split: 'full_body', workout_duration: 30, available_equipment: ['DUMBBELL', 'BODYWEIGHT'] },
    notification_enabled: false,
  });
  token = reg.json?.data?.access_token; if (!token) throw new Error('register ' + reg.status);
  await call('PUT', '/api/users/settings', { app: { language: 'ko', time_zone: 'Asia/Seoul' } });
  for (const msg of ['점심에 김치찌개랑 밥 한 공기 먹었어', '저녁에 치킨 반마리 묵음', '아침은 바나나 하나랑 우유 한 잔']) {
    const r = await call('POST', '/api/ai/chat', { message: msg });
    const tools = (r.json?.data?.tools || []).map((t) => `${t.name}:${t.changed ? 'changed' : t.ok ? 'ok' : 'fail'}`);
    out.meals.push({ msg, status: r.status, ms: r.ms, tools });
  }
  const ev = await call('POST', '/api/v2/events', { events: [{ name: 'chat_send_result', params: { result: 'recovered', duration_ms: 31000, error_type: 'receive_timeout' } }] });
  out.event = { status: ev.status, accepted: ev.json?.data?.accepted, dropped: ev.json?.data?.dropped };
  const ms = out.meals.map((m) => m.ms).sort((a, b) => a - b); out.median_ms = ms[1];
  ok = out.meals.every((m) => m.status === 200 && m.tools.includes('log_meal:changed')) && ev.status === 202 && ev.json?.data?.accepted === 1 && out.median_ms <= LIMIT;
} catch (e) { out.error = String(e); }
finally { if (token) { const d = await call('DELETE', '/api/users/account'); out.deleted = d.status; if (d.status !== 200) ok = false; } }
console.log(JSON.stringify(out, null, 1));
if (ok) console.log('CHAT_MEAL_SPEED_OK'); else process.exit(1);
