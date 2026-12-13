#!/usr/bin/env node
// 운영 스모크(2026-12-13): 온보딩 끝 추천 이유 — 한국어 병기 조사('을(를)')가 안 남고, 부상 문장이 이름 바로 뒤.
// 테스트 기기 표시(X-Test-Device) 임시 계정을 만들고 끝나면 지운다. 성공 시 RECO_REASON_JOSA_OK.
const BASE = process.env.API ?? 'https://api.liftupai.net';
const H = { 'Content-Type': 'application/json', 'X-Test-Device': '1', 'User-Agent': 'curl/8.7.1' };
const email = `qa-josa-${Date.now()}@liftupai.net`;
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
  const base = { experience_level: 'beginner', goals: ['muscle_gain'], weekly_days: 2, session_duration: 30,
    equipment: ['barbell', 'dumbbell', 'machine', 'cable', 'bodyweight'] };
  for (const [locale, injuries] of [['ko', ['shoulder']], ['ko', []], ['ja', ['shoulder']], ['en', ['shoulder']]]) {
    const r = await j('POST', '/api/v2/templates/recommend', { ...base, injuries, locale }, token);
    const reason = r.d?.data?.reason ?? '';
    console.log(locale, JSON.stringify(injuries), r.status, r.d?.data?.template_code, '|', reason);
    if (r.status !== 200 || !reason) fails.push(`${locale} ${r.status}`);
    if (/\((를|을|가|이|는|은|와|과|으)\)/.test(reason)) fails.push(`${locale}: 병기 조사 남음`);
    if (locale === 'ko' && injuries.length && !reason.split('. ')[1]?.includes('어깨')) fails.push('ko: 부상 문장이 두 번째가 아님');
    if (locale === 'ja' && injuries.length && !reason.split('。')[1]?.includes('肩')) fails.push('ja: 부상 문장이 두 번째가 아님');
  }
} finally {
  const del = await j('DELETE', '/api/users/account', null, token);
  console.log('delete', del.status);
}
console.log(fails.length ? `FAIL ${fails.join(' / ')}` : 'RECO_REASON_JOSA_OK');
process.exit(fails.length ? 1 : 0);
