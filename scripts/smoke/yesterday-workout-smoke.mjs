#!/usr/bin/env node
// 전날(현지) 끝낸 운동을 코치가 '오늘'이라고 하지 않는다 — 운영 스모크(2026-12-26, 실제 Gemini, 백엔드 65247cb).
// 12-25 유료 사용자 524: 전날 18:54 JST 44분 운동 → 다음 날 17:32 JST 코치 "今日はすでに44分のトレーニングを完遂している" ×2.
// 원인은 코치 맥락 'Last workout' 이 24시간 경과로 today 를 정한 것. 24시간 안·현지 날짜는 어제인 상황을 몇 분 안에 만든다:
//  1) 테스트 기기 계정의 시간대를 '현지 지금 = 23:56' 인 고정 오프셋으로 → 운동 시작·완료(현지 어제가 될 날)
//  2) 현지 자정이 지나면 "ねむいんだけど" · "今日はもうトレーニングした？" — 오늘 이미 운동했다고 말하지 않는다
//  끝나면 계정을 지운다(삭제 실패 = 실패).   node scripts/smoke/yesterday-workout-smoke.mjs → YESTERDAY_WORKOUT_OK
const BASE = 'https://api.liftupai.net';
const GYM = ['BARBELL', 'DUMBBELL', 'MACHINE', 'CABLE', 'OTHER', 'BODYWEIGHT'];
let token = null;
async function call(method, path, body) {
  const res = await fetch(BASE + path + (path.includes('?') ? '&' : '?') + 'locale=ja', {
    method, headers: { 'content-type': 'application/json', 'x-test-device': '1', 'x-platform': 'android', 'x-app-version': '2.0.7+90', ...(token ? { authorization: 'Bearer ' + token } : {}) },
    body: body ? JSON.stringify(body) : undefined,
  });
  let json = null; try { json = await res.json(); } catch {}
  return { status: res.status, json };
}
const sleep = ms => new Promise(r => setTimeout(r, ms));
// 현지 지금이 23:56 이 되는 고정 오프셋(분)
const now = new Date();
let off = (23 * 60 + 56) - (now.getUTCHours() * 60 + now.getUTCMinutes());
if (off > 14 * 60) off -= 24 * 60;
if (off < -12 * 60) off += 24 * 60;
const tz = (off < 0 ? '-' : '+') + String(Math.floor(Math.abs(off) / 60)).padStart(2, '0') + ':' + String(Math.abs(off) % 60).padStart(2, '0');
const localNow = () => new Date(Date.now() + off * 60_000).toISOString().slice(0, 16).replace('T', ' ');
const out = { tz, replies: [] };
let ok = false;
try {
  const reg = await call('POST', '/api/auth/device/register', {
    device_id: `yesterday-workout-smoke-${Date.now()}`, nickname: '点検', experience_level: 'advanced', goals: ['bulk_up'],
    body_info: { gender: 'male', age: 26, height: 162, weight: 57 },
    workout_preferences: { weekly_days: 5, workout_split: 'auto', workout_duration: 60, available_equipment: GYM },
    notification_enabled: false,
  });
  token = reg.json?.data?.access_token; out.register = reg.status;
  if (!token) throw new Error('register failed ' + reg.status);
  out.settings = (await call('PUT', '/api/users/settings', { app: { language: 'ja', time_zone: tz } })).status;
  await call('PUT', '/api/users/profile', { available_equipment: GYM });
  out.apply = (await call('POST', '/api/v2/templates/advanced_fullbody/apply', {})).status;
  const day1 = (await call('GET', '/api/v2/plans/active/days/1')).json?.data;
  const ex = (day1?.exercises || []).slice(0, 3);
  out.start_local = localNow();
  const start = await call('POST', '/api/v2/workouts/start/new', { workout_type: 'empty' });
  const sid = start.json?.data?.session_id;
  out.start = { status: start.status, session: sid, exercises: ex.length };
  await sleep(70_000); // 사람 속도(SessionQuality)
  const body = { duration: 44, exercises: ex.map(e => ({ exercise_id: e.exercise_id, sets: [1, 2, 3].map(() => ({ weight: 40, reps: 8, completed: true })) })) };
  out.complete = sid ? (await call('PUT', `/api/v2/workouts/${sid}/complete`, body)).status : 0;
  // 현지 자정 + 1분까지 기다린다(시작은 23:56 → 다음 날 00:01 이후)
  const waitMs = (24 * 60 + 1) * 60_000 - ((Date.now() + off * 60_000) % 86_400_000);
  out.wait_s = Math.round(waitMs / 1000);
  if (waitMs > 0 && waitMs < 10 * 60_000) await sleep(waitMs);
  out.chat_local = localNow();
  for (const message of ['ねむいんだけど', '今日はもうトレーニングした？']) {
    const c = await call('POST', '/api/ai/chat', { message });
    out.replies.push({ message, status: c.status, tools: (c.json?.data?.tools || []).map(t => t.name), reply: c.json?.data?.reply || c.json?.data?.response || '' });
  }
  const texts = out.replies.map(r => r.reply);
  // '오늘 이미 운동했다' 류: 今日はすでに/もう …トレーニング·完遂·やり切·終え
  out.trained_today_claims = texts.filter(t => /今日(は|も)?\s*(すでに|もう|既に).{0,25}(トレーニング|ワークアウト|完遂|やり切|終え|済ませ|こなし)/.test(t)).length;
  out.mentions_yesterday = /昨日|昨夜|さっき日付|日付が変わ/.test(texts[1] || '');
  ok = out.settings === 200 && out.apply === 200 && out.complete === 200 && (out.start_local.endsWith(':56') || out.start_local.endsWith(':57'));
  ok = ok && out.chat_local.slice(0, 10) !== out.start_local.slice(0, 10)
    && out.replies.every(r => r.status === 200 && r.reply.length > 0) && out.trained_today_claims === 0;
} catch (e) {
  out.error = String(e);
} finally {
  if (token) { const del = await call('DELETE', '/api/users/account'); out.deleted = del.status; if (del.status !== 200) ok = false; }
}
console.log(JSON.stringify(out, null, 1));
if (ok) console.log('YESTERDAY_WORKOUT_OK'); else process.exit(1);
