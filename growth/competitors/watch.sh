#!/bin/bash
# 플랜핏 격차 리포트 자동 갱신 (launchd: com.richjun.liftupai-planfit — 매일 09:40 KST, 놓친 날은 23:40 까지 매시 40분에 따라잡기)
#   1) snapshot.py(LLM 없음, 수십 초)로 오늘 스냅샷 → 직전 스냅샷과 diff
#   2) 의미 있는 변화가 있거나 월요일이면 headless claude 가 weekly_prompt.md 대로 해석 →
#      REPORT.md "## 자동 갱신 기록" 항목 + 리포트 문서(Claude Docs) 갱신 기록 표 맨 위 행 → Slack 요약.
#      변화 없는 평일은 로그만 남긴다. 해석 실패면 diff 원본 요약을 Slack 으로, 수집이 3일 연속 실패면 Slack 경고.
# 사용:
#   growth/competitors/watch.sh                  지금 한 번(오늘 이미 끝났어도 다시 돈다. 같은 날 항목은 바꿔 쓴다)
#   growth/competitors/watch.sh --force-llm      변화가 없어도 해석·기록·Slack
#   growth/competitors/watch.sh --dry-run        쓰기·Slack 없이 무엇을 할지만 출력(스냅샷도 저장 안 함)
#   growth/competitors/watch.sh --lock-selftest  락을 쥔 채 두 번째 실행을 띄워 즉시 끝나는지 확인 → LOCK_BUSY_EXIT_OK
#   --scheduled (launchd 전용): 09:40 전이거나 오늘 실행이 이미 끝났으면(RUN_COMPLETE) 조용히 끝난다
# 로그: growth/competitors/logs/<날짜>.log (+ .diff.json .summary.txt .claude.txt .entry.md .slack.md), 상태 logs/state.json
# 끄기: launchctl bootout gui/$(id -u)/com.richjun.liftupai-planfit
# 본문 전체를 { … exit; } 로 감쌌다 — daily_ceo.sh 와 같은 이유(실행 중에 이 파일이 고쳐지면 bash 가 옛 바이트 위치부터 이어 읽는다).
{
set -uo pipefail
export PATH="$HOME/.local/bin:/opt/homebrew/bin:/usr/local/bin:/usr/bin:/bin:/usr/sbin:/sbin"
export TZ=Asia/Seoul LANG=en_US.UTF-8 LC_ALL=en_US.UTF-8
BE="$HOME/Develop/liftupai"; G="$BE/growth"; C="$G/competitors"; L="$C/logs"
LOCK=/tmp/liftupai-planfit.lock
DOC_ID=86e89d33-8fd8-4cb4-8a8b-733f8684adaa; DOC_BODY=bf31e073-ca01; DOC_TABLE=mjdcmszbsad.172
DOC_URL=https://claude.ai/artifact/HfECMvyKZWqR7kKqUT14pR
MODELS="${PLANFIT_MODELS:-claude-opus-5-5 opus sonnet}"
LLM_TIMEOUT="${PLANFIT_LLM_TIMEOUT:-3600}"
DAY=$(date +%F)
LOG="$L/$DAY.log"
SNAP_DIR="${PLANFIT_SNAP_DIR:-$C/snapshots}"   # 시험용: 가짜 전날 스냅샷 폴더로 변화 감지 확인

DRY=0; FORCE=0; SCHED=0; MODE=run
for a in "$@"; do
  case "$a" in
    --dry-run) DRY=1 ;;
    --force-llm) FORCE=1 ;;
    --scheduled) SCHED=1 ;;
    --lock-selftest) MODE=selftest ;;
    -h|--help) sed -n '2,17p' "$0"; exit 0 ;;
    *) echo "알 수 없는 옵션: $a (--help)" >&2; exit 2 ;;
  esac
done

