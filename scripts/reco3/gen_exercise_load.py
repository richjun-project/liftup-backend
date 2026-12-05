#!/usr/bin/env python3
"""reco3 종목 속성(exercise-load.json) 생성기.

- 플랜용(isPlanEligible) 종목 전부를 아래 표에 slug 로 직접 적는다(사람이 검토한 값).
- 표에 없는 플랜용 종목이 있거나, 표의 slug 가 카탈로그에 없으면 실패한다.
- 플랜 밖 종목은 엔진의 자동 규칙(AutoLoad.kt: movement_pattern·equipment)이 정한다.
  맨몸 단계 표에만 쓰이는 플랜 밖 종목 몇 개는 EXTRA 에 따로 적는다.

사용: python3 scripts/reco3/gen_exercise_load.py   (저장소 루트에서)

비율(ratio)은 "계열 기준 종목의 e1RM 대비 이 종목 e1RM" 이다. 단위는 loadUnit 기준
(PER_HAND = 한 손, STACK = 핀, TOTAL = 봉 포함 총 무게). DESIGN.md 2.5 의 시작값을 그대로 쓰고,
표에 없는 종목은 같은 계열·같은 기구 종목과 어긋나지 않게 채웠다.
"""
import json
import os
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
CATALOG = os.path.join(ROOT, "src/main/resources/catalog/exercise-catalog.json")
OUT = os.path.join(ROOT, "src/main/resources/catalog/exercise-load.json")

UNITS = {"TOTAL", "PER_HAND", "STACK", "ASSIST", "NONE", "TIME"}
ROLES = {"MAIN", "ACCESSORY", "ISOLATION", "CORE", "CARDIO"}
LADDERS = {"BARBELL", "EZ_BAR", "DUMBBELL", "KETTLEBELL", "STACK", "PLATE", "ASSIST"}
FAMILIES = {
    "PUSH_H", "PUSH_V", "PULL_V", "PULL_H", "SQUAT", "HINGE", "CHEST_FLY", "DELT_RAISE",
    "BICEPS", "TRICEPS", "KNEE_EXT", "KNEE_FLEX", "CALF", "CORE", "CONDITIONING", "MOBILITY",
}
BW_LADDERS = {"PUSH", "SQUAT", "HIP", "PULL_BAR", "PULL_NOBAR", "CORE"}

ROWS = []


def w(slug, family, unit, role, ratio, ladder, contributes=True):
    """무게 있는 종목."""
    ROWS.append({"slug": slug, "family": family, "loadUnit": unit, "role": role, "ratio": ratio,
                 "ladder": ladder, **({} if contributes else {"contributes": False})})


def bw(slug, family, role, bw_ladder=None, rank=None, unit="NONE"):
    """무게 없는 종목(맨몸·밴드·시간)."""
    row = {"slug": slug, "family": family, "loadUnit": unit, "role": role}
    if bw_ladder:
        row["bwLadder"] = bw_ladder
        row["bwRank"] = rank
    ROWS.append(row)


