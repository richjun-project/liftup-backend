package com.richjun.liftupai.domain.reco3.engine

import com.fasterxml.jackson.databind.ObjectMapper
import java.time.LocalDate

/** 엔진 테스트 공용 도구. 실제 카탈로그 두 파일(exercise-catalog.json, exercise-load.json)을 그대로 읽는다. */
object Kit {
    private fun resource(path: String): String =
        requireNotNull(Kit::class.java.classLoader.getResourceAsStream(path)) { "missing resource $path" }.use { String(it.readBytes(), Charsets.UTF_8) }

    class CatalogRow(val ref: ExerciseRef, val planEligible: Boolean)

    /** 카탈로그 전 종목. id 는 파일 순서(1부터). 이름은 한국어 이름. */
    val rows: List<CatalogRow> = ObjectMapper().readTree(resource("catalog/exercise-catalog.json")).mapIndexed { i, n ->
        val ko = n.get("translations")?.firstOrNull { it.get("locale").asText() == "ko" }?.get("name")?.asText()
        CatalogRow(
            ExerciseRef(
                id = i + 1L, slug = n.get("slug").asText(), name = ko ?: n.get("slug").asText(),
                equipment = n.get("equipment").asText(), movementPattern = n.get("movementPattern").asText(),
                category = n.get("category")?.asText(),
            ),
            n.get("isPlanEligible")?.asBoolean() ?: false,
        )
    }
    val refs: Map<Long, ExerciseRef> = rows.associate { it.ref.id to it.ref }
    private val bySlug: Map<String, ExerciseRef> = rows.associate { it.ref.slug to it.ref }
    val catalog: LoadCatalog = LoadCatalog.fromJson(resource("catalog/exercise-load.json"))

    fun ref(slug: String): ExerciseRef = requireNotNull(bySlug[slug]) { "no such slug $slug" }
    fun id(slug: String): Long = ref(slug).id
    fun profileOf(slug: String): LoadProfile = catalog.resolve(ref(slug))
    fun d(s: String): LocalDate = LocalDate.parse(s)

    val beginnerMale = ProfileSnapshot(sex = Sex.MALE, age = 29, weightKg = 69.0, heightCm = 172.0, level = Level.BEGINNER, goal = Goal.GENERAL, locale = "ko")

    fun input(
        today: String,
        profile: ProfileSnapshot = beginnerMale,
        history: List<PerformedSet> = emptyList(),
        plan: PlanSnapshot? = null,
        workingWeights: List<WorkingWeight> = emptyList(),
        dismissals: List<CatchUpDismissal> = emptyList(),
        context: TrainingContext = TrainingContext(weeklyDays = 4, sessionMinutes = 60),
        activeSessionId: Long? = null,
    ) = EngineInput(
        today = d(today), profile = profile, context = context, plan = plan, history = history, catalog = catalog,
        exercises = refs, workingWeights = workingWeights, catchUpDismissals = dismissals, activeSessionId = activeSessionId,
    )

    fun rx(load: Double?, target: Int, lo: Int, hi: Int, code: ReasonCode = ReasonCode.PROGRESS_REPS, base: Double? = null, tempo: Boolean = false, seconds: Int? = null) =
        IssuedRx(loadKg = load, targetReps = target, repLo = lo, repHi = hi, reasonCode = code, baseLoadKg = base, tempo = tempo, targetSeconds = seconds)

    fun plan(vararg days: PlanDay) = PlanSnapshot(planId = 1, days = days.toList())

    fun day(n: Int, name: String, type: String, vararg slugs: String) =
        PlanDay(n, name, type, slugs.mapIndexed { i, s -> PlanExercise(id(s), i + 1, sets = 3) })

    /** 기록을 손으로 적는 도구. 세트 완료 시각은 세션 시작 뒤 2분 간격으로 붙는다. */
    class History {
        val sets = ArrayList<PerformedSet>()
        private var nextSession = 1L

