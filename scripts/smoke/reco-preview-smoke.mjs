#!/usr/bin/env node
// 운영 스모크(2026-12-19): 온보딩 추천 응답의 preview_days — 결과 화면(결제 화면 바로 앞)이 원본 템플릿 대신 보여 줄,
// 이 사람에게 실제로 적용한 Day 목록. 567(초보·주 2일·집 장비·어깨 부상 추정)과 헬스장 사용자 두 경우를 본다.
// 12-20: Day 이름이 부르는 종목이 그 날에 없으면 실패(서버 PlanDayNames 가 종목 부분을 뗀다).
// 테스트 기기 표시(X-Test-Device) 임시 계정을 만들고 끝나면 지운다. 성공 시 RECO_PREVIEW_OK.
const BASE = process.env.API ?? 'https://api.liftupai.net';
const H = { 'Content-Type': 'application/json', 'X-Test-Device': '1', 'User-Agent': 'curl/8.7.1' };
const email = `qa-preview-${Date.now()}@liftupai.net`;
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
const GYM = new Set(['BARBELL', 'MACHINE', 'CABLE', 'DUMBBELL']);
const NAMED = {
  ko: ['스쿼트', '벤치', '풀다운', '데드', '로우', '런지', '레그프레스', '힙쓰러스트', '인클라인'],
  ja: ['スクワット', 'ベンチ', 'プルダウン', 'デッドリフト', 'ロウ', 'ランジ', 'レッグプレス', 'ヒップスラスト', 'インクライン'],
};
try {
  const cases = [
    { name: '567-like', body: { experience_level: 'beginner', goals: ['general_fitness'], weekly_days: 2, session_duration: 45, equipment: ['BODYWEIGHT'], injuries: ['shoulder', 'knee'], locale: 'ko' }, homeOnly: true },
    { name: 'gym', body: { experience_level: 'beginner', goals: ['muscle_gain'], weekly_days: 3, session_duration: 60, equipment: ['BARBELL', 'DUMBBELL', 'MACHINE', 'CABLE'], injuries: [], locale: 'ja' } },
  ];
  for (const c of cases) {
    const r = await j('POST', `/api/v2/templates/recommend?locale=${c.body.locale}`, c.body, token);
    const data = r.d?.data ?? {};
    const days = data.preview_days ?? [];
    const detail = await j('GET', `/api/v2/templates/${data.template_code}?locale=${c.body.locale}`, null, token);
    const rawDays = detail.d?.data?.days ?? [];
    console.log(c.name, r.status, data.template_code, `preview ${days.length}d / raw ${rawDays.length}d`);
    for (const d of days) console.log('  ', `D${d.day_number}`, d.day_name, `${d.estimated_duration_minutes}분`, '|', (d.exercises ?? []).map((e) => `${e.exercise_name}(${e.equipment ?? '-'})`).join(', '));
    if (r.status !== 200) fails.push(`${c.name} ${r.status}`);
    if (days.length === 0 || days.length !== rawDays.length) fails.push(`${c.name}: preview ${days.length} vs raw ${rawDays.length}`);
    for (const d of days) {
      if (!d.day_name || !(d.exercises?.length > 0) || !(d.estimated_duration_minutes > 0)) fails.push(`${c.name} D${d.day_number}: 빈 값`);
      if (c.homeOnly) for (const e of d.exercises ?? []) if (GYM.has(e.equipment)) fails.push(`${c.name}: ${e.exercise_name}(${e.equipment})`);
    }
    // 12-20: Day 이름이 부르는 종목이 그 날에 실제로 있어야 한다(없으면 서버가 종목 부분을 뗀다 — PlanDayNames)
    for (const d of days) {
      // 일본어 종목 이름은 'シーテッドロー'처럼 장음 표기가 섞인다 — 'ロウ'로 맞춰 비교
      const names = (d.exercises ?? []).map((e) => e.exercise_name ?? '').join(' ').replace(/ロー/g, 'ロウ');
      for (const w of NAMED[c.body.locale] ?? []) if ((d.day_name ?? '').includes(w) && !names.includes(w)) fails.push(`${c.name} D${d.day_number} '${d.day_name}' 에 '${w}' 없음`);
    }
    if (c.body.locale === 'ko' && !days.some((d) => /[가-힣]/.test(d.exercises?.[0]?.exercise_name ?? ''))) fails.push(`${c.name}: 한국어 종목 이름 없음`);
  }
} finally {
  const del = await j('DELETE', '/api/users/account', null, token);
  console.log('delete', del.status);
}
console.log(fails.length ? `FAIL ${fails.join(' / ')}` : 'RECO_PREVIEW_OK');
process.exit(fails.length ? 1 : 0);