# ── PUSH_H 수평 밀기 (기준: 바벨 벤치프레스) ─────────────────────────────
w("barbell-bench-press", "PUSH_H", "TOTAL", "MAIN", 1.00, "BARBELL")
w("barbell-close-grip-bench-press", "PUSH_H", "TOTAL", "ACCESSORY", 0.90, "BARBELL")
w("barbell-wide-bench-press", "PUSH_H", "TOTAL", "ACCESSORY", 0.95, "BARBELL")
w("barbell-incline-bench-press", "PUSH_H", "TOTAL", "ACCESSORY", 0.82, "BARBELL")
w("barbell-bench-press-decline", "PUSH_H", "TOTAL", "ACCESSORY", 1.05, "BARBELL")
w("smith-machine-bench-press", "PUSH_H", "TOTAL", "ACCESSORY", 0.95, "PLATE")
w("dumbbell-bench-press", "PUSH_H", "PER_HAND", "ACCESSORY", 0.40, "DUMBBELL")
w("dumbbell-incline-bench-press", "PUSH_H", "PER_HAND", "ACCESSORY", 0.34, "DUMBBELL")
w("dumbbell-decline-bench-press", "PUSH_H", "PER_HAND", "ACCESSORY", 0.42, "DUMBBELL")
w("chest-press-machine", "PUSH_H", "STACK", "ACCESSORY", 1.00, "STACK")
w("chest-dip-machine", "PUSH_H", "STACK", "ACCESSORY", 1.10, "STACK", contributes=False)
w("assisted-dip-machine", "PUSH_H", "ASSIST", "ACCESSORY", 1.20, "ASSIST", contributes=False)
bw("chest-press-front-resistance-band", "PUSH_H", "ACCESSORY")
bw("chest-dip-on-bench", "PUSH_H", "ACCESSORY")
bw("incline-push-up", "PUSH_H", "ACCESSORY", "PUSH", 2)
bw("knee-push-up", "PUSH_H", "ACCESSORY", "PUSH", 3)
bw("push-ups-bodyweight", "PUSH_H", "ACCESSORY", "PUSH", 4)
bw("diamond-push-up", "PUSH_H", "ACCESSORY", "PUSH", 5)
bw("close-grip-push-up", "PUSH_H", "ACCESSORY", "PUSH", 5)
bw("deep-push-up", "PUSH_H", "ACCESSORY", "PUSH", 5)
bw("decline-push-up", "PUSH_H", "ACCESSORY", "PUSH", 6)
bw("archer-push-up", "PUSH_H", "ACCESSORY", "PUSH", 7)

# ── PUSH_V 수직 밀기 (기준: 바벨 오버헤드프레스) ─────────────────────────
w("barbell-standing-military-press", "PUSH_V", "TOTAL", "MAIN", 1.00, "BARBELL")
w("barbell-seated-overhead-press", "PUSH_V", "TOTAL", "ACCESSORY", 1.00, "BARBELL")
w("seated-shoulder-press-barbell", "PUSH_V", "TOTAL", "ACCESSORY", 1.00, "BARBELL")
w("dumbbell-seated-shoulder-press", "PUSH_V", "PER_HAND", "ACCESSORY", 0.40, "DUMBBELL")
w("dumbbell-alternate-shoulder-press", "PUSH_V", "PER_HAND", "ACCESSORY", 0.40, "DUMBBELL")
w("dumbbell-standing-overhead-press", "PUSH_V", "PER_HAND", "ACCESSORY", 0.40, "DUMBBELL")
w("shoulder-press-machine", "PUSH_V", "STACK", "ACCESSORY", 1.05, "STACK")
w("iso-lateral-shoulder-press-both-arms", "PUSH_V", "STACK", "ACCESSORY", 1.05, "STACK")
w("barbell-upright-row", "PUSH_V", "TOTAL", "ACCESSORY", 0.70, "EZ_BAR", contributes=False)
bw("pike-push-up", "PUSH_V", "ACCESSORY")

# ── PULL_V 수직 당기기 (기준: 랫풀다운) ─────────────────────────────────
w("cable-bar-lateral-pulldown", "PULL_V", "STACK", "ACCESSORY", 1.00, "STACK")
w("cable-pulldown", "PULL_V", "STACK", "ACCESSORY", 1.00, "STACK")
w("cable-close-grip-front-lat-pulldown", "PULL_V", "STACK", "ACCESSORY", 1.00, "STACK")
w("cable-straight-arm-pulldown", "PULL_V", "STACK", "ISOLATION", 0.40, "STACK", contributes=False)
w("assisted-pull-up", "PULL_V", "ASSIST", "ACCESSORY", 1.00, "ASSIST")
w("assisted-pull-up-wide-grip", "PULL_V", "ASSIST", "ACCESSORY", 1.00, "ASSIST")
bw("pull-up-normal-grip", "PULL_V", "MAIN", "PULL_BAR", 5)
bw("chin-up", "PULL_V", "MAIN", "PULL_BAR", 5)
bw("pull-up-wide-grip", "PULL_V", "MAIN", "PULL_BAR", 6)

