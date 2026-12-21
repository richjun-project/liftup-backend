#!/usr/bin/env node
// 운영 스모크(2026-12-21): 부상자의 '하체' 날 빈자리를 그날 부위(하체·코어)로 먼저 채우는가.
// 전엔 다른 부위까지 한 라운드로빈에 섞여 무릎 부상 헬스장 초보의 하체 날이 랫풀다운으로 시작하고 덤벨 벤치가 들어갔다.
// 온보딩 추천 응답의 preview_days(결과 화면 = 실제 적용될 플랜)로 본다. 테스트 기기 표시 임시 계정을 만들고 끝나면 지운다.
// 성공 시 RECO_LOWER_DAY_OK.
const BASE = process.env.API ?? 'https://api.liftupai.net';
const H = { 'Content-Type': 'application/json', 'X-Test-Device': '1', 'User-Agent': 'curl/8.7.1' };
const email = `qa-lower-${Date.now()}@liftupai.net`;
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
const UPPER = new Set(['CHEST', 'BACK', 'SHOULDERS', 'ARMS']);
const LOWER = new Set(['LOWER', 'LEGS']);
const fails = [];
let lowerDays = 0;
try {
  const cases = [
    { name: 'knee-gym-beginner', body: { experience_level: 'beginner', goals: ['muscle_gain'], weekly_days: 4, session_duration: 60, equipment: ['BARBELL', 'DUMBBELL', 'MACHINE', 'CABLE'], injuries: ['knee'], locale: 'ko' } },
    { name: 'knee-back-gym-inter', body: { experience_level: 'intermediate', goals: ['muscle_gain'], weekly_days: 4, session_duration: 60, equipment: ['BARBELL', 'DUMBBELL', 'MACHINE', 'CABLE'], injuries: ['knee', 'lower_back'], locale: 'ja' } },
    { name: 'knee-homeDB-inter', body: { experience_level: 'intermediate', goals: ['muscle_gain'], weekly_days: 4, session_duration: 45, equipment: ['DUMBBELL'], injuries: ['knee'], locale: 'en' } },
  ];
  for (const c of cases) {
    const r = await j('POST', `/api/v2/templates/recommend?locale=${c.body.locale}`, c.body, token);
    const data = r.d?.data ?? {};
    const days = data.preview_days ?? [];
    console.log(c.name, r.status, data.template_code, `${days.length}d`);
    if (r.status !== 200 || days.length === 0) { fails.push(`${c.name} ${r.status} days=${days.length}`); continue; }
    for (const d of days) {
      const ex = d.exercises ?? [];
      console.log('  ', `D${d.day_number}`, d.workout_type, d.day_name, '|', ex.map((e) => `${e.exercise_name}[${(e.category ?? '-').slice(0, 4)}]`).join(', '));
      if (!LOWER.has(d.workout_type)) continue;
      lowerDays++;
      // 데드리프트류는 등 분류지만 하체 날의 본래 종목이다
      const upper = ex.filter((e) => UPPER.has(e.category) && !/dead|데드|デッド/i.test(e.exercise_name ?? ''));
      if (upper.length) fails.push(`${c.name} D${d.day_number} 하체 날에 상체: ${upper.map((e) => e.exercise_name).join(', ')}`);
      const first = ex[0];
      if (first && UPPER.has(first.category) && !/dead|데드|デッド/i.test(first.exercise_name ?? '')) fails.push(`${c.name} D${d.day_number} 첫 종목 ${first.exercise_name}`);
    }
  }
} finally {
  const del = await j('DELETE', '/api/users/account', null, token);
  console.log('delete', del.status);
}
if (lowerDays === 0) fails.push('하체 날 표본 0 — 케이스를 다시 고를 것');
console.log(fails.length ? `FAIL ${fails.join(' / ')}` : 'RECO_LOWER_DAY_OK');
process.exit(fails.length ? 1 : 0);
