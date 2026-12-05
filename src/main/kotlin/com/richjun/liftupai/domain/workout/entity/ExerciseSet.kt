package com.richjun.liftupai.domain.workout.entity

import jakarta.persistence.*
import java.time.LocalDateTime

@Entity
@Table(name = "exercise_sets")
data class ExerciseSet(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long = 0,

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "workout_exercise_id", nullable = false)
    val workoutExercise: WorkoutExercise,

    @Column(nullable = false)
    val setNumber: Int,

    @Column(nullable = false)
    val weight: Double,  // kg

    @Column(nullable = false)
    val reps: Int,

    @Column
    val restTime: Int? = null,  // 초 단위

    @Column
    val rpe: Int? = null,  // Rate of Perceived Exertion (1-10)

    @Column
    val completed: Boolean = false,

    @Column
    val completedAt: LocalDateTime? = null,

    /** 추천 v3: 저장 때 연결된 처방의 무게·횟수와, 완료 무게가 처방과 달랐는지(서버가 채움). v2 는 읽지 않는다 */
    @Column(name = "prescribed_weight")
    var prescribedWeight: Double? = null,

    @Column(name = "prescribed_reps")
    var prescribedReps: Int? = null,

    @Column(name = "edited")
    var edited: Boolean? = null,

    /** 나중을 위해(남은 횟수). 지금은 비워 둔다 */
    @Column(name = "rir")
    var rir: Double? = null,
)