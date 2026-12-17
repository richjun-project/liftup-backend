package com.richjun.liftupai.domain.workout.entity

import jakarta.persistence.*

@Entity
@Table(name = "workout_exercises")
data class WorkoutExercise(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long = 0,

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "session_id", nullable = false)
    val session: WorkoutSession,

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "exercise_id", nullable = false)
    val exercise: Exercise,

    /** 운동 중 사용자가 순서를 바꾸면 세션 업데이트가 이 값을 갱신한다. */
    @Column(nullable = false)
    var orderInSession: Int,

    @OneToMany(mappedBy = "workoutExercise", cascade = [CascadeType.ALL], fetch = FetchType.LAZY)
    val sets: MutableList<ExerciseSet> = mutableListOf(),

    @Column
    var totalVolume: Double? = null,  // kg

    /** 이 세션의 이 종목에 연결된 추천 v3 처방(reco_prescriptions.id). 서버가 세션 저장 때 채운다. v2 는 읽지 않는다 */
    @Column(name = "prescription_id")
    var prescriptionId: Long? = null,

    /** 종목 피드백(1 쉬움 / 2 적당 / 3 힘듦) */
    @Column(name = "effort")
    var effort: Int? = null,

    /** 첫 세트 확인 답(1 쉬움 / 2 적당 / 3 힘듦) */
    @Column(name = "first_set_effort")
    var firstSetEffort: Int? = null,

    @Column(name = "effort_at")
    var effortAt: java.time.LocalDateTime? = null,

    /** 누가 넣었나 — 트레이너가 채팅에서 진행 중인 운동에 넣은 종목만 [ADDED_BY_COACH], 나머지는 null */
    @Column(name = "added_by", length = 16)
    var addedBy: String? = null,

    /** 트레이너가 채팅에서 바꾼 종목이면 이 자리에 있던 종목 id 들(쉼표로 이음, 처음 것부터). 아니면 null */
    @Column(name = "replaced_exercise_ids", length = 255)
    var replacedExerciseIds: String? = null,
) {
    fun replacedIds(): List<Long> = replacedExerciseIds.orEmpty().split(',').mapNotNull { it.trim().toLongOrNull() }

    companion object {
        const val ADDED_BY_COACH = "COACH"
    }

    /** 완료한 세션의 미완료 세트는 추천의 실패 근거로만 쓴다. v1 기록과 진행 중 세션은 closeReason이 없다. */
    fun recordedSets(): List<ExerciseSet> = if (session.closeReason == null) sets else sets.filter { it.completed }
}