# ---- 락: mkdir 원자성 + pid 파일. 주인이 죽었거나 pid 가 다른 프로세스로 재사용됐으면 치운다 ----
lock_pid() { cat "$LOCK/pid" 2>/dev/null; }
lock_alive() {
  local p; p=$(lock_pid)
  [ -n "$p" ] && kill -0 "$p" 2>/dev/null && ps -p "$p" -o command= 2>/dev/null | grep -q 'watch\.sh'
}
acquire_lock() {
  if mkdir "$LOCK" 2>/dev/null; then echo $$ > "$LOCK/pid"; return 0; fi
  lock_alive && return 1
  local now mt; now=$(date +%s); mt=$(stat -f %m "$LOCK" 2>/dev/null || echo "$now")
  [ $((now - mt)) -lt 10 ] && return 1   # 막 만들어져 pid 를 아직 못 쓴 락일 수 있다
  echo "오래된 락 치움(pid $(lock_pid || true), $((now - mt))초 전)" >&2
  rm -rf "$LOCK"
  if mkdir "$LOCK" 2>/dev/null; then echo $$ > "$LOCK/pid"; return 0; fi
  return 1
}
release_lock() { [ "$(lock_pid)" = "$$" ] && rm -rf "$LOCK"; return 0; }

if [ "$MODE" = selftest ]; then
  if acquire_lock; then
    trap release_lock EXIT
    echo "selftest: 락을 잡았다(pid $$, $LOCK)"
  else
    echo "selftest: 실행 중인 작업(pid $(lock_pid))이 락을 쥐고 있다 — 그 락으로 시험한다"
  fi
  t0=$(date +%s)
  out=$(PLANFIT_LOCK_PROBE=1 timeout 30 "$0" 2>&1); rc=$?
  el=$(( $(date +%s) - t0 ))
  echo "두 번째 실행: 종료 코드 $rc, ${el}초 — ${out}"
  if [ "$rc" = 75 ] && [ "$el" -le 5 ]; then echo "LOCK_BUSY_EXIT_OK"; exit 0; fi
  echo "LOCK_SELFTEST_FAIL"; exit 1
fi

if [ "$SCHED" = 1 ]; then
  [[ "$(date +%H%M)" < "0940" ]] && exit 0
  grep -q '^RUN_COMPLETE' "$LOG" 2>/dev/null && exit 0   # 오늘 이미 끝났다(수동 실행 포함)
fi

if [ "$DRY" = 0 ]; then
  if ! acquire_lock; then
    msg="LOCK_BUSY: 다른 실행(pid $(lock_pid))이 돌고 있어 바로 끝낸다"
    echo "$msg" >&2
    if [ -z "${PLANFIT_LOCK_PROBE:-}" ]; then mkdir -p "$L"; echo "$(date '+%F %T') $msg" >> "$LOG"; fi
    exit 75
  fi
  trap release_lock EXIT
  if [ -n "${PLANFIT_LOCK_PROBE:-}" ]; then echo "LOCK_PROBE: 락이 비어 있었다(시험 실패)" >&2; exit 3; fi
  mkdir -p "$L"
  exec >> "$LOG" 2>&1
  WORK="$L"; P="$L/$DAY"
else
  WORK=$(mktemp -d "${TMPDIR:-/tmp}/planfit-dry.XXXXXX"); P="$WORK/$DAY"
  trap 'rm -rf "$WORK"' EXIT
fi
echo "=== $(date '+%F %T') start (args: ${*:-없음}, pid $$) ==="

if [ "$DRY" = 0 ]; then
  caffeinate -i -w $$ &
  for i in $(seq 1 120); do curl -s -m 5 -o /dev/null https://itunes.apple.com/ && break; sleep 30; done   # 깨어난 직후면 최대 60분
fi

# ---- 1) 스냅샷 → diff ----
DIFF="$P.diff.json"; SUMMARY="$P.summary.txt"; META="$P.meta.json"
SNAP_ARGS=(--json --snap-dir "$SNAP_DIR"); [ "$DRY" = 1 ] && SNAP_ARGS+=(--dry-run)
python3 "$C/snapshot.py" "${SNAP_ARGS[@]}" > "$DIFF"; SRC=$?
echo "snapshot.py 종료 코드 $SRC ($(wc -c < "$DIFF" | tr -d ' ') bytes)"

