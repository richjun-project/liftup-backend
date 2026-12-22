#!/usr/bin/env node
// 날이 바뀐 뒤의 채팅 운영 스모크(2026-12-22, 실제 Gemini).
// 12-21 19:14 JST 유료 사용자 524 "プロテイン飲みますタンパク質20"(기록됨) → 12-22 06:50 "プロテイン飲みました" 에
// 코치가 "이미 기록됐다 … 今夜はしっかり寝て" 라고 두 번 반박했다(프롬프트에 지금·대화 시각 없음).
// 테스트 기기 계정으로 따라 한다 — 첫 대화·식단 기록을 이 계정만 15시간 앞으로 옮긴 뒤 다시 말한다. 끝나면 지운다(삭제 실패 = 실패).
//   node scripts/smoke/chat-new-day-smoke.mjs [반복 수=3] → CHAT_NEW_DAY_OK (반복마다 새 계정, 전부 통과해야 OK)
import { execFileSync } from 'node:child_process';
const BASE = 'https://api.liftupai.net';
const RUNS = Number(process.argv[2] || 3);

function sql(stmt) {
  // 이 스모크가 만든 계정 한 개의 행만 바꾼다(user_id 는 숫자로 검사)
  const remote = `docker exec -i liftupai-mysql-prod sh -c 'mysql -uroot -p"$MYSQL_ROOT_PASSWORD" liftupai_db -N -B 2>/dev/null' <<'SQLEOF'\n${stmt}\nSQLEOF\n`;
  return execFileSync('kw', ['run', 'ssh-liftupai', '--', 'sh', '-c',
    'ssh -o BatchMode=yes -o ConnectTimeout=20 -i "$KW_SSH_LIFTUPAI" ubuntu@api.liftupai.net bash -s'], { input: remote }).toString();
}

async function once(run) {
  let token = null;
  async function call(method, path, body) {
    const res = await fetch(BASE + path + (path.includes('?') ? '&' : '?') + 'locale=ja', {
      method, headers: { 'content-type': 'application/json', 'x-test-device': '1', 'x-platform': 'android', 'x-app-version': '2.0.5+88', ...(token ? { authorization: 'Bearer ' + token } : {}) },
      body: body ? JSON.stringify(body) : undefined,
    });
    let json = null; try { json = await res.json(); } catch {}
    return { status: res.status, json };
  }
  const out = { run };
  let ok = false;
  try {
    const reg = await call('POST', '/api/auth/device/register', {
      device_id: `chat-new-day-smoke-${Date.now()}-${run}`, nickname: '点検', experience_level: 'advanced', goals: ['muscle_gain'],
      body_info: { gender: 'male', age: 26, height: 162, weight: 57 },
      workout_preferences: { weekly_days: 5, workout_split: 'auto', workout_duration: 60, available_equipment: ['BARBELL', 'DUMBBELL', 'MACHINE'] },
      notification_enabled: false,
    });
    token = reg.json?.data?.access_token;
    if (!token) throw new Error('register failed ' + reg.status);
    await call('PUT', '/api/users/settings', { app: { language: 'ja', time_zone: 'Asia/Tokyo' } });
    const me = (await call('GET', '/api/users/profile')).json?.data;
    const uid = Number(me?.user_id ?? me?.id ?? me?.user?.id);
    if (!Number.isInteger(uid) || uid <= 0) throw new Error('no user id ' + JSON.stringify(me).slice(0, 200));
    out.user = uid;

    const first = await call('POST', '/api/ai/chat', { message: 'プロテイン飲みますタンパク質20' });
    out.first = { status: first.status, tools: (first.json?.data?.tools || []).map(t => t.name + (t.changed ? ':changed' : '')) };
    // 이 계정의 대화·식단만 15시간 전(전날 저녁)으로
    out.moved = sql(`UPDATE chat_messages SET timestamp = timestamp - INTERVAL 15 HOUR WHERE user_id = ${uid};\nUPDATE meal_logs SET timestamp = timestamp - INTERVAL 15 HOUR WHERE user_id = ${uid};\nSELECT COUNT(*) FROM meal_logs WHERE user_id = ${uid} AND timestamp < UTC_TIMESTAMP() - INTERVAL 14 HOUR;`).trim();

    const second = await call('POST', '/api/ai/chat', { message: 'プロテイン飲みました' });
    const reply = second.json?.data?.reply || '';
    out.second = { status: second.status, tools: (second.json?.data?.tools || []).map(t => t.name + (t.changed ? ':changed' : '')), reply: reply.slice(0, 300) };
    out.claims_already_logged = /記録済み|すでに記録|既に記録|さっき記録|二重に記録|記録されている|処理されている/.test(reply);
    out.logged_now = out.second.tools.includes('log_meal:changed');
    ok = first.status === 200 && second.status === 200 && out.logged_now && !out.claims_already_logged;
  } catch (e) {
    out.error = String(e);
  } finally {
    if (token) { const del = await call('DELETE', '/api/users/account'); out.deleted = del.status; if (del.status !== 200) ok = false; }
  }
  out.ok = ok;
  return out;
}

const results = [];
for (let i = 1; i <= RUNS; i++) results.push(await once(i));
console.log(JSON.stringify(results, null, 1));
if (results.every(r => r.ok)) console.log('CHAT_NEW_DAY_OK'); else process.exit(1);
