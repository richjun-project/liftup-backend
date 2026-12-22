package com.richjun.liftupai.domain.reco3.engine

import java.time.LocalDate

/** 엔진 버전. 처방 기록(reco_prescriptions.engine_version)과 응답의 engine_version 에 그대로 쓴다. */
const val RECO3_ENGINE_VERSION = "3.0.0"

// ── 종목 속성 ─────────────────────────────────────────────────────────

/** 무게 표기 기준. PER_HAND = 한 손, STACK = 핀, ASSIST = 보조 무게(클수록 쉬움), NONE = 무게 없음, TIME = 초. */
enum class LoadUnit { TOTAL, PER_HAND, STACK, ASSIST, NONE, TIME }

enum class Role { MAIN, ACCESSORY, ISOLATION, CORE, CARDIO }

/** 무게 칸 종류. PLATE = 원판을 끼우는 머신(레그프레스·핵스쿼트·스미스). */
enum class LadderKind { BARBELL, EZ_BAR, DUMBBELL, KETTLEBELL, STACK, PLATE, ASSIST }

/** 근력 계열 14개 + 무게를 다루지 않는 두 묶음(CONDITIONING, MOBILITY). */
enum class Family(val lower: Boolean, val strength: Boolean) {
    PUSH_H(false, true), PUSH_V(false, true), PULL_V(false, true), PULL_H(false, true),
    SQUAT(true, true), HINGE(true, true), CHEST_FLY(false, true), DELT_RAISE(false, true),
    BICEPS(false, true), TRICEPS(false, true), KNEE_EXT(true, true), KNEE_FLEX(true, true),
    CALF(true, true), CORE(false, true),
    CONDITIONING(false, false), MOBILITY(false, false),
    ;

    /** 밀기·당기기·스쿼트·힌지(여러 관절 운동 계열) */
    val compound: Boolean get() = ordinal <= HINGE.ordinal
}

/** 맨몸 단계 계열(DESIGN 4.8). */
enum class BwLadder { PUSH, SQUAT, HIP, PULL_BAR, PULL_NOBAR, CORE }

data class LoadProfile(
    val slug: String,
    val family: Family,
    val loadUnit: LoadUnit,
    val role: Role,
    /** 계열 기준 종목 대비 e1RM 비율. 무게 없는 종목은 null. */
    val ratio: Double? = null,
    val ladder: LadderKind? = null,
    val bwLadder: BwLadder? = null,
    val bwRank: Int? = null,
    /** false 면 계열에서 빌려 오기만 하고 계열 추정에는 보태지 않는다(비율이 불확실한 종목). */
    val contributes: Boolean = true,
    /** exercise-load.json 에 직접 적힌 종목이면 true, 패턴·장비로 자동 결정됐으면 false. */
    val explicit: Boolean = true,
) {
    val weighted: Boolean get() = loadUnit != LoadUnit.NONE && loadUnit != LoadUnit.TIME
}

// ── 입력 ──────────────────────────────────────────────────────────────

enum class Sex { MALE, FEMALE, OTHER }
enum class Level { BEGINNER, NOVICE, INTERMEDIATE, ADVANCED, EXPERT }
enum class Goal { MUSCLE, GENERAL, STRENGTH, FAT_LOSS, ENDURANCE }
enum class Effort { EASY, OK, HARD }
enum class SetSource { APP, CHAT_LOG }

data class ProfileSnapshot(
    val sex: Sex = Sex.MALE,
    val age: Int? = null,
    val weightKg: Double? = null,
    val heightCm: Double? = null,
    val level: Level = Level.BEGINNER,
    val goal: Goal = Goal.GENERAL,
    /** 이유 문장 언어. ko / en / ja, 그 밖은 en. */
    val locale: String = "ko",
    /** 온보딩의 맨몸 푸시업·스쿼트 최대 횟수(없으면 null). */
    val pushupMax: Int? = null,
    val squatMax: Int? = null,
)

data class TrainingContext(
    val weeklyDays: Int = 3,
    val sessionMinutes: Int = 60,
    val equipment: Set<String> = emptySet(),
    val injuries: Set<String> = emptySet(),
)

/** 종목의 식별 정보. name 은 사용자 언어 이름(이유 문장에 들어간다). */
data class ExerciseRef(
    val id: Long,
    val slug: String,
    val name: String,
    val equipment: String,
    val movementPattern: String,
    val category: String? = null,
)

data class PlanExercise(
    val exerciseId: Long,
    val order: Int,
    /** 플랜에 저장된 세트 수(Day 를 '했다'고 볼 기준에만 쓴다). */
    val sets: Int? = null,
    /** 유산소·스트레칭처럼 시간만 정하는 종목의 저장된 초. */
    val seconds: Int? = null,
)