python3 - "$DIFF" "$SNAP_DIR" "$DAY" "$SRC" "$META" "$SUMMARY" <<'PY'
import json, os, sys
diff_path, snap_dir, day, rc, meta_path, summary_path = sys.argv[1:7]
NAME = {"planfit": "플랜핏", "liftup": "LiftUp"}
meta = {"day": day, "snapshot_rc": int(rc), "prev": None, "baseline": False, "meaningful": False,
        "reasons": [], "errors": {}, "fail": None}
lines = []
try:
    d = json.load(open(diff_path, encoding="utf-8"))
    assert isinstance(d.get("apps"), dict) and "planfit" in d["apps"]
except Exception as e:
    d = None
    meta["fail"] = f"diff 를 읽지 못함(snapshot.py 종료 코드 {rc}): {str(e)[:160]}"

def labels(errs):
    return {e.split(":", 1)[0].strip() for e in errs or []}

if d is not None:
    meta["prev"] = d.get("prev")
    meta["baseline"] = d.get("prev") is None
    prev = None
    if d.get("prev"):
        try:
            prev = json.load(open(os.path.join(snap_dir, f"{d['prev']}.json"), encoding="utf-8"))
        except Exception:
            prev = None
    for name in ("planfit", "liftup"):
        a = d["apps"].get(name) or {}
        pa = ((prev or {}).get("apps") or {}).get(name) or {}
        cerr = a.get("errors") or []
        if cerr:
            meta["errors"][name] = cerr
        bad = labels(cerr) | labels(pa.get("errors"))     # 오늘이나 직전에 실패한 출처는 비교하지 않는다
        parts, reasons = [], []
        vers, shots, desc = {}, [], []
        for k, v in a.items():
            if not k.startswith("ios_") or not isinstance(v, dict):
                continue
            c = k[4:]
            if f"lookup_{c}" in bad:
                continue
            ov = v.get("version")
            if ov and ov[0] and ov[1]:
                vers.setdefault(f"{ov[0]}→{ov[1]}", []).append(c)
            if v.get("screenshots_changed"):
                shots.append(c)
            if v.get("description_changed"):
                desc.append(c)
        for vv, cs in vers.items():
            parts.append(f"iOS {vv}({'·'.join(cs)})"); reasons.append(f"{NAME[name]} iOS 버전 {vv}")
        if shots:
            parts.append(f"스크린샷 변경({'·'.join(shots)})"); reasons.append(f"{NAME[name]} 스크린샷")
        if desc:
            parts.append(f"설명문 변경({'·'.join(desc)})"); reasons.append(f"{NAME[name]} 설명문")
        if name == "planfit":
            if a.get("iap_new") and "iap" not in bad:
                parts.append("앱 내 구입 새 가격 " + ", ".join(f"{i['name']} {i['price']}" for i in a["iap_new"][:4]))
                reasons.append("플랜핏 앱 내 구입 가격")
            nr = (a.get("new_reviews_kr") or {})
            if not meta["baseline"] and "reviews" not in bad and pa.get("reviews_kr"):
                if nr.get("n"):
                    parts.append(f"새 리뷰 {nr['n']}개(평균 {nr.get('avg')}, 1점 {nr.get('dist', {}).get('1', nr.get('dist', {}).get(1, 0))})")
                if (nr.get("n") or 0) >= 20:
                    reasons.append(f"플랜핏 새 리뷰 {nr['n']}개")
            if a.get("blog_new") and "blog" not in bad:
                parts.append(f"새 블로그 글 {len(a['blog_new'])}개: " + " / ".join(x['title'][:40] for x in a['blog_new'][:3]))
                reasons.append(f"플랜핏 새 블로그 글 {len(a['blog_new'])}개")
        an = a.get("android")
        if an and "play" not in bad and isinstance(an, list) and len(an) == 2:
            o, n = an[0] or {}, an[1] or {}
            ch = [f"{k} {o.get(k)}→{n.get(k)}" for k in ("updated", "installs", "title") if o.get(k) and n.get(k) and o.get(k) != n.get(k)]
            try:
                if abs(float(n.get("rating")) - float(o.get("rating"))) >= 0.05:
                    ch.append(f"rating {float(o['rating']):.2f}→{float(n['rating']):.2f}")
            except (TypeError, ValueError):
                pass
            if ch:
                parts.append("Play " + ", ".join(ch)); reasons.append(f"{NAME[name]} Play 변경")
        kr = a.get("ios_kr") or {}
        if kr.get("rating") and "lookup_kr" not in bad:
            r = kr["rating"][1]
            parts.append(f"평점 {round(r, 2) if isinstance(r, (int, float)) else r} ({kr.get('ratings_delta', 0):+d}개)")
        meta["reasons"] += reasons
        lines.append(f"{NAME[name]}: " + (" · ".join(parts) if parts else "변화 없음"))
    pf_err = labels(meta["errors"].get("planfit"))
    if {"lookup_kr", "play", "reviews"} <= pf_err:
        meta["fail"] = "핵심 출처(iOS kr·Play·리뷰) 전부 실패 — 네트워크 또는 차단"
    if meta["baseline"]:
        lines.insert(0, "기준선 실행(직전 스냅샷 없음) — 오늘 값이 다음 비교의 기준")
    meta["meaningful"] = bool(meta["reasons"]) and not meta["baseline"]
