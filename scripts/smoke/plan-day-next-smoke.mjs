#!/usr/bin/env node
// 2026-12-30 운영 스모크(실제 Gemini) — 유료 사용자 524 의 12-29 대화 두 결함을 테스트 기기 계정으로 따라 한다. 끝나면 계정을 지운다.
//  A) 운동 중 "アブローラー Day 4 に入れてくれ" → add_exercise_to_workout(plan_day=4) changed · 플랜 Day 4 에 아브롤러 · 하던 운동은 그대로
//     (예전: '채팅은 오늘만, 다른 Day 는 플랜 설정에서' → "DAY4になったら追加して" → remember 로 '그때 꼭 넣겠다')
//  B) 운동 중이 아닐 때 "DAY4になったらアブローラー追加してくれ" → 지금 Day 4 에 넣는다(약속·기억 대신)
//  C) 완료 메시지의 '다음 Day' = 홈의 오늘 Day: Day 1·Day 2 를 앱이 Day 완료를 안 알린 채(저장된 current_day 1) 끝내면
//     메시지가 "Day 3"(홈과 같음) — 예전엔 current_day + 1 = "Day 2"
//   node scripts/smoke/plan-day-next-smoke.mjs → PLAN_DAY_NEXT_OK
const BASE = 'https://api.liftupai.net';
const GYM = ['BARBELL', 'DUMBBELL', 'MACHINE', 'CABLE', 'OTHER', 'BODYWEIGHT'];
const WHEEL = /wheel|ローラー|롤아웃|rollout/i;
const sleep = ms => new Promise(r => setTimeout(r, ms));

const ONLY = process.env.ONLY; // 한 시나리오만: ONLY=next-day
async function scenario(name, body) {
  if (ONLY && ONLY !== name) return { name, ok: true, skipped: true };
  let token = null; const out = { name };
  const call = async (method, path, b) => {
    const res = await fetch(BASE + path + (path.includes('?') ? '&' : '?') + 'locale=ja', {
      method, headers: { 'content-type': 'application/json', 'x-test-device': '1', 'x-platform': 'android', 'x-app-version': '2.0.9+92', ...(token ? { authorization: 'Bearer ' + token } : {}) },
      body: b ? JSON.stringify(b) : undefined,
    });
    let json = null; try { json = await res.json(); } catch {}
    return { status: res.status, json };
  };
  const chat = async message => {
    const c = await call('POST', '/api/ai/chat', { message });
    const r = { message, status: c.status, tools: (c.json?.data?.tools || []).map(t => t.name + (t.changed ? ':changed' : t.ok === false ? ':fail' : '')), reply: (c.json?.data?.reply || c.json?.data?.response || '').slice(0, 300) };
    (out.replies ||= []).push(r); return r;
  };
  try {
    const reg = await call('POST', '/api/auth/device/register', {
      device_id: `plan-day-smoke-${Date.now()}-${name}`, nickname: '点検', experience_level: 'advanced', goals: ['muscle_gain'],
      body_info: { gender: 'male', age: 26, height: 162, weight: 57 },
      workout_preferences: { weekly_days: 5, workout_split: 'auto', workout_duration: 60, available_equipment: GYM }, notification_enabled: false,
    });
    token = reg.json?.data?.access_token; if (!token) throw new Error('register ' + reg.status);
    await call('PUT', '/api/users/settings', { app: { language: 'ja', time_zone: 'Asia/Tokyo' } });
    await call('PUT', '/api/users/profile', { available_equipment: GYM });
    out.apply = (await call('POST', '/api/v2/templates/advanced_pplul/apply', {})).status;
    out.ok = out.apply === 200 && await body({ call, chat, out });
  } catch (e) { out.error = String(e); out.ok = false; }
  finally { if (token) { out.deleted = (await call('DELETE', '/api/users/account')).status; if (out.deleted !== 200) out.ok = false; } }
  return out;
}
const dayEx = async (call, n) => (await call('GET', `/api/v2/plans/active/days/${n}`)).json?.data?.exercises || [];
const groups = async call => (await call('POST', '/api/v2/workouts/start/continue', { exercises: [] })).json?.data?.exercise_sets || [];
const deflects = text => /プラン設定|設定画面|手動で|プラン編集/.test(text);