        fun session(date: String, day: Int? = null, id: Long? = null, block: Session.() -> Unit): History {
            val sid = id ?: nextSession
            nextSession = maxOf(nextSession, sid) + 1
            Session(sid, d(date), day).block()
            return this
        }

        inner class Session(private val sid: Long, private val date: LocalDate, private val day: Int?) {
            private val start = date.toEpochDay() * 86400 + 12 * 3600
            private var clock = start

            /**
             * @param reps 세트마다 다른 횟수를 주려면 repsEach
             * @param tapped 누르기만 한 세트(1초 간격)
             * @param batch 세션을 연 지 한참 뒤에 한꺼번에 체크(약한 근거)
             */
            fun ex(
                slug: String, load: Double, reps: Int, sets: Int = 3, completed: Boolean = true, rx: IssuedRx? = null,
                effort: Effort? = null, first: Effort? = null, repsEach: List<Int>? = null, loadsEach: List<Double>? = null,
                tapped: Boolean = false, batch: Boolean = false, source: SetSource = SetSource.APP, seconds: Int? = null,
            ) {
                val n = repsEach?.size ?: loadsEach?.size ?: sets
                if (batch && clock < start + 3600) clock = start + 3600
                for (i in 0 until n) {
                    clock += if (tapped || batch) 1 else 120
                    this@History.sets += PerformedSet(
                        sessionId = sid, exerciseId = id(slug), date = date, setNumber = i + 1,
                        loadKg = loadsEach?.get(i) ?: load, reps = repsEach?.get(i) ?: reps, completed = completed,
                        completedAtEpochSec = if (completed) clock else null, sessionStartEpochSec = start,
                        seconds = seconds, source = source, planDayNumber = day, rx = rx, effort = effort, firstSetEffort = first,
                    )
                }
            }
        }
    }

    fun history(block: History.() -> Unit): List<PerformedSet> = History().apply(block).sets

    /** 처방이 그 사람 칸 위의 실제 무게이고 숫자가 실행 가능한지(G9). */
    fun assertFeasible(rx: ExerciseRx) {
        check(rx.sets in 1..5) { "${rx.slug}: sets ${rx.sets}" }
        check(rx.restSeconds in 45..180) { "${rx.slug}: rest ${rx.restSeconds}" }
        check(rx.reason.text.isNotBlank() && !rx.reason.text.contains("null")) { "${rx.slug}: reason '${rx.reason.text}'" }
        if (rx.loadUnit == LoadUnit.TIME) {
            check(rx.targetSeconds != null && rx.targetSeconds!! > 0) { "${rx.slug}: seconds" }
            check(rx.loadKg == null)
            return
        }
        check(rx.targetSeconds == null) { "${rx.slug}: seconds on a rep exercise" }
        check(rx.targetReps in 3..30) { "${rx.slug}: reps ${rx.targetReps}" }
        check(rx.repLo <= rx.targetReps && rx.targetReps <= rx.repHi) { "${rx.slug}: ${rx.repLo}..${rx.repHi} target ${rx.targetReps}" }
        if (rx.loadUnit == LoadUnit.NONE) {
            check(rx.loadKg == null && rx.loadSteps.isEmpty()) { "${rx.slug}: load on a no-load exercise" }
            return
        }
        val load = checkNotNull(rx.loadKg) { "${rx.slug}: no load" }
        check(if (rx.loadUnit == LoadUnit.ASSIST) load >= 0 else load > 0) { "${rx.slug}: load $load" }
        check(rx.loadSteps.contains(load)) { "${rx.slug}: $load not in steps ${rx.loadSteps}" }
        check(rx.loadSteps == rx.loadSteps.sorted()) { "${rx.slug}: steps not sorted" }
        rx.stepDownKg?.let { check(it < load) { "${rx.slug}: stepDown $it >= $load" } }
        rx.stepUpKg?.let { check(it > load) { "${rx.slug}: stepUp $it <= $load" } }
    }
}