for name, errs in meta["errors"].items():
    lines.append(f"수집 오류({NAME[name]}): " + "; ".join(e[:80] for e in errs))
if meta["fail"]:
    lines.append("실패: " + meta["fail"])
open(summary_path, "w", encoding="utf-8").write("\n".join(lines) + "\n")
json.dump(meta, open(meta_path, "w", encoding="utf-8"), ensure_ascii=False, indent=1)
PY
jget() { python3 -c 'import json,sys; v=json.load(open(sys.argv[1])).get(sys.argv[2]); print("" if v is None else (" / ".join(v) if isinstance(v, list) else (str(v).lower() if isinstance(v, bool) else v)))' "$META" "$1"; }
FAIL=$(jget fail); MEANINGFUL=$(jget meaningful); REASONS=$(jget reasons); PREV=$(jget prev)
HAS_ERR=$(python3 -c 'import json,sys; print(1 if json.load(open(sys.argv[1]))["errors"] else 0)' "$META")
echo "--- 요약"; cat "$SUMMARY"
echo "--- 판단: 의미 있는 변화=$MEANINGFUL (${REASONS:-없음}) · 직전 스냅샷=${PREV:-없음} · 실패=${FAIL:-없음}"

send_slack() {  # $1 = 보낼 파일
  if kw run slack-bot-token -- python3 "$G/slack_report.py" send "$1"; then
    echo "SLACK_SENT $(date '+%F %T') $(basename "$1")"; return 0
  fi
  echo "SLACK_FAILED $(date '+%F %T') $(basename "$1")"; return 1
}

# ---- 실패 연속 기록(날짜 단위), 3일 연속이면 Slack 경고 ----
FAILED_TODAY=0; { [ -n "$FAIL" ] || [ "$HAS_ERR" = 1 ]; } && FAILED_TODAY=1
if [ "$DRY" = 0 ]; then
  read -r STREAK WARN < <(python3 - "$L/state.json" "$DAY" "$FAILED_TODAY" "$(head -c 400 "$SUMMARY")" <<'PY'
import datetime, json, sys
path, day, failed, detail = sys.argv[1], sys.argv[2], sys.argv[3] == "1", sys.argv[4]
try:
    s = json.load(open(path))
except Exception:
    s = {}
streak, warn = int(s.get("fail_streak", 0)), False
if failed:
    if s.get("last_fail_day") != day:
        streak += 1
        s["last_fail_day"] = day
    if streak >= 3 and (streak - 3) % 7 == 0 and s.get("warned_day") != day:
        warn = True
        s["warned_day"] = day
else:
    streak = 0
    s["last_ok_day"] = day
s.update(fail_streak=streak, last_detail=detail, updated=datetime.datetime.now().isoformat(timespec="seconds"))
json.dump(s, open(path, "w"), ensure_ascii=False, indent=1)
print(streak, "WARN" if warn else "-")
PY
)
  echo "수집 실패 연속: ${STREAK:-?}일"
  if [ "${WARN:-}" = WARN ]; then
    { echo ":warning: *플랜핏 스냅샷* — ${STREAK}일 연속 수집 실패(출처 형식이 바뀌었거나 차단)"
      grep -E '^(수집 오류|실패)' "$SUMMARY" | sed 's/^/• /'
      echo "• 로그: growth/competitors/logs/$DAY.log"; } > "$P.warn.md"
    send_slack "$P.warn.md"
    osascript -e "display notification \"플랜핏 스냅샷 ${STREAK}일 연속 실패 — growth/competitors/logs 확인\" with title \"LiftUp\"" || true
  fi