# ── PULL_H 수평 당기기 (기준: 바벨 로우) ────────────────────────────────
w("barbell-bent-over-row-pronated-grip", "PULL_H", "TOTAL", "MAIN", 1.00, "BARBELL")
w("barbell-bent-over-row-supinated-grip", "PULL_H", "TOTAL", "MAIN", 1.00, "BARBELL")
w("t-bar-row", "PULL_H", "TOTAL", "ACCESSORY", 1.00, "PLATE", contributes=False)
w("dumbbell-single-arm-row", "PULL_H", "PER_HAND", "ACCESSORY", 0.50, "DUMBBELL")
w("dumbbell-one-arm-row-rack-support", "PULL_H", "PER_HAND", "ACCESSORY", 0.50, "DUMBBELL")
w("dumbbell-bent-over-row", "PULL_H", "PER_HAND", "ACCESSORY", 0.42, "DUMBBELL")
w("dumbbell-incline-row", "PULL_H", "PER_HAND", "ACCESSORY", 0.40, "DUMBBELL")
w("cable-seated-row", "PULL_H", "STACK", "ACCESSORY", 1.05, "STACK")
w("cable-low-seated-row", "PULL_H", "STACK", "ACCESSORY", 1.05, "STACK")
w("cable-seated-row-with-v-bar", "PULL_H", "STACK", "ACCESSORY", 1.05, "STACK")
w("seated-row-machine", "PULL_H", "STACK", "ACCESSORY", 1.05, "STACK")
w("barbell-shrugs", "PULL_H", "TOTAL", "ISOLATION", 1.30, "BARBELL", contributes=False)
w("dumbbell-shrugs", "PULL_H", "PER_HAND", "ISOLATION", 0.55, "DUMBBELL", contributes=False)
bw("band-close-grip-row", "PULL_H", "ACCESSORY")
bw("inverted-row", "PULL_H", "ACCESSORY", "PULL_NOBAR", 3)
bw("inverted-rows-on-smith-machine", "PULL_H", "ACCESSORY", "PULL_NOBAR", 3)
bw("standing-y-raise", "PULL_H", "ISOLATION", "PULL_NOBAR", 2)

