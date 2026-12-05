package com.richjun.liftupai.domain.reco3.engine

/**
 * DESIGN 9.3 재생용으로 손으로 옮겨 적은 기록(2026-07-30 ~ 12-03, 사용자 시간대 날짜).
 * 처방 기록이 없는 옛 기록이고, 완료하지 않은 세트(completed = false)와 끝에 한꺼번에 체크한 세션이 섞여 있다.
 * v2 가 깎아 내보낸 무게(10-20 의 5kg·20kg, 12-03 의 2.5kg·12.5kg)도 그대로 들어 있다.
 */
object CeoHistory {
    const val BENCH = "barbell-bench-press"
    const val ASSIST = "assisted-pull-up"
    const val SEATED_PRESS = "dumbbell-seated-shoulder-press"
    const val SEATED_ROW = "cable-seated-row"
    const val FLY = "dumbbell-fly-flat-bench"
    const val PUSHDOWN = "cable-pushdown"
    const val DB_CURL = "dumbbell-curls"
    const val EZ_CURL = "ez-barbell-curl"
    const val ROW = "barbell-bent-over-row-pronated-grip"
    const val INCLINE = "dumbbell-incline-bench-press"
    const val PULLDOWN = "cable-pulldown"
    const val ALT_PRESS = "dumbbell-alternate-shoulder-press"
    const val LATERAL = "lateral-raises-dumbbell"
    const val OH_EXT = "cable-overhead-extension-rope"
    const val CABLE_CURL = "biceps-curl-cable"

    val profile = ProfileSnapshot(sex = Sex.MALE, age = 29, weightKg = 69.0, heightCm = 172.0, level = Level.BEGINNER, goal = Goal.GENERAL, locale = "ko")

