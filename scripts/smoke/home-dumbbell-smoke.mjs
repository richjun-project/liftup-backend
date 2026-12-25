#!/usr/bin/env node
// 운영 스모크(2026-12-25): 집에 덤벨이 있는(바벨·머신·케이블 없음) 중급 이상이 덤벨 템플릿을 받는가.
// 전엔 전 조합에서 맨몸 템플릿(덤벨 0~6/15~25)을 받았다 — 406(상급)·561(전문가) 재현 + 맨몸·헬스장 대조군.
// 온보딩 추천 응답(template_code·preview_days)으로 본다. 테스트 기기 표시 임시 계정을 만들고 끝나면 지운다.
// 성공 시 HOME_DUMBBELL_OK.
const BASE = process.env.API ?? 'https://api.liftupai.net';
const H = { 'Content-Type': 'application/json', 'X-Test-Device': '1', 'User-Agent': 'curl/8.7.1' };
const email = `qa-homedb-${Date.now()}@liftupai.net`;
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
const fails = [];
try {
  const homeDb = ['DUMBBELL', 'BODYWEIGHT'];
  const cases = [
    { name: '406-advanced', want: /^home_dumbbell_advanced$/, body: { experience_level: 'advanced', goals: ['athletic_performance', 'endurance', 'general_fitness', 'bulk_up', 'strength', 'weight_loss'], weekly_days: 4, session_duration: 45, equipment: homeDb, locale: 'ko' } },
    { name: '561-expert-back', want: /^home_dumbbell_/, body: { experience_level: 'expert', goals: ['athletic_performance', 'strength', 'weight_loss'], weekly_days: 2, session_duration: 30, equipment: homeDb, injuries: ['lower_back'], locale: 'en' } },
    { name: 'inter-bulk-3d', want: /^home_dumbbell_intermediate$/, body: { experience_level: 'intermediate', goals: ['bulk_up'], weekly_days: 3, session_duration: 45, equipment: homeDb, locale: 'ja' } },
    { name: 'control-bodyweight', want: /^home_bodyweight_/, body: { experience_level: 'intermediate', goals: ['bulk_up'], weekly_days: 3, session_duration: 45, equipment: ['BODYWEIGHT'], locale: 'ko' } },
    { name: 'control-gym', want: /^(?!home_)/, body: { experience_level: 'intermediate', goals: ['bulk_up'], weekly_days: 4, session_duration: 60, equipment: ['BARBELL', 'DUMBBELL', 'MACHINE', 'CABLE'], locale: 'ko' } },
  ];
  for (const c of cases) {
    const r = await j('POST', `/api/v2/templates/recommend?locale=${c.body.locale}`, c.body, token);
    const data = r.d?.data ?? {};
    const days = data.preview_days ?? [];
    console.log(c.name, r.status, data.template_code, `"${data.template_name ?? ''}"`, `${days.length}d`);
    for (const d of days) console.log('  ', `D${d.day_number}`, d.workout_type, d.day_name, '|', (d.exercises ?? []).map((e) => e.exercise_name).join(', '));
    if (r.status !== 200 || !c.want.test(data.template_code ?? '') || days.length === 0) fails.push(`${c.name} ${r.status} ${data.template_code} days=${days.length}`);
  }
} finally {
  const del = await j('DELETE', '/api/users/account', null, token);
  console.log('delete', del.status);
}
console.log(fails.length ? `FAIL ${fails.join(' / ')}` : 'HOME_DUMBBELL_OK');
