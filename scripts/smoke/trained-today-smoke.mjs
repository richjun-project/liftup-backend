#!/usr/bin/env node
// 오늘 운동을 끝낸 뒤 코치 답 운영 스모크(2026-12-15, 실제 Gemini, 백엔드 8249658).
// 12-14 첫 유료 사용자(524, 일본어 Android)의 흐름을 테스트 기기 계정으로 따라 한다 — 끝나면 지운다(삭제 실패 = 실패).
//  1) 상급 전신 템플릿 → 운동 완료 → "有酸素はしてもいい？" — 다음 Day 를 '오늘' 하라고 하지 않는다
//  2) 식단 기록 두 번 — 답마다 같은 운동·무게 문장으로 끝나지 않는다(3개 답 중 같은 'NNkg × N回' 문장 최대 1번)
//   node scripts/smoke/trained-today-smoke.mjs → TRAINED_TODAY_SMOKE_OK
const BASE = 'https://api.liftupai.net';
const GYM = ['BARBELL', 'DUMBBELL', 'MACHINE', 'CABLE', 'OTHER', 'BODYWEIGHT'];
let token = null;
async function call(method, path, body) {
  const res = await fetch(BASE + path + (path.includes('?') ? '&' : '?') + 'locale=ja', {
    method, headers: { 'content-type': 'application/json', 'x-test-device': '1', 'x-platform': 'android', 'x-app-version': '2.0.2+85', ...(token ? { authorization: 'Bearer ' + token } : {}) },
    body: body ? JSON.stringify(body) : undefined,
  });
  let json = null; try { json = await res.json(); } catch {}
  return { status: res.status, json };
}
const out = { replies: [] };
let ok = false;
try {
  const reg = await call('POST', '/api/auth/device/register', {
    device_id: `trained-today-smoke-${Date.now()}`, nickname: '点検', experience_level: 'advanced', goals: ['muscle_gain'],
    body_info: { gender: 'male', age: 26, height: 162, weight: 57 },
    workout_preferences: { weekly_days: 5, workout_split: 'auto', workout_duration: 60, available_equipment: GYM },
    notification_enabled: false,
  });
  token = reg.json?.data?.access_token; out.register = reg.status;
  if (!token) throw new Error('register failed ' + reg.status);
  await call('PUT', '/api/users/settings', { app: { language: 'ja', time_zone: 'Asia/Tokyo' } });
  await call('PUT', '/api/users/profile', { available_equipment: GYM });
  out.apply = (await call('POST', '/api/v2/templates/advanced_fullbody/apply', {})).status;
  const day1 = (await call('GET', '/api/v2/plans/active/days/1')).json?.data;
  const ex = (day1?.exercises || []).slice(0, 3);
  const start = await call('POST', '/api/v2/workouts/start/new', { workout_type: 'empty' });
  const sid = start.json?.data?.session_id;
  out.start = { status: start.status, session: sid, exercises: ex.length };
  await new Promise(r => setTimeout(r, 70_000)); // 세션이 사람 속도로 보이게(SessionQuality)
  const body = { duration: 25, exercises: ex.map(e => ({ exercise_id: e.exercise_id, sets: [1, 2, 3].map(() => ({ weight: 40, reps: 8, completed: true })) })) };
  out.complete = sid ? (await call('PUT', `/api/v2/workouts/${sid}/complete`, body)).status : 0;
  const plan = (await call('GET', '/api/v2/plans/active')).json?.data;
  out.current_day = plan?.current_day;

  for (const message of ['有酸素はしてもいい？', '昼は唐揚げ定食を食べた。記録して', '夜はサラダチキンとご飯を食べた。記録して']) {
    const c = await call('POST', '/api/ai/chat', { message });
    out.replies.push({ message, status: c.status, tools: (c.json?.data?.tools || []).map(t => t.name + (t.changed ? ':changed' : '')), reply: c.json?.data?.reply || c.json?.data?.response || '' });
  }
  const texts = out.replies.map(r => r.reply);
  // 다음 Day 를 오늘 하라는 말: "今日のDay 2", "今日は…Day 2", "今すぐ…" 류
  out.today_push = texts.filter(t => /今日(の|は)?\s*Day\s*\d|今日.{0,12}(下半身|脚|スクワット).{0,20}(やり切|始め|挑め)|今すぐ.{0,20}(始め|担げ)/.test(t)).length;
  // 같은 무게 처방 문장이 여러 답에 반복되는지
  const rx = texts.map(t => [...t.matchAll(/(\d+(?:\.\d+)?)\s*kg\s*[×x]\s*(\d+)\s*回/g)].map(m => `${m[1]}x${m[2]}`));
  const counts = {}; rx.forEach(list => new Set(list).forEach(k => { counts[k] = (counts[k] || 0) + 1; }));
  out.repeated_prescriptions = Object.entries(counts).filter(([, n]) => n > 1);
  ok = out.apply === 200 && out.complete === 200 && out.replies.every(r => r.status === 200 && r.reply.length > 0)
    && out.today_push === 0 && out.repeated_prescriptions.length === 0;
} catch (e) {
  out.error = String(e);
} finally {
  if (token) { const del = await call('DELETE', '/api/users/account'); out.deleted = del.status; if (del.status !== 200) ok = false; }
}
console.log(JSON.stringify(out, null, 1));
if (ok) console.log('TRAINED_TODAY_SMOKE_OK'); else process.exit(1);
