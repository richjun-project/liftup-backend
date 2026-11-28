#!/usr/bin/env node
// 식단 기록 실측(11-28): 같은 8개 메시지 × gemini-3.8-flash × 3, 예전 프롬프트(base) vs 새 프롬프트(new).
// 통과: 새 쪽 "먹었다" 메시지(사투리·동사 없음·일본어·영어 등 5개) 15/15 기록, 질문 2개 0/6 기록, 기록 호출의 90% 이상이 어림값을 넘김(분석 AI 호출 생략),
// 대조: 예전 쪽은 어림값 0. 대표 원문("…물기다" = '묵을 기다' 로도 읽힘)은 판정에서 뺀다(모호).  → MEAL_EVAL_OK
import fs from 'node:fs'; import path from 'node:path'; import { fileURLToPath } from 'node:url';
const HERE = path.dirname(fileURLToPath(import.meta.url));
const load = (t) => fs.readFileSync(path.join(HERE, t, 'results.jsonl'), 'utf8').split('\n').filter(Boolean).map(JSON.parse);
const MUST = ['ko_ate_plain', 'ko_dialect_dinner', 'ko_breakfast_noverb', 'ja_ate_ramen', 'en_ate_burger'];
const NEVER = ['ko_q_can_eat', 'ko_q_kcal'];
function stats(rows) {
  const lm = (r) => r.calls.flatMap((c) => c.tool_calls).filter((t) => t.name === 'log_meal');
  const must = rows.filter((r) => MUST.includes(r.scenario)), never = rows.filter((r) => NEVER.includes(r.scenario));
  const calls = rows.flatMap(lm);
  return { n: rows.length, err: rows.filter((r) => r.error).length, mustLogged: must.filter((r) => lm(r).length).length, mustN: must.length,
    neverLogged: never.filter((r) => lm(r).length).length, neverN: never.length, calls: calls.length, withEst: calls.filter((t) => 'calories_kcal' in (t.args || {})).length };
}
const base = stats(load('base')), now = stats(load('new'));
console.log('base', JSON.stringify(base)); console.log('new ', JSON.stringify(now));
const ok = now.n === 24 && now.err === 0 && now.mustLogged === now.mustN && now.mustN === 15 && now.neverLogged === 0 && now.withEst >= 0.9 * now.calls && now.calls > 0 && base.withEst === 0;
if (!ok) process.exit(1);
console.log('MEAL_EVAL_OK');