# ── SQUAT (기준: 바벨 백스쿼트) ─────────────────────────────────────────
w("barbell-full-squat", "SQUAT", "TOTAL", "MAIN", 1.00, "BARBELL")
w("barbell-low-bar-squat", "SQUAT", "TOTAL", "MAIN", 1.05, "BARBELL")
w("barbell-front-squats", "SQUAT", "TOTAL", "ACCESSORY", 0.82, "BARBELL")
w("smith-machine-squat", "SQUAT", "TOTAL", "ACCESSORY", 0.95, "PLATE")
w("hack-squat-machine", "SQUAT", "STACK", "ACCESSORY", 1.20, "PLATE")
w("leg-press-machine-normal-stance", "SQUAT", "STACK", "ACCESSORY", 2.00, "PLATE")
w("leg-press-machine-close-stance", "SQUAT", "STACK", "ACCESSORY", 1.90, "PLATE")
w("barbell-lunge", "SQUAT", "TOTAL", "ACCESSORY", 0.55, "BARBELL")
w("barbell-split-squat", "SQUAT", "TOTAL", "ACCESSORY", 0.55, "BARBELL")
w("dumbbell-goblet-squat", "SQUAT", "TOTAL", "ACCESSORY", 0.35, "DUMBBELL")
w("goblet-kettlebell-squats", "SQUAT", "TOTAL", "ACCESSORY", 0.35, "KETTLEBELL")
w("dumbbell-squats", "SQUAT", "PER_HAND", "ACCESSORY", 0.25, "DUMBBELL")
w("dumbbell-front-squat", "SQUAT", "PER_HAND", "ACCESSORY", 0.22, "DUMBBELL")
w("dumbbell-lunge", "SQUAT", "PER_HAND", "ACCESSORY", 0.20, "DUMBBELL")
w("dumbbell-rear-lunge", "SQUAT", "PER_HAND", "ACCESSORY", 0.20, "DUMBBELL")
w("dumbbell-split-squat", "SQUAT", "PER_HAND", "ACCESSORY", 0.20, "DUMBBELL")
w("dumbbell-static-lunge", "SQUAT", "PER_HAND", "ACCESSORY", 0.20, "DUMBBELL")
w("hip-adductor-machine", "SQUAT", "STACK", "ISOLATION", 0.45, "STACK", contributes=False)
bw("bodyweight-squat", "SQUAT", "ACCESSORY", "SQUAT", 2)
bw("bodyweight-forward-lunge", "SQUAT", "ACCESSORY", "SQUAT", 3)
bw("bodyweight-rear-lunge", "SQUAT", "ACCESSORY", "SQUAT", 4)
bw("walking-lunge", "SQUAT", "ACCESSORY", "SQUAT", 4)
bw("bulgarian-split-squat", "SQUAT", "ACCESSORY", "SQUAT", 5)
bw("counterbalanced-skater-squat", "SQUAT", "ACCESSORY", "SQUAT", 6)
bw("cossack-squat", "SQUAT", "ACCESSORY")
bw("curtsy-lunge-bodyweight", "SQUAT", "ACCESSORY")
bw("side-lunges-bodyweight", "SQUAT", "ACCESSORY")
bw("step-up-on-chair-bodyweight", "SQUAT", "ACCESSORY")
bw("resistance-band-squat", "SQUAT", "ACCESSORY")
bw("lunge-reverse-with-resistance-band", "SQUAT", "ACCESSORY")
bw("bodyweight-wall-squat", "SQUAT", "ACCESSORY", unit="TIME")

# ── HINGE (기준: 바벨 데드리프트) ───────────────────────────────────────
w("barbell-deadlift", "HINGE", "TOTAL", "MAIN", 1.00, "BARBELL")
w("barbell-sumo-deadlift", "HINGE", "TOTAL", "MAIN", 1.00, "BARBELL")
w("barbell-romanian-deadlift", "HINGE", "TOTAL", "ACCESSORY", 0.75, "BARBELL")
w("barbell-stiff-leg-deadlift", "HINGE", "TOTAL", "ACCESSORY", 0.70, "BARBELL")
w("barbell-hip-thrust", "HINGE", "TOTAL", "ACCESSORY", 1.00, "BARBELL")
w("barbell-glute-bridge", "HINGE", "TOTAL", "ACCESSORY", 1.05, "BARBELL")
w("barbell-good-morning", "HINGE", "TOTAL", "ACCESSORY", 0.45, "BARBELL", contributes=False)
w("dumbbell-romanian-deadlift", "HINGE", "PER_HAND", "ACCESSORY", 0.30, "DUMBBELL")
w("dumbbell-hip-thrust", "HINGE", "PER_HAND", "ACCESSORY", 0.30, "DUMBBELL", contributes=False)
w("single-kettlebell-deadlift", "HINGE", "TOTAL", "ACCESSORY", 0.45, "KETTLEBELL")
w("kettlebell-swing", "HINGE", "TOTAL", "ACCESSORY", 0.25, "KETTLEBELL", contributes=False)
w("glute-kickback-machine", "HINGE", "STACK", "ISOLATION", 0.25, "STACK", contributes=False)
bw("back-extension-machine", "HINGE", "ACCESSORY")
bw("lying-back-extension", "HINGE", "ACCESSORY")
bw("bodyweight-single-leg-deadlift", "HINGE", "ACCESSORY")
bw("bodyweight-glute-bridge", "HINGE", "ACCESSORY", "HIP", 1)
bw("glute-bridge-with-abduction-bodyweight", "HINGE", "ACCESSORY", "HIP", 1)
bw("bodyweight-hip-thrust", "HINGE", "ACCESSORY", "HIP", 3)
bw("resistance-band-glute-bridge", "HINGE", "ACCESSORY")
bw("donkey-kicks-bodyweight", "HINGE", "ISOLATION")
bw("fire-hydrant-bodyweight", "HINGE", "ISOLATION")

