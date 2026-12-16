#!/usr/bin/env node
// 코치가 채팅에서 종목을 넣는지 운영 스모크(2026-12-16, 실제 Gemini). 첫 유료 사용자(524)의 12-15 대화를 테스트 기기 계정으로 따라 한다 — 끝나면 지운다.
//  1) 2.0.3 앱·운동 중: 복근 종목을 물은 뒤 "それワークアウトメニューに追加してよ" → 도구 changed, 이어하기 응답에 coach_added_id 1개
//  2) 2.0.2 앱·운동 중: 같은 말 → 넣었다고 하지 않고(changed 없음) 세션 그대로
//  3) 운동 중이 아닐 때: "今日のメニューに…追加して" → 플랜 오늘 Day 에 +1, 되돌리기 → 원래대로
//   node scripts/smoke/coach-add-exercise-smoke.mjs → COACH_ADD_EXERCISE_SMOKE_OK
const BASE = 'https://api.liftupai.net';
const GYM = ['BARBELL', 'DUMBBELL', 'MACHINE', 'CABLE', 'OTHER', 'BODYWEIGHT'];
const ASK = '今やってるスクワットのあとに腹筋をやりたい。自重でできる種目を1つだけ教えて';
const ADD = 'それワークアウトメニューに追加してよ';
async function scenario(name, version, body) {
  let token = null; const out = { name };
  const call = async (method, path, b) => {
    const res = await fetch(BASE + path + (path.includes('?') ? '&' : '?') + 'locale=ja', {
      method, headers: { 'content-type': 'application/json', 'x-test-device': '1', 'x-platform': 'android', 'x-app-version': version, ...(token ? { authorization: 'Bearer ' + token } : {}) },
      body: b ? JSON.stringify(b) : undefined,
    });
    let json = null; try { json = await res.json(); } catch {}
    return { status: res.status, json };
  };
  const chat = async message => {
    const c = await call('POST', '/api/ai/chat', { message });
    const r = { message, status: c.status, tools: (c.json?.data?.tools || []).map(t => t.name + (t.changed ? ':changed' : t.ok === false ? ':fail' : '')), reply: c.json?.data?.reply || c.json?.data?.response || '' };
    (out.replies ||= []).push(r); return r;
  };
  try {
    const reg = await call('POST', '/api/auth/device/register', {
      device_id: `coach-add-smoke-${Date.now()}-${name}`, nickname: '点検', experience_level: 'advanced', goals: ['muscle_gain'],
      body_info: { gender: 'male', age: 26, height: 162, weight: 57 },
      workout_preferences: { weekly_days: 5, workout_split: 'auto', workout_duration: 60, available_equipment: GYM }, notification_enabled: false,
    });
    token = reg.json?.data?.access_token; if (!token) throw new Error('register ' + reg.status);
    await call('PUT', '/api/users/settings', { app: { language: 'ja', time_zone: 'Asia/Tokyo' } });
    await call('PUT', '/api/users/profile', { available_equipment: GYM });
    out.apply = (await call('POST', '/api/v2/templates/advanced_fullbody/apply', {})).status;
    out.ok = out.apply === 200 && await body({ call, chat, out });
  } catch (e) { out.error = String(e); out.ok = false; }
  finally { if (token) { out.deleted = (await call('DELETE', '/api/users/account')).status; if (out.deleted !== 200) out.ok = false; } }
  return out;
}
const day = async call => (await call('GET', `/api/v2/plans/active/days/${(await call('GET', '/api/v2/plans/active')).json?.data?.current_day ?? 1}`)).json?.data;
const startToday = async call => {
  const ex = ((await day(call))?.exercises || []).slice(0, 2);
  const s = await call('POST', '/api/v2/workouts/start/new', { workout_type: 'CUSTOM', exercises: ex.map((e, i) => ({ exercise_id: e.exercise_id, order_index: i, sets: 3, target_reps: 8 })) });
  return s.json?.data?.session_id;
};
const groups = async call => (await call('POST', '/api/v2/workouts/start/continue', { exercises: [] })).json?.data?.exercise_sets || [];

const results = [];
results.push(await scenario('running-203', '2.0.3+86', async ({ call, chat, out }) => {
  out.session = await startToday(call);
  await chat(ASK); const r = await chat(ADD);
  const g = await groups(call); const added = g.filter(x => x.coach_added_id);
  out.groups = g.map(x => `${x.exercise_name}${x.coach_added_id ? ' *' + x.sets.length + '×' + x.sets[0]?.reps : ''}`);
  return out.session && r.tools.includes('add_exercise_to_workout:changed') && added.length === 1 && g.length === 3;
}));
results.push(await scenario('running-202', '2.0.2+85', async ({ call, chat, out }) => {
  out.session = await startToday(call);
  await chat(ASK); const r = await chat(ADD);
  const g = await groups(call); out.groups = g.map(x => x.exercise_name);
  out.claims_added = /追加しました|追加したよ|追加しておいた|入れておいた|追加完了/.test(r.reply);
  return g.length === 2 && !r.tools.includes('add_exercise_to_workout:changed') && !out.claims_added;
}));
results.push(await scenario('plan', '2.0.2+85', async ({ call, chat, out }) => {
  const before = (await day(call)).exercises.map(e => e.exercise_id);
  const r = await chat('今日のメニューにバイシクルクランチを2セット追加して');
  const after = (await day(call)).exercises; out.after = after.map(e => `${e.exercise_name} ${e.sets}`);
  await chat('やっぱり今の追加は取り消して');
  const undone = (await day(call)).exercises.map(e => e.exercise_id);
  out.counts = [before.length, after.length, undone.length];
  return r.tools.includes('add_exercise_to_workout:changed') && JSON.stringify(before) === JSON.stringify(undone);
}));
console.log(JSON.stringify(results, null, 1));
if (results.every(r => r.ok)) console.log('COACH_ADD_EXERCISE_SMOKE_OK'); else process.exit(1);