data class PlanDay(
    val dayNumber: Int,
    val name: String,
    /** UPPER / LOWER / PUSH / PULL / LEGS / FULL_BODY 등. */
    val workoutType: String? = null,
    val exercises: List<PlanExercise>,
)

data class PlanSnapshot(val planId: Long? = null, val days: List<PlanDay>)

/** 그 세션에서 이 종목에 내보냈던 처방(reco_prescriptions 한 행). 없으면 옛 기록이거나 교체·추가한 종목. */
data class IssuedRx(
    val loadKg: Double?,
    val targetReps: Int,
    val repLo: Int,
    val repHi: Int,
    val reasonCode: ReasonCode,
    /** 엔진이 낮춰 준 처방이면 원래 무게. */
    val baseLoadKg: Double? = null,
    /** 맨몸 템포 단계(내려갈 때 3초)였는지. */
    val tempo: Boolean = false,
    val targetSeconds: Int? = null,
)

/**
 * 기록된 세트 하나. 세션 상태(COMPLETED/ABANDONED)는 받지 않는다 — 엔진은 completed 만 본다.
 * rx·effort·firstSetEffort 는 그 세션의 그 종목 단위 값이라 같은 종목의 세트마다 같은 값을 넣는다.
 */
data class PerformedSet(
    val sessionId: Long,
    val exerciseId: Long,
    /** 사용자 시간대 기준 날짜. */
    val date: LocalDate,
    val setNumber: Int,
    val loadKg: Double,
    val reps: Int,
    val completed: Boolean,
    /** 세트를 완료 처리한 시각(초). 없으면 가짜 탭 판정을 건너뛴다. */
    val completedAtEpochSec: Long? = null,
    val sessionStartEpochSec: Long? = null,
    /** 시간 종목의 초. 없으면 reps 를 초로 읽는다(구버전 앱). */
    val seconds: Int? = null,
    val source: SetSource = SetSource.APP,
    val planDayNumber: Int? = null,
    /** 그 세션이 속한 플랜. 다른 플랜의 Day 번호는 지금 플랜의 Day 로 치지 않는다(플랜을 바꾼 직후 회전이 어긋나던 것). */
    val planId: Long? = null,
    val rx: IssuedRx? = null,
    val effort: Effort? = null,
    val firstSetEffort: Effort? = null,
)

/**
 * "내 무게" 화면·채팅에서 사용자가 직접 알려 준 무게. 가장 센 근거.
 * savedAtEpochSec 가 있으면 같은 날의 실제 운동과 시각으로 순서를 정한다(없으면 그날 운동 뒤로 본다).
 */
data class WorkingWeight(val exerciseId: Long, val loadKg: Double, val reps: Int, val date: LocalDate, val savedAtEpochSec: Long? = null)

/** 보충 종목을 뺀 기록. */
data class CatchUpDismissal(val exerciseId: Long, val date: LocalDate)

data class EngineInput(
    /** 사용자 시간대의 오늘. */
    val today: LocalDate,
    val profile: ProfileSnapshot,
    val context: TrainingContext = TrainingContext(),
    val plan: PlanSnapshot? = null,
    /** 최근 [Evidence.HISTORY_DAYS]일의 세트(세션 상태 무관, 완료하지 않은 세트 포함). 더 오래된 것은 엔진이 버린다. */
    val history: List<PerformedSet> = emptyList(),
    val catalog: LoadCatalog,
    /** 플랜·기록에 나오는 종목과 처방을 물을 종목의 식별 정보. */
    val exercises: Map<Long, ExerciseRef> = emptyMap(),
    val workingWeights: List<WorkingWeight> = emptyList(),
    val catchUpDismissals: List<CatchUpDismissal> = emptyList(),
    /** 진행 중인 세션. 이 세션의 세트는 근거에서 빼서, 운동 도중 다시 조회해도 처방이 흔들리지 않게 한다. */
    val activeSessionId: Long? = null,
    /**
     * 부상·보유 장비 때문에 지금 할 수 없는 종목. 엔진이 스스로 넣는 종목(보충·맨몸 단계 이동·교체·채팅 변형)에서만 뺀다.
     * 저장된 플랜의 종목은 사용자가 고른 것일 수 있어 빼지 않는다(EquipmentPlanFitService 와 같은 원칙). 부상에 부담이 가면 응답의 injury_caution 으로 표시만 한다(12-17 대표 결정).
     */
    val blockedExerciseIds: Set<Long> = emptySet(),
    /** 지금 플랜에서 각 세션에 실제 발행한 Day의 총 세트 수. 연결을 모르는 옛 기록은 비워 둔다. */
    val prescribedDaySets: Map<Long, Int> = emptyMap(),
)

// ── 출력 ──────────────────────────────────────────────────────────────

