// 2026-12-31 매일 루프 — 2.1.0(전면 새 디자인 · 3D 코치 10명 · 31개 언어) 피처링 추천.
// 사실 근거: 앱 planfit-rebuild 릴리스 노트(fae7998) · 31개 arb · coachActivityTitle 'Trainer changes'(되돌리기)
//           · 서버 plan_day(83537a2, 12-30)·FirstSessionRule(4종목·30분)·안전 규칙.
// 먼저 초안(submitted=false)으로 만들어 로캘 값을 검증한 뒤 PATCH 로 제출한다.
//   kw run asc-liftupai -- node growth/events/nominations/2026-12-31-v2-1-redesign.mjs          → 길이만
//   kw run asc-liftupai -- node growth/events/nominations/2026-12-31-v2-1-redesign.mjs draft    → 초안
//   kw run asc-liftupai -- node growth/events/nominations/2026-12-31-v2-1-redesign.mjs submit <id>
import { ascToken } from '/Users/gimjunhyeong/orca/workspaces/liftupai/liftupai/tool/gates/store_api.mjs';

const name = 'LiftUp AI 2.1 · ten 3D coaches, now in 31 languages';
const description = `LiftUp AI is an AI personal trainer for people who can't afford, or don't want, a gym PT. Version 2.1 is a complete redesign built around ten 3D coaches: soft, colorful characters, each with its own look, voice and motion. The coach you talk to is the face of the app, not a settings screen.

Setup asks what you want, where you train, what equipment you have and which spots are sore, then recommends a plan that fits all four. You can register the machines at your gym, save workouts you like, and follow your progress on each exercise. Tell your coach "the bench is taken" or "add ab rollouts to Day 4" and it changes the plan, lists what it changed under "Trainer changes", and lets you undo it.

Beginners start with a short first workout, four exercises and about 30 minutes, because the first session is the one most people never finish. Messages that mention an emergency, eating-disorder risk or pregnancy get a cautious reply with no plan changes.

The app is now available in 31 languages.`;
const notes = `Version 2.1 is going to App Review this week and should be live in early January 2027; the Android version has been submitted to Google Play. It fits New Year fitness stories: a first workout short enough to finish, a plan built around the equipment you actually have and the spots that hurt, and a coach you can simply talk to. Free to download; Pro is a subscription with a one-week free trial. Built by a one-person team in Korea; most new users come from Japan, Korea and the US.`;

// fastlane 메타데이터 폴더(앱이 현지화된 App Store 로캘) 그대로, 대문자
const locales = ['AR-SA', 'CA', 'CS', 'DA', 'DE-DE', 'EL', 'EN-AU', 'EN-CA', 'EN-GB', 'EN-US', 'ES-ES', 'ES-MX', 'FI',
  'FR-CA', 'FR-FR', 'HE', 'HI', 'HR', 'HU', 'ID', 'IT', 'JA', 'KO', 'MS', 'NL-NL', 'NO', 'PL', 'PT-BR', 'PT-PT',
  'RO', 'RU', 'SK', 'SV', 'TH', 'TR', 'UK', 'VI', 'ZH-HANS', 'ZH-HANT'];

if (description.length > 1000) throw new Error('description ' + description.length);
console.log('lens name', name.length, 'desc', description.length, 'notes', notes.length, 'locales', locales.length);
const mode = process.argv[2];
if (!mode) process.exit(0);

const t = await ascToken();
async function call(method, url, body) {
  const res = await fetch(url, { method, headers: { Authorization: `Bearer ${t}`, 'Content-Type': 'application/json' },
    body: body ? JSON.stringify(body) : undefined });
  const text = await res.text();
  return { status: res.status, json: text ? JSON.parse(text) : null };
}

if (mode === 'draft') {
  const r = await call('POST', 'https://api.appstoreconnect.apple.com/v1/nominations', { data: { type: 'nominations', attributes: {
    name, type: 'APP_ENHANCEMENTS', description, notes, submitted: false,
    publishStartDate: '2027-01-14T00:00:00Z',
    deviceFamilies: ['IPHONE', 'IPAD'], locales,
    hasInAppEvents: false, launchInSelectMarketsFirst: false, preOrderEnabled: false,
  }, relationships: { relatedApps: { data: [{ type: 'apps', id: '6752910787' }] } } } });
  console.log(r.status, JSON.stringify(r.json).slice(0, 900));
} else if (mode === 'submit') {
  const id = process.argv[3];
  const r = await call('PATCH', `https://api.appstoreconnect.apple.com/v1/nominations/${id}`,
    { data: { type: 'nominations', id, attributes: { submitted: true } } });
  console.log(r.status, JSON.stringify(r.json).slice(0, 600));
}
