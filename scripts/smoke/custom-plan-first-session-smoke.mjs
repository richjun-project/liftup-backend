#!/usr/bin/env node
// 직접 만든 플랜은 첫 세션 규칙(4종목·30분) 밖 — 운영 스모크(2026-12-06). 테스트 기기 계정(x-test-device: 1)을 만들고 끝나면 지운다(삭제 실패 = 실패).
// 근거: 12-05 378(KR·iOS)이 12분 들여 5종목 '나의 커스텀 플랜'을 만들었는데 미리보기는 4종목만 보였다.
//  1) 초보·완료 0회 + 직접 만든 5종목 플랜 → 하루 상세·대시보드 모두 5종목
//  2) 대조군: 같은 계정에 템플릿 적용 → 하루 상세가 4종목(첫 세션 규칙은 템플릿엔 그대로)
//   node scripts/smoke/custom-plan-first-session-smoke.mjs → CUSTOM_PLAN_FIRST_SESSION_OK
const BASE = 'https://api.liftupai.net';
// 378 이 실제로 고른 종목들(운영 카탈로그 id)
const EXERCISES = [364, 1348, 1075, 417, 1358];
let token = null;
async function call(method, path, body) {
  const res = await fetch(BASE + path + (path.includes('?') ? '&' : '?') + 'locale=ko', {
    method, headers: { 'content-type': 'application/json', 'x-test-device': '1', 'x-platform': 'ios', 'x-app-version': '1.1.63+80', ...(token ? { authorization: 'Bearer ' + token } : {}) },
    body: body ? JSON.stringify(body) : undefined,
  });
  let json = null; try { json = await res.json(); } catch {}
  return { status: res.status, json };
}
const dayCount = async () => ((await call('GET', '/api/v2/plans/active/days/1')).json?.data?.exercises || []).length;
async function dashboardCount() {
  const d = (await call('GET', '/api/v2/plans/active')).json?.data;
  return d?.days?.[0]?.exercise_count ?? null;
}

const out = {};
let ok = false;
try {
  const reg = await call('POST', '/api/auth/device/register', {
    device_id: `custom-first-smoke-${Date.now()}`, nickname: '점검', experience_level: 'beginner', goals: ['general_fitness'],
    body_info: { gender: 'male', height: 175, weight: 70 },
    workout_preferences: { weekly_days: 3, workout_split: 'full_body', workout_duration: 60, available_equipment: ['BARBELL', 'DUMBBELL', 'MACHINE', 'CABLE', 'BODYWEIGHT', 'OTHER'] },
    notification_enabled: false,
  });
  token = reg.json?.data?.access_token; out.register = reg.status;
  if (!token) throw new Error('register failed ' + reg.status);

  // 1) 직접 만든 5종목 플랜(앱 1.1.60 이 보내는 camelCase 그대로)
  const custom = await call('POST', '/api/v2/plans/custom', {
    planName: '나의 커스텀 플랜',
    days: [{ dayName: 'Day 1', workoutType: 'FULL_BODY', exercises: EXERCISES.map(id => ({ exerciseId: id, sets: 3, minReps: 8, maxReps: 12, restSeconds: 90 })) }],
  });
  out.custom = custom.status;
  out.custom_day = await dayCount();
  out.custom_dashboard = await dashboardCount();

  // 2) 대조군: 템플릿 플랜은 첫 세션이면 4종목
  out.template_apply = (await call('POST', '/api/v2/templates/beginner_fullbody/apply', {})).status;
  out.template_day = await dayCount();

  ok = out.custom === 200 && out.custom_day === EXERCISES.length
    && out.custom_dashboard === EXERCISES.length
    && out.template_apply === 200 && out.template_day === 4;
} catch (e) {
  out.error = String(e);
} finally {
  if (token) { const del = await call('DELETE', '/api/users/account'); out.deleted = del.status; if (del.status !== 200) ok = false; }
}
console.log(JSON.stringify(out, null, 1));
if (ok) console.log('CUSTOM_PLAN_FIRST_SESSION_OK'); else process.exit(1);
