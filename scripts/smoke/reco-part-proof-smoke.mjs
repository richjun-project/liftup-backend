#!/usr/bin/env node
// 다른 계열에서 수준을 보여 준 사람의 첫 처방(2026-12-17) 운영 스모크 — 첫 실결제자의 첫날 기록(무게·횟수)을 테스트 기기 계정으로 따라 한다.
//  상급·남·57kg 이 상체 7종목을 하고 나면, 처음 하는 덤벨 숄더프레스 처방이 기록 전(4kg)보다 올라가고 10kg 은 안 넘는다. 하체(레그프레스)는 그대로.
//  끝나면 계정을 지운다(삭제 실패 = 실패).   node scripts/smoke/reco-part-proof-smoke.mjs → RECO_PART_PROOF_SMOKE_OK
const BASE = 'https://api.liftupai.net';
const GYM = ['BARBELL', 'DUMBBELL', 'MACHINE', 'CABLE', 'OTHER', 'BODYWEIGHT'];
const SHOULDER = 823, LEG_PRESS = 1049; // dumbbell-seated-shoulder-press, leg-press-machine-normal-stance
const DAY1 = [[157, [[20, 8], [40, 8], [40, 8]]], [927, [[11, 12], [21, 12]]], [152, [[20, 5], [50, 5], [65, 6], [65, 5]]], [710, [[12, 10], [14, 10]]],
  [450, [[29, 10], [29, 10]]], [640, [[14, 10], [14, 10]]], [452, [[11, 12], [16, 12]]]];
let token = null;
async function call(method, path, body) {
  const res = await fetch(BASE + path + (path.includes('?') ? '&' : '?') + 'locale=ko', {
    method, headers: { 'content-type': 'application/json', 'x-test-device': '1', 'x-platform': 'android', 'x-app-version': '2.0.3+86', ...(token ? { authorization: 'Bearer ' + token } : {}) },
    body: body ? JSON.stringify(body) : undefined,
  });
  let json = null; try { json = await res.json(); } catch {}
  return { status: res.status, json };
}
const out = {}; let ok = false;
const rx = async id => { const r = await call('GET', `/api/v2/reco/exercises/${id}/rx`); const d = r.json?.data || {}; return { status: r.status, load: d.suggested_weight ?? null, reason: d.reason?.code ?? null, easy: d.adjust?.easy_kg ?? null, ask: d.ask_first_set ?? null }; };
try {
  const reg = await call('POST', '/api/auth/device/register', {
    device_id: `part-proof-smoke-${Date.now()}`, nickname: '점검', experience_level: 'advanced', goals: ['muscle_gain'],
    body_info: { gender: 'male', age: 26, height: 162, weight: 57 },
    workout_preferences: { weekly_days: 5, workout_split: 'auto', workout_duration: 60, available_equipment: GYM }, notification_enabled: false,
  });
  token = reg.json?.data?.access_token; if (!token) throw new Error('register failed ' + reg.status);
  await call('PUT', '/api/users/settings', { app: { language: 'ko', time_zone: 'Asia/Seoul' } });
  out.before = { shoulder: await rx(SHOULDER), leg_press: await rx(LEG_PRESS) };
  const start = await call('POST', '/api/v2/workouts/start/new', { workout_type: 'empty' });
  const sid = start.json?.data?.session_id;
  // 엔진은 10초 안에 몰아 누른 세트를 기록으로 치지 않는다(Evidence.FAKE_TAP_WINDOW_SEC) — 세트 사이 13초를 실제로 보낸다.
  const t0 = Date.now(), GAP = 13_000; let n = 0;
  const at = () => new Date(t0 + (++n) * GAP).toISOString();
  const exercises = DAY1.map(([id, sets]) => ({ exercise_id: id, sets: sets.map(([weight, reps]) => ({ weight, reps, completed: true, completed_at: at() })) }));
  await new Promise(r => setTimeout(r, (n + 1) * GAP));
  out.complete = (await call('PUT', `/api/v2/workouts/${sid}/complete`, { duration: 45, exercises })).status;
  out.after = { shoulder: await rx(SHOULDER), leg_press: await rx(LEG_PRESS) };
  const a = out.before.shoulder.load, b = out.after.shoulder.load;
  ok = out.complete === 200 && a > 0 && b > a && b <= 10 && out.before.leg_press.load === out.after.leg_press.load;
} catch (e) { out.error = String(e); } finally {
  if (token) { const del = await call('DELETE', '/api/users/account'); out.deleted = del.status; if (del.status !== 200) ok = false; }
}
console.log(JSON.stringify(out, null, 1));
if (ok) console.log('RECO_PART_PROOF_SMOKE_OK'); else process.exit(1);