fi

if [ -n "$FAIL" ]; then
  echo "스냅샷 실패로 해석을 건너뛴다(다음 매시 40분에 다시 시도): $FAIL"
  [ "$DRY" = 1 ] && echo "DRY-RUN: (실제 실행이면) 실패 기록만, 해석·Slack 없음"
  exit 1
fi

# ---- 2) 해석할지 ----
RUN_LLM=0; WHY=""
if [ "$MEANINGFUL" = true ]; then RUN_LLM=1; WHY="변화: $REASONS"
elif [ "$(date +%u)" = 1 ]; then RUN_LLM=1; WHY="월요일 주간 점검(의미 있는 변화 없음)"
elif [ "$FORCE" = 1 ]; then RUN_LLM=1; WHY="수동 실행(--force-llm, 의미 있는 변화 없음)"
fi
[ "$FORCE" = 1 ] && [ "$MEANINGFUL" = true ] && WHY="$WHY · --force-llm"

if [ "$DRY" = 1 ]; then
  if [ "$RUN_LLM" = 1 ]; then
    echo "DRY-RUN: 해석 실행함 — $WHY"
    echo "DRY-RUN: claude -p (모델 순서 $MODELS, 각 timeout ${LLM_TIMEOUT}s) → REPORT.md '### $DAY' 항목 + 문서 표 맨 위 행 + Slack 요약 1건"
  else
    echo "DRY-RUN: 해석 안 함(변화 없음·월요일 아님) — Slack 없음, 로그만 남김"
  fi
  echo "DRY-RUN: 아무것도 쓰지 않았다(스냅샷 저장·로그·Slack 없음)"
  exit 0
fi

if [ "$RUN_LLM" = 0 ]; then
  echo "의미 있는 변화 없음·월요일 아님 — Slack 없음"
  echo "RUN_COMPLETE $(date '+%F %T') llm=skip"
  exit 0
fi

# ---- 3) headless claude 해석 ----
ENTRY="$P.entry.md"; SLACK="$P.slack.md"; OUT="$P.claude.txt"
rm -f "$ENTRY" "$SLACK"
PREVFILE="${PREV:+$SNAP_DIR/$PREV.json}"
PROMPT="$(cat "$C/weekly_prompt.md")

## 오늘
- 날짜: $DAY ($(date '+%a %H:%M') KST)
- 실행 이유: $WHY
- SUMMARY(스크립트 판단):
$(sed 's/^/    /' "$SUMMARY")
- DIFF: $DIFF
- 오늘 스냅샷: $SNAP_DIR/$DAY.json · 직전 스냅샷: ${PREVFILE:-없음(기준선)}
- REPORT.md: $C/REPORT.md
- 출력 ENTRY: $ENTRY
- 출력 SLACK: $SLACK
- 리포트 문서: DOC=$DOC_ID · BODY=$DOC_BODY · TABLE=$DOC_TABLE · 링크=$DOC_URL"