# ── CHEST_FLY (기준: 덤벨 플라이 한 손) ─────────────────────────────────
w("dumbbell-fly-flat-bench", "CHEST_FLY", "PER_HAND", "ISOLATION", 1.00, "DUMBBELL")
w("dumbbell-incline-fly", "CHEST_FLY", "PER_HAND", "ISOLATION", 0.90, "DUMBBELL")
w("cable-middle-fly", "CHEST_FLY", "STACK", "ISOLATION", 1.00, "STACK")
w("pec-deck-fly-machine", "CHEST_FLY", "STACK", "ISOLATION", 3.20, "STACK")

# ── DELT_RAISE (기준: 덤벨 레터럴 레이즈 한 손) ─────────────────────────
w("lateral-raises-dumbbell", "DELT_RAISE", "PER_HAND", "ISOLATION", 1.00, "DUMBBELL")
w("dumbbell-seated-lateral-raise", "DELT_RAISE", "PER_HAND", "ISOLATION", 0.95, "DUMBBELL")
w("cable-lateral-raises", "DELT_RAISE", "STACK", "ISOLATION", 0.90, "STACK")
w("machine-lateral-raise", "DELT_RAISE", "STACK", "ISOLATION", 3.00, "STACK")
w("dumbbell-front-raise", "DELT_RAISE", "PER_HAND", "ISOLATION", 1.00, "DUMBBELL")
w("barbell-front-raise", "DELT_RAISE", "TOTAL", "ISOLATION", 2.20, "EZ_BAR")
w("bent-over-rear-delt-fly-dumbbell", "DELT_RAISE", "PER_HAND", "ISOLATION", 0.80, "DUMBBELL")
w("dumbbell-reverse-fly", "DELT_RAISE", "PER_HAND", "ISOLATION", 0.80, "DUMBBELL")
w("dumbbell-bent-over-face-pull", "DELT_RAISE", "PER_HAND", "ISOLATION", 0.90, "DUMBBELL")
w("cable-rear-delt-fly", "DELT_RAISE", "STACK", "ISOLATION", 0.80, "STACK")
w("cable-face-pull", "DELT_RAISE", "STACK", "ISOLATION", 3.00, "STACK", contributes=False)
bw("side-lateral-raise-resistance-band", "DELT_RAISE", "ISOLATION")
bw("resistance-band-face-pull", "DELT_RAISE", "ISOLATION")
bw("resistance-band-pull-apart", "DELT_RAISE", "ISOLATION")

# ── BICEPS (기준: 바벨 컬) — 컬용 바벨은 고정 바·EZ 바가 흔해 EZ_BAR 칸(최소 10kg)을 쓴다 ──
w("barbell-biceps-curl", "BICEPS", "TOTAL", "ISOLATION", 1.00, "EZ_BAR")
w("ez-barbell-curl", "BICEPS", "TOTAL", "ISOLATION", 1.00, "EZ_BAR")
w("barbell-preacher-curl", "BICEPS", "TOTAL", "ISOLATION", 0.85, "EZ_BAR")
w("biceps-curl-cable", "BICEPS", "STACK", "ISOLATION", 1.00, "STACK")
w("cable-rope-hammer-curl", "BICEPS", "STACK", "ISOLATION", 1.00, "STACK")
w("cable-preacher-curl", "BICEPS", "STACK", "ISOLATION", 0.90, "STACK")
w("preacher-curl-machine", "BICEPS", "STACK", "ISOLATION", 1.00, "STACK")
w("dumbbell-curls", "BICEPS", "PER_HAND", "ISOLATION", 0.42, "DUMBBELL")
w("dumbbell-seated-curl", "BICEPS", "PER_HAND", "ISOLATION", 0.42, "DUMBBELL")
w("dumbbell-hammer-curl", "BICEPS", "PER_HAND", "ISOLATION", 0.45, "DUMBBELL")
w("incline-dumbbell-curl", "BICEPS", "PER_HAND", "ISOLATION", 0.36, "DUMBBELL")
bw("biceps-curl-resistance-band", "BICEPS", "ISOLATION")