enum class ReasonCode {
    PROGRESS_REPS, PROGRESS_LOAD, EASY_UP, HARD_HOLD, RETRY, TOO_HEAVY_DOWN, USER_SET,
    RETURN_AFTER_BREAK, RETURN_UP, COLD_START, TRANSFER, STALL_RESET, RECOVERY_SESSION, CATCH_UP,
}

data class Reason(val code: ReasonCode, val params: Map<String, String>, val text: String)

data class Warmup(val loadKg: Double, val reps: Int)

/** 첫 세트 확인의 두 갈래. 더 올릴/내릴 칸이 없으면 null. */
data class Adjust(val easyKg: Double?, val hardKg: Double?)

enum class SwapDirection { EASIER, HARDER }

/** 맨몸 단계 이동, 또는 가장 가벼운 칸도 무거울 때 권하는 종목. exerciseId 는 input.exercises 에 있을 때만. */
data class SwapHint(val slug: String, val exerciseId: Long?, val direction: SwapDirection)

data class ExerciseRx(
    val exerciseId: Long,
    val slug: String,
    val family: Family,
    val role: Role,
    val sets: Int,
    val targetReps: Int,
    val repLo: Int,
    val repHi: Int,
    /** 시간 종목만. 이때 targetReps 에도 같은 값을 넣어 구버전 앱이 딱 떨어지는 숫자를 보이게 한다. */
    val targetSeconds: Int?,
    /** 표기 단위 기준 무게(PER_HAND 는 한 손, ASSIST 는 보조 무게). 무게 없는 종목은 null. */
    val loadKg: Double?,
    val loadUnit: LoadUnit,
    /** 처방 주변의 실제 칸(오름차순). */
    val loadSteps: List<Double>,
    val stepDownKg: Double?,
    val stepUpKg: Double?,
    val restSeconds: Int,
    val warmups: List<Warmup>,
    val reason: Reason,
    val adjust: Adjust?,
    val askFirstSet: Boolean,
    val confidence: Double,
    val catchUp: Boolean = false,
    /** 엔진이 낮춰 준 처방이면 원래 무게(임시 감량의 기억). */
    val baseLoadKg: Double? = null,
    /** 이 종목의 추정 e1RM(표기 단위 기준, ASSIST 는 실제로 드는 무게 기준). 무게 없는 종목은 null. */
    val estE1rm: Double? = null,
    val rirTarget: Double? = null,
    val tempo: Boolean = false,
    val swap: SwapHint? = null,
    /** 계산값이 가장 가벼운 칸의 85% 미만이다(빈 봉도 무겁다) — 다른 종목을 권해야 한다. */
    val belowLadder: Boolean = false,
    /** 피드백 없이 두 번 연속 올렸다 — 세션 끝에 "지난번 올린 무게 괜찮았나요?" 를 한 번 물을 것. */
    val quietCheck: Boolean = false,
    val isCompound: Boolean = false,
    /** 빈 봉도 무거워 이 종목으로 바꿨으면 원래 플랜 종목. */
    val swappedFromExerciseId: Long? = null,
)

enum class DayReasonCode { NO_PLAN, FIRST_DAY, NEXT_IN_ROTATION, RECOVERY_48H, USER_PICK }

data class DayReason(val code: DayReasonCode, val text: String)

data class DayChoice(
    val dayNumber: Int?,
    val reason: DayReason,
    /** 줄 서기 순서로는 이 Day 였다(48시간 규칙으로 바뀌었을 때만). 한 탭으로 되돌릴 수 있게. */
    val alternativeDayNumber: Int? = null,
    /** 마지막으로 '한' Day 와 날짜. */
    val lastDoneDayNumber: Int? = null,
    val lastDoneDate: LocalDate? = null,
)

data class SessionRx(
    val engineVersion: String,
    val dayNumber: Int?,
    val dayReason: DayReason,
    val exercises: List<ExerciseRx>,
    /** 보충 종목을 넣으면서 뺀 종목. */
    val removedExerciseIds: List<Long>,
    val estimatedMinutes: Int,
)

enum class StrengthSource { HISTORY, WORKING_WEIGHT }

data class StrengthView(
    val exerciseId: Long,
    /** 엔진이 기준으로 삼는 무게와 횟수. 이상값이면 그 의심스러운 기록 자체. */
    val loadKg: Double,
    val reps: Int,
    val loadUnit: LoadUnit,
    val source: StrengthSource,
    val lastPerformedAt: LocalDate?,
    /** 같은 계열 다른 종목과 1.6배 넘게 어긋나 근거에서 뺀 기록 — "한 손 기준이 맞나요?" 확인 대상. */
    val isOutlier: Boolean,
    val e1rm: Double?,
    val confidence: Double,
    /** 한 번 튄 값이라 버린 무게가 있으면 그 무게. */
    val discardedLoadKg: Double? = null,
)
