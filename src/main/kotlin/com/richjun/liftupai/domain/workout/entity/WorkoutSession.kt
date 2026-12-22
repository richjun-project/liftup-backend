package com.richjun.liftupai.domain.workout.entity

import com.richjun.liftupai.domain.auth.entity.User
import jakarta.persistence.*
import java.time.LocalDateTime

@Entity
@Table(name = "workout_sessions")
data class WorkoutSession(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long = 0,

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id", nullable = false)
    val user: User,

    @Column(nullable = false)
    var startTime: LocalDateTime = LocalDateTime.now(),

    @Column
    var endTime: LocalDateTime? = null,

    @Column
    var duration: Int? = null,  // 분 단위

    @Column
    var totalVolume: Double? = null,  // kg

    @Column
    var caloriesBurned: Int? = null,

    @Column(columnDefinition = "TEXT")
    var notes: String? = null,

    @Enumerated(EnumType.STRING)
    @Column(length = 20)
    var status: SessionStatus = SessionStatus.IN_PROGRESS,

    @Column
    var name: String? = null,

    @Column
    var isActive: Boolean = true,

    @Enumerated(EnumType.STRING)
    @Column(length = 20)
    var workoutType: WorkoutType? = null,

    @Column
    var programDay: Int? = null,

    @Column
    var programCycle: Int? = null,

    /** 데이터 품질 표시(2026-11-14). IMPLAUSIBLE_SPEED: 사람이 할 수 없는 속도로 끝난 세션 — PR·첫 운동 판정에서 뺀다 */
    @Column(name = "data_quality", length = 30)
    var dataQuality: String? = null,

    /** 추천 v3: 이 세션이 어느 플랜의 몇 번째 Day 였는지(처방 연결 때 서버가 채움) */
    @Column(name = "plan_id")
    var planId: Long? = null,

    @Column(name = "plan_day_number")
    var planDayNumber: Int? = null,

    /** USER_FINISH(앱의 완료) / AUTO_IDLE(끝내기를 안 눌러 서버가 완료로 닫음, IdleSessionPolicy 12-07) / REOPENED(자동 종료 뒤 앱이 다시 연 상태) / EMPTY */
    @Column(name = "close_reason", length = 20)
    var closeReason: String? = null,
)