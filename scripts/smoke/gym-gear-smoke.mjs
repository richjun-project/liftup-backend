#!/usr/bin/env node
// 운영 스모크(2026-12-29): 헬스장 기구(바벨·머신·케이블)를 고른 사람에게 홈트 템플릿을, 감량을 안 고른 사람에게 '다이어트' 템플릿을
// 결과 화면(결제 화면 바로 앞)에서 추천하지 않는다. 전엔 머신·케이블만 고른 헬스장 초보·벌크업이 '맨몸 홈트 전신',
// 바벨+덤벨이면 '홈트 덤벨 전신', 30분·벌크업이면 '초급자 다이어트 전신'을 받았다(실사용 212·303·592).
// 앱이 보내는 온보딩 추천 본문 그대로 부른다. 테스트 기기 표시 임시 계정을 만들고 끝나면 지운다. 성공 시 GYM_GEAR_OK.
const BASE = process.env.API ?? 'https://api.liftupai.net';
const H = { 'Content-Type': 'application/json', 'X-Test-Device': '1', 'User-Agent': 'curl/8.7.1' };
const email = `qa-gymgear-${Date.now()}@liftupai.net`;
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
// 앱 OnboardingChatData.toAIPlanRequest 와 같은 키
const body = (o) => ({ experience_level: 'beginner', goals: ['bulk_up'], gender: 'male', age: 25, weekly_days: 3, session_duration: 60,
  equipment: ['MACHINE', 'CABLE'], injuries: [], focus_areas: [], training_style: 'hypertrophy', pt_style: 'GAME_MASTER', workout_split: null, height: 175, weight: 70, ...o });
const notHome = /^(?!home_)/;
const gymMuscle = /^(?!home_|glute_leg_|beginner_fat_burn$|diet_circuit$)/;
const fails = [];
try {
  const cases = [
    { name: 'machine-cable-beginner-bulk-3d', want: gymMuscle, b: body({}), show: true },
    { name: 'machine-beginner-bulk-3d', want: gymMuscle, b: body({ equipment: ['MACHINE'] }) },
    { name: 'barbell-db-beginner-bulk-3d', want: /^beginner_fullbody$/, b: body({ equipment: ['BARBELL', 'DUMBBELL'] }) },
    { name: '303-bw-db-machine-bulk-3d', want: notHome, b: body({ equipment: ['BODYWEIGHT', 'DUMBBELL', 'MACHINE'] }) },
    { name: '212-novice-machine-str-loss-45', want: notHome, b: body({ experience_level: 'novice', equipment: ['MACHINE'], goals: ['strength', 'weight_loss'], session_duration: 45 }) },
    { name: 'gym-beginner-bulk-30m', want: gymMuscle, b: body({ equipment: ['BARBELL', 'DUMBBELL', 'MACHINE', 'CABLE'], session_duration: 30 }) },
    { name: 'gym-beginner-loss-30m (keep)', want: /^(beginner_fat_burn|diet_circuit)$/, b: body({ equipment: ['BARBELL', 'DUMBBELL', 'MACHINE', 'CABLE'], session_duration: 30, goals: ['weight_loss'] }) },
    { name: 'homedb-beginner-bulk (keep)', want: /^home_dumbbell_beginner$/, b: body({ equipment: ['DUMBBELL', 'BODYWEIGHT'], session_duration: 45 }) },
    { name: 'bodyweight-beginner-bulk (keep)', want: /^home_bodyweight_/, b: body({ equipment: ['BODYWEIGHT'], session_duration: 45 }) },
  ];
  for (const c of cases) {
    const r = await j('POST', '/api/v2/templates/recommend?locale=ko', c.b, token);
    const data = r.d?.data ?? {};
    console.log(c.name.padEnd(34), r.status, data.template_code, '|', String(data.reason ?? '').split('.')[0]);
    if (c.show) for (const d of (data.preview_days ?? []).slice(0, 3)) console.log('   day', d.day_number ?? d.dayNumber, (d.exercises ?? []).map(e => e.name ?? e.exercise_name).join(', '));
    if (r.status !== 200 || !c.want.test(data.template_code ?? '')) fails.push(`${c.name} ${r.status} ${data.template_code}`);
  }
} finally {
  const del = await j('DELETE', '/api/users/account', null, token);
  console.log('delete', del.status);
}
console.log(fails.length ? `FAIL ${fails.join(' / ')}` : 'GYM_GEAR_OK');