# ── TRICEPS (기준: 케이블 푸시다운) ─────────────────────────────────────
w("cable-pushdown", "TRICEPS", "STACK", "ISOLATION", 1.00, "STACK")
w("cable-triceps-rope-pushdown", "TRICEPS", "STACK", "ISOLATION", 0.90, "STACK")
w("cable-reverse-grip-pushdown", "TRICEPS", "STACK", "ISOLATION", 0.75, "STACK")
w("cable-overhead-extension-rope", "TRICEPS", "STACK", "ISOLATION", 0.75, "STACK")
w("tricep-extension-machine", "TRICEPS", "STACK", "ISOLATION", 1.00, "STACK")
w("barbell-lying-triceps-skull-crusher", "TRICEPS", "TOTAL", "ISOLATION", 0.75, "EZ_BAR")
w("dumbbell-lying-triceps-extension", "TRICEPS", "PER_HAND", "ISOLATION", 0.28, "DUMBBELL")
w("dumbbell-standing-triceps-extension", "TRICEPS", "PER_HAND", "ISOLATION", 0.50, "DUMBBELL")
w("dumbbell-seated-bench-extension", "TRICEPS", "PER_HAND", "ISOLATION", 0.50, "DUMBBELL")
bw("overhead-extension-resistance-band-both-arms", "TRICEPS", "ISOLATION")

# ── 무릎 펴기·굽히기·종아리 ────────────────────────────────────────────
w("leg-extension-machine", "KNEE_EXT", "STACK", "ISOLATION", 1.00, "STACK")
w("lying-leg-curl-machine", "KNEE_FLEX", "STACK", "ISOLATION", 1.00, "STACK")
w("seated-leg-curl-machine", "KNEE_FLEX", "STACK", "ISOLATION", 1.05, "STACK")
bw("resistance-band-leg-curl", "KNEE_FLEX", "ISOLATION")
w("standing-calf-raise-machine", "CALF", "STACK", "ISOLATION", 1.00, "STACK")
w("seated-calf-machine", "CALF", "STACK", "ISOLATION", 0.60, "STACK")
w("dumbbell-standing-calf-raise", "CALF", "PER_HAND", "ISOLATION", 0.30, "DUMBBELL")
bw("bodyweight-standing-calf-raise", "CALF", "ISOLATION")

# ── CORE (무게 있는 코어의 기준: 케이블 크런치) ─────────────────────────
w("cable-crunch", "CORE", "STACK", "CORE", 1.00, "STACK")
w("cable-twist", "CORE", "STACK", "CORE", 0.50, "STACK", contributes=False)
w("barbell-rollout", "CORE", "TOTAL", "CORE", 1.50, "BARBELL", contributes=False)
for s in ["ab-mat-sit-up", "abdominal-crunches", "alternating-oblique-sit-ups", "decline-sit-up",
          "hanging-knee-raises", "leg-raises-straight-legs", "lying-leg-raise", "bent-knee-lying-twist",
          "russian-twist", "bird-dog", "mountain-climbers", "superman", "superman-pulls"]:
    bw(s, "CORE", "CORE")
bw("dead-bug", "CORE", "CORE", "CORE", 1)
bw("plank-on-elbows", "CORE", "CORE", "CORE", 2, unit="TIME")
bw("high-plank", "CORE", "CORE", "CORE", 2, unit="TIME")
bw("side-plank", "CORE", "CORE", "CORE", 3, unit="TIME")

