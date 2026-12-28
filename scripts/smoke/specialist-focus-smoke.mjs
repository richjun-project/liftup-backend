#!/usr/bin/env node
// 운영 스모크(2026-12-28): 하체·둔근 전용 템플릿은 하체·둔근을 고른 사람에게만.
// 전엔 헬스장 초보·주 3일·벌크업(집중 부위 없음)이 결과 화면에서 "하체·둔근 집중을 추천해요"를 받았고,
// '힙업'만 고른 헬스장 이용자는 집(홈)판을 받았다. 앱이 보내는 온보딩 추천 본문 그대로 부른다.
// 테스트 기기 표시 임시 계정을 만들고 끝나면 지운다. 성공 시 SPECIALIST_FOCUS_OK.
const BASE = process.env.API ?? 'https://api.liftupai.net';
const H = { 'Content-Type': 'application/json', 'X-Test-Device': '1', 'User-Agent': 'curl/8.7.1' };
const email = `qa-specialist-${Date.now()}@liftupai.net`;
const password = `Qa${Math.random().toString(36).slice(2, 10)}!`;
const j = async (method, path, body, token) => {
  const r = await fetch(BASE + path, { method, headers: { ...H, ...(token ? { Authorization: `Bearer ${token}` } : {}) }, body: body ? JSON.stringify(body) : undefined });
  const t = await r.text();
  let d; try { d = JSON.parse(t); } catch { d = t; }
  return { status: r.status, d };
};
const reg = await j('POST', '/api/auth/register', { email, password });
const token = reg.d?.data?.access_token;
if (!token) { console.log('register failed', reg.status); process.exit(1); }
const gym = ['BARBELL', 'DUMBBELL', 'MACHINE', 'CABLE'];
// 앱 OnboardingChatData.toAIPlanRequest 와 같은 키
const body = (o) => ({ experience_level: 'beginner', goals: ['bulk_up'], gender: 'male', age: 25, weekly_days: 3, session_duration: 60,
  equipment: gym, injuries: [], focus_areas: [], training_style: 'hypertrophy', pt_style: 'GAME_MASTER', workout_split: null, height: 175, weight: 70, ...o });
const fails = [];
try {
  const cases = [
    { name: 'gym-beginner-bulk-3d', want: /^beginner_fullbody$/, b: body({}) },
    { name: 'gym-beginner-bulk-3d-female', want: /^beginner_fullbody$/, b: body({ gender: 'female' }) },
    { name: 'gym-beginner-lean-3d', want: /^(?!glute_leg_)/, b: body({ goals: ['lean_mass'] }) },
    { name: 'gym-beginner-strength-3d', want: /^(?!glute_leg_)/, b: body({ goals: ['strength'], training_style: 'strength' }) },
    { name: 'homedb-beginner-bulk-3d', want: /^home_dumbbell_beginner$/, b: body({ equipment: ['DUMBBELL', 'BODYWEIGHT'], session_duration: 45 }) },
    { name: 'gym-beginner-glutes-3d', want: /^glute_leg_focus$/, b: body({ goals: ['glutes'], gender: 'female', focus_areas: ['glutes'] }) },
    { name: 'homedb-beginner-glutes-3d', want: /^glute_leg_home$/, b: body({ goals: ['glutes'], gender: 'female', focus_areas: ['glutes'], equipment: ['DUMBBELL', 'BODYWEIGHT'], session_duration: 45 }) },
  ];
  for (const c of cases) {
    const r = await j('POST', '/api/v2/templates/recommend?locale=ko', c.b, token);
    const data = r.d?.data ?? {};
    console.log(c.name.padEnd(30), r.status, data.template_code, '|', String(data.reason ?? '').split('.')[0]);
    if (r.status !== 200 || !c.want.test(data.template_code ?? '')) fails.push(`${c.name} ${r.status} ${data.template_code}`);
  }
} finally {
  const del = await j('DELETE', '/api/users/account', null, token);
  console.log('delete', del.status);
}
console.log(fails.length ? `FAIL ${fails.join(' / ')}` : 'SPECIALIST_FOCUS_OK');
