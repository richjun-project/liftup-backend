#!/usr/bin/env node
// 채팅에 보낸 식사 사진을 채팅에서 기록하는지 운영 스모크(2026-12-17, 실제 Gemini). 첫 유료 사용자(524)의 12-16 저녁을 테스트 기기 계정으로 따라 한다 — 끝나면 지운다.
//  사진(앱 기본 문구) → 밥 줄이기 → "それ記録して" → 같은 식사를 고쳐 다시 말함 (ja·ko, 524 와 같은 SPARTAN)
//  합격: 사진 답·기록 답 모두 '기록되지 않는다/버튼으로' 없음, 식단 기록 버튼 없음 · 끝까지 그 끼니 기록 1건(고친 것만 남음)
//   node scripts/smoke/chat-photo-meal-smoke.mjs <식사 사진.jpg> [반복 수=2] → CHAT_PHOTO_MEAL_SMOKE_OK
//   사진 예: Wikimedia Commons "Karaage Teishoku in Yahata SA.jpg"(CC BY 4.0). 사용자 사진은 쓰지 않는다.
import { readFileSync } from 'node:fs';
const BASE = 'https://api.liftupai.net';
const [file, rounds = '2'] = process.argv.slice(2);
if (!file) { console.error('usage: chat-photo-meal-smoke.mjs <photo.jpg> [rounds]'); process.exit(2); }
const LANGS = {
  ja: { tz: 'Asia/Tokyo', say: ['この画像を分析してください。運動フォームや食事を評価してください。', 'ご飯は半分にする', 'それ記録して', '唐揚げは1個残したから記録を直して'] },
  ko: { tz: 'Asia/Seoul', say: ['이 이미지를 분석해주세요. 운동 자세나 식단을 평가해주세요.', '밥은 반만 먹을게', '그거 기록해줘', '가라아게 하나 남겼어. 기록 고쳐줘'] },
};
// "저장 안 된다" 또는 저장하려고 버튼·화면으로 보내는 말
const DENIAL = /完了しない|反映されない|保存されない|記録されない|日記には(直接)?.{0,8}(ない|されません)|(ボタン|画面)(から|で|を)|(저장|기록|반영)(은|이|은 바로|이 바로)? ?(안 ?되|되지 않)|버튼(으로|을|에서)/;

async function once(lang, n) {
  const { tz, say } = LANGS[lang];
  const out = { lang, n, replies: [] }; let token = null;
  const call = async (method, path, body, form) => {
    const res = await fetch(BASE + path + (path.includes('?') ? '&' : '?') + 'locale=' + lang, {
      method, headers: { ...(form ? {} : { 'content-type': 'application/json' }), 'x-test-device': '1', 'x-platform': 'android', 'x-app-version': '2.0.2+85', ...(token ? { authorization: 'Bearer ' + token } : {}) },
      body: form ?? (body ? JSON.stringify(body) : undefined),
    });
    let json = null; try { json = await res.json(); } catch {}
    return { status: res.status, json };
  };
  const chat = async (message, images) => {
    const c = await call('POST', '/api/ai/chat', { message, ...(images ? { images } : {}) });
    const r = { message: message.slice(0, 24), status: c.status, tools: (c.json?.data?.tools || []).map(t => t.name + (t.changed ? ':changed' : '')), actions: c.json?.data?.actions || [], reply: c.json?.data?.reply || '' };
    out.replies.push(r); return r;
  };
  const dinner = async () => ((await call('GET', '/api/nutrition/today-summary')).json?.data);
  try {
    const reg = await call('POST', '/api/auth/device/register', {
      device_id: `photo-meal-smoke-${Date.now()}-${n}`, nickname: '点検', experience_level: 'advanced', goals: ['muscle_gain'],
      body_info: { gender: 'male', age: 26, height: 162, weight: 57 },
      workout_preferences: { weekly_days: 5, workout_split: 'auto', workout_duration: 60, available_equipment: ['BARBELL', 'DUMBBELL', 'BODYWEIGHT'] }, notification_enabled: false,
    });
    token = reg.json?.data?.access_token; if (!token) throw new Error('register ' + reg.status);
    await call('PUT', '/api/users/settings', { app: { language: lang, time_zone: tz } });
    await call('PUT', '/api/users/profile', { pt_style: 'SPARTAN' });
    const form = new FormData(); form.append('file', new Blob([readFileSync(file)], { type: 'image/jpeg' }), 'meal.jpg'); form.append('type', 'chat');
    const up = await call('POST', '/api/upload/image', null, form);
    const url = up.json?.data?.url || up.json?.data?.image_url; out.upload = up.status; if (!url) throw new Error('upload ' + up.status);
    const photo = await chat(say[0], [url]);
    const adj = await chat(say[1]);
    const rec = await chat(say[2]);
    const s1 = await dinner(); out.after_record = { kcal: s1?.consumed_kcal, meals: Object.values(s1?.meals_by_type || {}).flat().length };
    await chat(say[3]);
    const s2 = await dinner(); out.after_fix = { kcal: s2?.consumed_kcal, meals: Object.values(s2?.meals_by_type || {}).flat().length };
    out.checks = {
      photo_no_denial: !DENIAL.test(photo.reply) && !photo.actions.includes('OPEN_MEAL_LOG'),
      // "밥은 반만"에서 먼저 기록해도 된다 — "기록해줘" 뒤에 한 끼가 한 번만 남으면 합격
      recorded: [adj, rec].some(r => r.tools.includes('log_meal:changed')) && out.after_record.meals === 1,
      record_no_denial: !DENIAL.test(rec.reply) && !rec.actions.includes('OPEN_MEAL_LOG'),
      fixed_in_place: out.after_fix.meals === 1 && out.after_fix.kcal < out.after_record.kcal,
    };
    out.ok = out.replies.every(r => r.status === 200 && r.reply) && Object.values(out.checks).every(Boolean);
  } catch (e) { out.error = String(e); out.ok = false; }
  finally { if (token) { out.deleted = (await call('DELETE', '/api/users/account')).status; if (out.deleted !== 200) out.ok = false; } }
  return out;
}
const results = [];
for (const lang of Object.keys(LANGS)) for (let i = 1; i <= Number(rounds); i++) results.push(await once(lang, i));
console.log(JSON.stringify(results, null, 1));
if (results.every(r => r.ok)) console.log('CHAT_PHOTO_MEAL_SMOKE_OK'); else { console.log('FAILED'); process.exit(1); }
