#!/usr/bin/env node
// 어제 먹은 것을 채팅으로 말하면 어제(현지) 식단에 들어간다 — 운영 스모크(2026-12-27, 실제 Gemini).
// 12-27 유료 사용자 524: 현지 04:56 "昨日は昼にすし夜はオムライスお菓子もちょっと食べましたプロテインは一回飲みました" → "記録もお願いしますね"
// → log_meal 이 지금 시각(오늘)으로 한 덩어리(DINNER 2,200kcal) 저장 → 오늘 합계가 아침 5시에 이미 2,200kcal.
// 같은 두 마디를 테스트 기기 계정(Asia/Tokyo)으로 보내고: 오늘 합계 0 · 어제(JST) 날짜 기록 ≥1 · 오늘 날짜 기록 0.
// 끝나면 계정을 지운다(삭제 실패 = 실패).   node scripts/smoke/yesterday-meal-smoke.mjs → YESTERDAY_MEAL_OK
const BASE = 'https://api.liftupai.net';
let token = null;
async function call(method, path, body) {
  const res = await fetch(BASE + path + (path.includes('?') ? '&' : '?') + 'locale=ja', {
    method, headers: { 'content-type': 'application/json', 'x-test-device': '1', 'x-platform': 'android', 'x-app-version': '2.0.8+91', ...(token ? { authorization: 'Bearer ' + token } : {}) },
    body: body ? JSON.stringify(body) : undefined,
  });
  let json = null; try { json = await res.json(); } catch {}
  return { status: res.status, json };
}
const jst = d => new Date(new Date(d).getTime() + 9 * 3600_000).toISOString().slice(0, 16).replace('T', ' ');
const todayJst = jst(Date.now()).slice(0, 10);
const yesterdayJst = jst(Date.now() - 86_400_000).slice(0, 10);
const twoDaysAgoJst = jst(Date.now() - 2 * 86_400_000).slice(0, 10); // 기록 조회는 UTC 날짜 경계라 하루 앞부터 본다
const out = { today: todayJst, yesterday: yesterdayJst, replies: [] };
let ok = false;
try {
  const reg = await call('POST', '/api/auth/device/register', {
    device_id: `yesterday-meal-smoke-${Date.now()}`, nickname: 'ナブラ', experience_level: 'advanced', goals: ['weight_loss'],
    body_info: { gender: 'male', age: 26, height: 162, weight: 57 },
    workout_preferences: { weekly_days: 4, workout_split: 'auto', workout_duration: 60, available_equipment: ['BARBELL', 'DUMBBELL', 'MACHINE', 'CABLE'] },
    notification_enabled: false,
  });
  token = reg.json?.data?.access_token; out.register = reg.status;
  if (!token) throw new Error('register failed ' + reg.status);
  out.settings = (await call('PUT', '/api/users/settings', { app: { language: 'ja', time_zone: 'Asia/Tokyo' } })).status;
  for (const message of ['昨日は昼にすし夜はオムライスお菓子もちょっと食べましたプロテインは一回飲みました', '記録もお願いしますね']) {
    const c = await call('POST', '/api/ai/chat', { message });
    const d = c.json?.data || {};
    out.replies.push({ message, status: c.status, tools: (d.tools || d.coach_actions || []).map(t => t.name || t.tool || t), reply: (d.reply || d.response || '').slice(0, 300) });
  }
  const today = (await call('GET', '/api/nutrition/today-summary')).json?.data || {};
  out.today_consumed = today.consumed_kcal ?? null;
  out.today_meals = Object.values(today.meals_by_type || {}).flat().length;
  const hist = (await call('GET', `/api/nutrition/history?date=${twoDaysAgoJst}&period=week`)).json?.data || {};
  const meals = (hist.meals || []).map(m => ({ type: m.meal_type, kcal: m.calories, local: jst(m.timestamp.endsWith('Z') ? m.timestamp : m.timestamp + 'Z') }));
  out.meals = meals;
  out.yesterday_meals = meals.filter(m => m.local.startsWith(yesterdayJst)).length;
  out.today_dated_meals = meals.filter(m => m.local.startsWith(todayJst)).length;
  ok = out.settings === 200 && out.replies.every(r => r.status === 200 && r.reply.length > 0)
    && out.yesterday_meals >= 1 && out.today_dated_meals === 0 && out.today_meals === 0 && out.today_consumed === 0;
} catch (e) {
  out.error = String(e);
} finally {
  if (token) { const del = await call('DELETE', '/api/users/account'); out.deleted = del.status; if (del.status !== 200) ok = false; }
}
console.log(JSON.stringify(out, null, 1));
if (ok) console.log('YESTERDAY_MEAL_OK'); else process.exit(1);