# ── 컨디셔닝(횟수로 하는 전신 동작) ────────────────────────────────────
bw("burpee", "CONDITIONING", "CARDIO")
bw("jump-squats-bodyweight", "CONDITIONING", "CARDIO")
bw("jumping-jack", "CONDITIONING", "CARDIO")

# ── 플랜 밖이지만 맨몸 단계 표에 쓰는 종목 ─────────────────────────────
EXTRA = []
_rows_before = len(ROWS)
bw("chair-elevated-single-leg-glute-bridge", "HINGE", "ACCESSORY", "HIP", 2)
bw("chin-up-isometric-and-negative", "PULL_V", "ACCESSORY", "PULL_BAR", 3)
bw("band-assisted-chin-up-from-knee", "PULL_V", "ACCESSORY", "PULL_BAR", 4)
bw("hollow-hold", "CORE", "CORE", "CORE", 4, unit="TIME")
EXTRA = [r["slug"] for r in ROWS[_rows_before:]]


def main():
    cat = json.load(open(CATALOG, encoding="utf-8"))
    by_slug = {x["slug"]: x for x in cat}
    plan = [x for x in cat if x.get("isPlanEligible")]
    rows = {}
    problems = []
    for r in ROWS:
        s = r["slug"]
        if s in rows:
            problems.append(f"duplicate {s}")
        rows[s] = r
        if s not in by_slug:
            problems.append(f"not in catalog: {s}")
            continue
        if r["family"] not in FAMILIES:
            problems.append(f"{s}: family {r['family']}")
        if r["loadUnit"] not in UNITS:
            problems.append(f"{s}: unit {r['loadUnit']}")
        if r["role"] not in ROLES:
            problems.append(f"{s}: role {r['role']}")
        weighted = r["loadUnit"] not in ("NONE", "TIME")
        if weighted:
            if not (0 < r.get("ratio", 0) <= 3.5):
                problems.append(f"{s}: ratio {r.get('ratio')}")
            if r.get("ladder") not in LADDERS:
                problems.append(f"{s}: ladder {r.get('ladder')}")
        if "bwLadder" in r and r["bwLadder"] not in BW_LADDERS:
            problems.append(f"{s}: bwLadder {r['bwLadder']}")
        eq = by_slug[s]["equipment"]
        if eq == "DUMBBELL" and weighted and r["loadUnit"] != "PER_HAND" and "goblet" not in s:
            problems.append(f"{s}: dumbbell must be PER_HAND")
        if eq == "BARBELL" and r["loadUnit"] != "TOTAL":
            problems.append(f"{s}: barbell must be TOTAL")
    for x in plan:
        if x["slug"] not in rows:
            problems.append(f"plan-eligible missing: {x['slug']} ({x['movementPattern']}/{x['equipment']})")
    for s in rows:
        if s not in EXTRA and s in by_slug and not by_slug[s].get("isPlanEligible"):
            problems.append(f"not plan-eligible and not EXTRA: {s}")
    if problems:
        print("\n".join(problems), file=sys.stderr)
        sys.exit(1)
    out = {
        "version": 1,
        "note": "scripts/reco3/gen_exercise_load.py 가 만든 파일. 직접 고치지 말고 스크립트의 표를 고친다.",
        "exercises": sorted(rows.values(), key=lambda r: r["slug"]),
    }
    with open(OUT, "w", encoding="utf-8") as f:
        json.dump(out, f, ensure_ascii=False, indent=1)
        f.write("\n")
    weighted = sum(1 for r in rows.values() if r["loadUnit"] not in ("NONE", "TIME"))
    print(f"wrote {OUT}: {len(rows)} entries (plan {len(plan)}, extra {len(EXTRA)}), weighted {weighted}, "
          f"unweighted {len(rows) - weighted}")


if __name__ == "__main__":
    main()
