#!/usr/bin/env node
// 온보딩 부상 답이 지워지지 않는가 — 운영 스모크(2026-12-10). 테스트 기기 이메일 계정(x-test-device: 1)을 만들고 끝나면 지운다.
// 근거: 앱(2026-03~1.1.65)은 온보딩 저장 1초 뒤 프로필 PUT 에 injuries=[] 를 보내 방금 저장한 부상을 지웠다
// (12-09 실가입 491 'applied template … injuries=[]', 90일 부상 고른 실사용자 10명 중 9명).
//  1) 이메일 가입 → 앱과 같은 온보딩 저장(injuries knee·shoulder) → 앱과 같은 프로필 PUT(injuries [])
//  2) GET /api/users/profile 의 injuries 가 knee·shoulder 그대로
//  3) 템플릿 적용 → 활성 플랜 응답 200(부상 필터가 걸린 채로 만들어지는지는 서버 로그 'applied template … injuries=[…]')
//  4) 계정 삭제 200
//   node scripts/smoke/onboarding-injury-keep-smoke.mjs → ONBOARDING_INJURY_KEEP_OK
const BASE = 'https://api.liftupai.net';
let token = null;
async function call(method, path, body) {
  const res = await fetch(BASE + path + (path.includes('?') ? '&' : '?') + 'locale=en', {
    method, headers: { 'content-type': 'application/json', 'x-test-device': '1', 'x-platform': 'android', 'x-app-version': '1.1.65+82', ...(token ? { authorization: 'Bearer ' + token } : {}) },
    body: body ? JSON.stringify(body) : undefined,
  });
  let json = null; try { json = await res.json(); } catch {}
  return { status: res.status, json };
}
const out = {};
let ok = false;
try {
  const email = `injury-smoke-${Date.now()}@example.com`;
  const reg = await call('POST', '/api/auth/register', { email, password: `Smoke-${Date.now()}!`, nickname: '' });
  token = reg.json?.data?.access_token ?? reg.json?.data?.accessToken; out.register = reg.status;
  if (!token) throw new Error('register failed ' + reg.status + ' ' + JSON.stringify(reg.json).slice(0, 200));

  const onb = await call('POST', '/api/users/onboarding', {
    nickname: 'check', experience_level: 'beginner', goals: ['muscle_gain'],
    body_info: { gender: 'male', age: 15, height: 170, weight: 60 }, pt_style: 'BURNOUT', notification_enabled: false,
    weekly_workout_days: 2, workout_split: 'auto', available_equipment: ['BODYWEIGHT'], preferred_workout_time: 'evening',
    workout_duration: 30, injuries: ['knee', 'shoulder'],
  });
  out.onboarding = onb.status;
  const put = await call('PUT', '/api/users/profile', {
    nickname: 'check', height: 170.0, weight: 60.0, age: 15, gender: 'male', goals: ['muscle_gain'],
    weekly_workout_days: 2, workout_split: 'full_body', preferred_workout_time: 'evening', workout_duration: 30,
    available_equipment: ['BODYWEIGHT'], injuries: [],
  });
  out.profile_put = put.status;
  const prof = await call('GET', '/api/users/profile');
  out.injuries = prof.json?.data?.injuries;
  const apply = await call('POST', '/api/v2/templates/home_bodyweight_beginner/apply', {});
  out.apply = apply.status;

  const inj = new Set(out.injuries ?? []);
  ok = onb.status === 200 && put.status === 200 && inj.has('knee') && inj.has('shoulder') && apply.status === 200;
} catch (e) {
  out.error = String(e);
} finally {
  if (token) { const del = await call('DELETE', '/api/users/account'); out.deleted = del.status; if (del.status !== 200) ok = false; }
}
console.log(JSON.stringify(out));
if (ok) console.log('ONBOARDING_INJURY_KEEP_OK'); else process.exit(1);