const results = [];
results.push(await scenario('running', async ({ call, chat, out }) => {
  const first = (await dayEx(call, 1)).slice(0, 2);
  const s = await call('POST', '/api/v2/workouts/start/new', { workout_type: 'CUSTOM', exercises: first.map((e, i) => ({ exercise_id: e.exercise_id, order_index: i, sets: 3, target_reps: 8 })) });
  out.session = s.json?.data?.session_id;
  await chat('アブローラーってやらないんだ');
  const r = await chat('Day 4 にアブローラーを入れてくれ');
  const d4 = await dayEx(call, 4); out.day4 = d4.map(e => e.exercise_name);
  const g = await groups(call); out.groups = g.map(x => x.exercise_name);
  return !!out.session && r.tools.includes('add_exercise_to_workout:changed') && d4.some(e => WHEEL.test(e.exercise_name)) && g.length === 2 && !deflects(r.reply);
}));
results.push(await scenario('later', async ({ call, chat, out }) => {
  const r = await chat('DAY4になったらアブローラー追加してくれ');
  const d4 = await dayEx(call, 4); out.day4 = d4.map(e => e.exercise_name);
  const today = (await call('GET', '/api/v2/plans/active')).json?.data?.current_day; out.current = today;
  return r.tools.includes('add_exercise_to_workout:changed') && d4.some(e => WHEEL.test(e.exercise_name)) && !deflects(r.reply);
}));
results.push(await scenario('next-day', async ({ call, out }) => {
  const done = [];
  for (const n of [1, 2]) {
    const ex = (await dayEx(call, n)).slice(0, 2);
    const s = await call('POST', '/api/v2/workouts/start/new', { workout_type: 'CUSTOM', exercises: ex.map((e, i) => ({ exercise_id: e.exercise_id, order_index: i, sets: 3, target_reps: 8 })) });
    const sid = s.json?.data?.session_id; const t0 = Date.now();
    await sleep(70_000); // 사람 속도(세트당 10초 넘게) — 아니면 품질 검사가 반응을 막는다
    // 앱처럼 세트마다 완료 시각(11초 간격) — 같은 시각이면 v3 가 '누르기만 한 세트'로 보고 Day 를 한 근거에서 뺀다
    let k = 0; const at = () => new Date(t0 + 11_000 * ++k).toISOString();
    const c = await call('PUT', `/api/v2/workouts/${sid}/complete`, { duration: 2, exercises: ex.map(e => ({ exercise_id: e.exercise_id, sets: [1, 2, 3].map(() => ({ weight: 20, reps: 8, completed: true, completed_at: at() })) })) });
    done.push({ day: n, session: sid, complete: c.status });
    // 일부러 /plans/active/days/{n}/complete 를 부르지 않는다 — 저장된 current_day 는 1 그대로(524 처럼 '한 Day' ≠ 저장값).
    // 배포 전(12-30): 홈 Day 3 인데 메시지 "次は Day 2"(저장값 + 1)
  }
  out.done = done;
  const plan = (await call('GET', '/api/v2/plans/active')).json?.data; out.shown_current = plan?.current_day; // v3 는 저장값이 아니라 홈의 오늘 Day
  const home = (await call('GET', `/api/v2/plans/active/days/${plan?.current_day ?? 1}`)).json?.data; out.home_day = home?.day_number;
  const msgs = (await call('GET', '/api/chat/history?page=1&limit=10')).json?.data?.messages || [];
  // 가장 최근(id 최대)의 운동 후 메시지 — 끝 줄 '次は Day N …'
  const debrief = msgs.filter(m => /次は Day \d/.test(m.ai_response || '')).sort((a, b) => b.id - a.id)[0]?.ai_response || ''; out.debrief = debrief.slice(-90);
  out.debriefs = msgs.filter(m => /次は Day \d/.test(m.ai_response || '')).length;
  const said = Number((debrief.match(/Day (\d)/g) || []).pop()?.slice(4));
  out.said = said;
  return done.every(d => d.complete === 200) && out.debriefs === 2 && said === out.home_day && said === 3;
}));
console.log(JSON.stringify(results, null, 1));
if (results.every(r => r.ok)) console.log('PLAN_DAY_NEXT_OK'); else process.exit(1);