    val sets: List<PerformedSet> = Kit.history {
        session("2026-07-30", id = 58) {
            ex(BENCH, 27.5, 10, completed = false); ex(ASSIST, 35.0, 10, completed = false)
            ex(SEATED_PRESS, 20.0, 12); ex(SEATED_ROW, 25.0, 12, completed = false)
            ex(FLY, 10.0, 15); ex(PUSHDOWN, 7.5, 15, sets = 2, completed = false)
            ex(DB_CURL, 7.5, 15, completed = false); ex(EZ_CURL, 25.0, 15)
        }
        session("2026-08-02", id = 59) {
            ex(LATERAL, 10.0, 15); ex(ALT_PRESS, 7.5, 12)
            ex(ROW, 30.0, 10, repsEach = listOf(10, 100, 10)) // 100회는 오타로 들어간 기록
            ex(PULLDOWN, 20.0, 12); ex(CABLE_CURL, 10.0, 15, sets = 2); ex(OH_EXT, 10.0, 15, sets = 2); ex(INCLINE, 10.0, 10)
        }
        session("2026-08-09", id = 60) {
            ex(BENCH, 27.5, 13, completed = false); ex(SEATED_PRESS, 20.0, 14); ex(ASSIST, 35.0, 13)
            ex(SEATED_ROW, 25.0, 14, completed = false); ex(FLY, 10.0, 18, sets = 2, completed = false)
            ex(PUSHDOWN, 7.5, 18, sets = 2, completed = false); ex(EZ_CURL, 25.0, 18, sets = 1)
        }
        session("2026-08-10", id = 61) {
            ex(ROW, 30.0, 13, completed = false); ex(INCLINE, 10.0, 13, completed = false); ex(PULLDOWN, 20.0, 14, completed = false)
            ex(ALT_PRESS, 7.5, 14); ex(LATERAL, 10.0, 18, completed = false); ex(OH_EXT, 10.0, 18, sets = 2, completed = false)
            ex(CABLE_CURL, 10.0, 18, sets = 2)
        }
        session("2026-08-19", id = 63) {
            ex(BENCH, 27.5, 13, completed = false); ex(ASSIST, 35.0, 13, completed = false); ex(SEATED_PRESS, 20.0, 14)
            ex(SEATED_ROW, 25.0, 14, completed = false); ex(FLY, 10.0, 18, sets = 2, completed = false)
            ex(PUSHDOWN, 7.5, 18, sets = 2, completed = false); ex(EZ_CURL, 25.0, 18, sets = 2, completed = false)
        }
        session("2026-08-20", id = 64) {
            ex(ROW, 35.0, 13, completed = false); ex(INCLINE, 10.0, 13, sets = 2); ex(PULLDOWN, 20.0, 14, completed = false)
            ex(ALT_PRESS, 7.5, 14, completed = false); ex(LATERAL, 10.0, 18, completed = false)
            ex(OH_EXT, 10.0, 18, sets = 2, completed = false); ex(CABLE_CURL, 10.0, 18, sets = 2, completed = false)
        }
        session("2026-08-29", id = 66) {
            ex(SEATED_PRESS, 40.0, 14); ex(FLY, 10.0, 18, sets = 2); ex(BENCH, 27.5, 13)
            ex(ASSIST, 35.0, 13, completed = false); ex(SEATED_ROW, 25.0, 14, completed = false)
            ex(PUSHDOWN, 7.5, 18, sets = 2, completed = false); ex(EZ_CURL, 25.0, 18, sets = 2)
        }
        session("2026-09-05", id = 67) {
            ex(ROW, 32.5, 10, completed = false); ex(ALT_PRESS, 7.5, 12, sets = 4); ex(PULLDOWN, 20.0, 12, sets = 4); ex(INCLINE, 10.0, 10)
            ex(LATERAL, 10.0, 15, completed = false); ex(OH_EXT, 10.0, 15, sets = 2, completed = false); ex(CABLE_CURL, 10.0, 15, sets = 2, completed = false)
        }
        session("2026-09-06", id = 68) {
            ex(EZ_CURL, 27.5, 15); ex(SEATED_PRESS, 42.5, 12); ex(BENCH, 30.0, 10)
            ex(ASSIST, 37.5, 10, completed = false); ex(SEATED_ROW, 27.5, 12, completed = false)
            ex(FLY, 10.0, 15, sets = 2, completed = false); ex(PUSHDOWN, 7.5, 15, sets = 2, completed = false)
        }
        session("2026-09-13", id = 84) { // 끝에 한꺼번에 체크
            ex(BENCH, 30.0, 10, batch = true); ex(SEATED_PRESS, 42.5, 12, batch = true); ex(EZ_CURL, 27.5, 15, sets = 2, batch = true)
            ex(ASSIST, 35.0, 10, completed = false); ex(SEATED_ROW, 25.0, 12, completed = false)
            ex(FLY, 10.0, 15, sets = 2, completed = false); ex(PUSHDOWN, 7.5, 15, sets = 2, completed = false)
        }
        session("2026-10-10", id = 90) { // 2시간 반 뒤에 전부 한꺼번에 체크
            ex(BENCH, 30.0, 9, batch = true); ex(ASSIST, 35.0, 13, sets = 4, batch = true); ex(SEATED_PRESS, 42.5, 14, sets = 4, batch = true)
            ex(SEATED_ROW, 22.5, 14, sets = 4, batch = true); ex(FLY, 10.0, 14, sets = 4, batch = true)
            ex(EZ_CURL, 27.5, 14, sets = 4, batch = true); ex(PUSHDOWN, 7.5, 14, sets = 4, batch = true)
        }
        session("2026-10-11", id = 91) { ex(ROW, 27.5, 13); ex(INCLINE, 10.0, 13, sets = 4) }
        session("2026-10-12", id = 92) {
            ex(ASSIST, 35.0, 13, sets = 4); ex(SEATED_PRESS, 42.5, 14, sets = 4); ex(SEATED_ROW, 22.5, 14, sets = 4); ex(EZ_CURL, 25.0, 14, sets = 2)
        }
        session("2026-10-17", id = 94) {
            ex(ALT_PRESS, 7.5, 14, sets = 4); ex(PULLDOWN, 35.0, 14, sets = 4); ex(ROW, 27.5, 13); ex(OH_EXT, 7.5, 14, sets = 2)
        }
        session("2026-10-19", id = 97) { ex(SEATED_PRESS, 42.5, 14, sets = 4); ex(SEATED_ROW, 22.5, 14, sets = 4) }
        session("2026-10-20", id = 98) { // v2 디로드 1회차
            ex(INCLINE, 5.0, 13, sets = 2); ex(ROW, 20.0, 13, sets = 2); ex(LATERAL, 7.5, 18, sets = 2)
            ex(PULLDOWN, 20.0, 14, sets = 2); ex(CABLE_CURL, 7.5, 18, sets = 2)
        }
        session("2026-11-03", id = 102) { // 하체: 하나도 완료하지 않음
            ex("barbell-deadlift", 40.0, 13, sets = 2, completed = false); ex("dumbbell-goblet-squat", 10.0, 13, sets = 2, completed = false)
            ex("dumbbell-split-squat", 12.5, 14, sets = 2, completed = false); ex("barbell-hip-thrust", 22.5, 14, sets = 2, completed = false)
        }
        session("2026-11-28", id = 132) { // 6주 만. 중단된 세션
            ex(BENCH, 20.0, 13); ex(SEATED_ROW, 27.5, 14); ex(EZ_CURL, 30.0, 18)
            ex(SEATED_PRESS, 25.0, 14); ex(FLY, 25.0, 18, sets = 2)
            ex(ASSIST, 20.0, 13, sets = 2, completed = false); ex(PUSHDOWN, 5.0, 18, sets = 2, completed = false)
        }
        session("2026-12-03", id = 137) { // v2 디로드 2회차. 중단된 세션
            ex(ALT_PRESS, 5.0, 14, sets = 2); ex(INCLINE, 2.5, 13); ex(PULLDOWN, 12.5, 14, sets = 2)
            ex(ROW, 20.0, 13, sets = 2, completed = false); ex(LATERAL, 5.0, 18, sets = 2, completed = false)
            ex(OH_EXT, 5.0, 18, sets = 2, completed = false); ex(CABLE_CURL, 5.0, 18, sets = 2, completed = false)
        }
    }

    val sessionDates: Map<Long, java.time.LocalDate> = sets.groupBy { it.sessionId }.mapValues { it.value.first().date }

    /** 그 세션을 시작하는 시점의 입력(그 전 세션까지만 기록에 있다). */
    fun inputBefore(sessionId: Long): EngineInput {
        val date = sessionDates.getValue(sessionId)
        return EngineInput(
            today = date, profile = profile, context = TrainingContext(weeklyDays = 4, sessionMinutes = 60),
            history = sets.filter { it.date.isBefore(date) }, catalog = Kit.catalog, exercises = Kit.refs,
        )
    }

    /** 그 세션 시작 시점에 v3 가 냈을 처방. */
    fun rxAt(sessionId: Long, slug: String): ExerciseRx = Reco3.exercise(inputBefore(sessionId), Kit.id(slug))
}