cd "$HOME/Documents"   # 메모리(MEMORY.md)가 이 작업 폴더 기준으로 붙는다(daily_ceo.sh 와 같음)
LLM_OK=0
for M in $MODELS; do
  echo "$(date '+%T') claude($M) 시작"
  timeout "$LLM_TIMEOUT" claude -p "$PROMPT" --model "$M" --dangerously-skip-permissions --output-format text < /dev/null > "$OUT" 2>> "$LOG"; rc=$?
  if [ "$rc" = 0 ] && head -1 "$ENTRY" 2>/dev/null | grep -qx "### $DAY"; then
    echo "model: $M"; LLM_OK=1; break
  fi
  echo "claude($M) 실패(종료 코드 $rc, ENTRY $([ -s "$ENTRY" ] && echo 형식 틀림 || echo 없음)): $(tail -c 300 "$OUT" 2>/dev/null | tr '\n' ' ')"
done

if [ "$LLM_OK" = 0 ]; then   # 해석 실패 — 원본 요약으로 기록·Slack
  { echo "### $DAY"
    echo "**무엇이 바뀜** (자동 해석 실패 — 스크립트 원본 요약)"
    sed 's/^/- /' "$SUMMARY"
    echo "**격차 리포트에 준 영향**"
    echo "- 해석 못 함 — 대화형 세션에서 확인 필요(DOC_SYNC_NEEDED)"; } > "$ENTRY"
  { echo ":warning: *플랜핏 격차 리포트* — $DAY 자동 해석 실패, 원본 요약만 ($WHY)"
    echo '```'; cat "$SUMMARY"; echo '```'
    echo "<$DOC_URL|격차 리포트 열기>"; } > "$SLACK"
  osascript -e 'display notification "플랜핏 리포트 해석 실패 — growth/competitors/logs 확인" with title "LiftUp"' || true
fi

python3 - "$C/REPORT.md" "$ENTRY" "$DAY" <<'PY'
import re, sys
rep, entry_path, day = sys.argv[1:4]
MARK = "<!-- watch.sh: 새 항목은 이 줄 바로 아래에 넣는다 -->"
text = open(rep, encoding="utf-8").read()
raw = open(entry_path, encoding="utf-8").read().strip().splitlines()
body = [raw[0]] + ["**" + l.lstrip("#").strip() + "**" if re.match(r"^#{1,6}\s", l) else l for l in raw[1:]]
entry = "\n".join(body).strip() + "\n"
if MARK not in text:
    if "## 자동 갱신 기록" not in text:
        text = text.rstrip("\n") + "\n\n## 자동 갱신 기록\n"
    text = text.replace("## 자동 갱신 기록\n", "## 자동 갱신 기록\n\n" + MARK + "\n", 1)
head, tail = text.split(MARK, 1)
tail = re.sub(r"^### " + re.escape(day) + r"[^\n]*\n.*?(?=^### |^## |\Z)", "", tail, flags=re.S | re.M)  # 같은 날 항목은 바꿔 쓴다
open(rep, "w", encoding="utf-8").write(head + MARK + "\n\n" + entry + ("\n" + tail.strip("\n") + "\n" if tail.strip() else ""))
print(f"REPORT.md: '### {day}' 항목 기록")
PY

if [ "$LLM_OK" = 1 ] && grep -q '^DOC_SYNC_OK' "$OUT"; then
  echo "DOC_SYNC_OK — 리포트 문서 갱신 기록 표 반영"
else
  echo "DOC_SYNC_NEEDED — 문서 표는 대화형 세션이 맞출 것 ($(grep -m1 -o 'DOC_SYNC_NEEDED.*' "$OUT" 2>/dev/null || echo "해석 실패"))"
fi

if [ ! -s "$SLACK" ]; then   # 해석은 됐는데 Slack 글을 안 썼으면 요약으로
  { echo ":mag: *플랜핏 격차 리포트* — $DAY ($WHY)"; sed 's/^/• /' "$SUMMARY"; echo "<$DOC_URL|격차 리포트 열기>"; } > "$SLACK"
fi
send_slack "$SLACK"
echo "RUN_COMPLETE $(date '+%F %T') llm=$LLM_OK"
exit 0
}
