package com.richjun.liftupai.domain.reco3.facade

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * 서버가 내보낸 처방 한 줄(V20261205001, DESIGN 6.2). 같은 사용자·종목·날짜에 같은 값이면 새로 쓰지 않고 재사용한다.
 * shadow=true 는 비교용 기록 — 엔진 입력(IssuedRx)으로 쓰지 않고 세션에 연결하지도 않는다.
 */
@Entity
@Table(name = "reco_prescriptions")
class RecoPrescription(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long = 0,
    @Column(name = "user_id", nullable = false) val userId: Long,
    @Column(name = "exercise_id", nullable = false) val exerciseId: Long,
    @Column(name = "issued_at", nullable = false) val issuedAt: LocalDateTime,
    @Column(name = "issued_date", nullable = false) val issuedDate: LocalDate,
    @Column(name = "plan_id") val planId: Long? = null,
    @Column(name = "plan_day_number") val planDayNumber: Int? = null,
    @Column(name = "session_id") var sessionId: Long? = null,
    @Column(name = "engine_version", nullable = false, length = 20) val engineVersion: String,
    @Column(name = "load_kg") val loadKg: Double? = null,
    @Column(name = "load_unit", nullable = false, length = 10) val loadUnit: String,
    @Column(name = "target_reps", nullable = false) val targetReps: Int,
    @Column(name = "rep_lo", nullable = false) val repLo: Int,
    @Column(name = "rep_hi", nullable = false) val repHi: Int,
    @Column(name = "target_seconds") val targetSeconds: Int? = null,
    @Column(name = "sets", nullable = false) val sets: Int,
    @Column(name = "rest_seconds", nullable = false) val restSeconds: Int,
    @Column(name = "rir_target") val rirTarget: Double? = null,
    @Column(name = "reason_code", nullable = false, length = 30) val reasonCode: String,
    @Column(name = "reason_params", columnDefinition = "TEXT") val reasonParams: String? = null,
    @Column(name = "base_load_kg") val baseLoadKg: Double? = null,
    @Column(name = "est_e1rm") val estE1rm: Double? = null,
    @Column(name = "confidence") val confidence: Double? = null,
    @Column(name = "adjust_easy_kg") val adjustEasyKg: Double? = null,
    @Column(name = "adjust_hard_kg") val adjustHardKg: Double? = null,
    @Column(name = "ask_first_set", nullable = false) val askFirstSet: Boolean = false,
    @Column(name = "tempo", nullable = false) val tempo: Boolean = false,
    @Column(name = "catch_up", nullable = false) val catchUp: Boolean = false,
    @Column(name = "shadow", nullable = false) val shadow: Boolean = false,
)

/** "내 무게" — 사용자가 직접 알려 준 무게(앱 화면·채팅). 사용자·종목·날짜마다 한 줄(같은 날 다시 고치면 덮어쓴다). */
@Entity
@Table(name = "reco_working_weights", uniqueConstraints = [UniqueConstraint(name = "uk_reco_ww_user_ex_date", columnNames = ["user_id", "exercise_id", "set_date"])])
class RecoWorkingWeight(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long = 0,
    @Column(name = "user_id", nullable = false) val userId: Long,
    @Column(name = "exercise_id", nullable = false) val exerciseId: Long,
    @Column(name = "load_kg", nullable = false) var loadKg: Double,
    @Column(name = "reps", nullable = false) var reps: Int,
    @Column(name = "set_date", nullable = false) val setDate: LocalDate,
    @Column(name = "created_at", nullable = false) var createdAt: LocalDateTime,
)

/** 건너뛴 Day 보충 종목을 뺀 기록(사용자 시간대 날짜, 하루 한 줄). */
@Entity
@Table(name = "reco_catch_up_dismissals", uniqueConstraints = [UniqueConstraint(name = "uk_reco_dismiss_user_ex_date", columnNames = ["user_id", "exercise_id", "dismissed_date"])])
class RecoCatchUpDismissal(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long = 0,
    @Column(name = "user_id", nullable = false) val userId: Long,
    @Column(name = "exercise_id", nullable = false) val exerciseId: Long,
    @Column(name = "dismissed_date", nullable = false) val dismissedDate: LocalDate,
    @Column(name = "created_at", nullable = false) val createdAt: LocalDateTime,
)

/** 피드백 요청 원본. 세션의 종목 행에 반영했으면 applied=true, 아직이면 다음 세션 저장 때 반영한다. */
@Entity
@Table(name = "reco_feedback")
class RecoFeedback(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long = 0,
    @Column(name = "user_id", nullable = false) val userId: Long,
    @Column(name = "session_id") var sessionId: Long? = null,
    @Column(name = "exercise_id", nullable = false) val exerciseId: Long,
    /** 1 쉬움 / 2 적당 / 3 힘듦 */
    @Column(name = "effort", nullable = false) val effort: Int,
    /** FIRST_SET / EXERCISE */
    @Column(name = "stage", nullable = false, length = 12) val stage: String,
    @Column(name = "prescription_id") val prescriptionId: Long? = null,
    @Column(name = "created_at", nullable = false) val createdAt: LocalDateTime,
    @Column(name = "applied", nullable = false) var applied: Boolean = false,
)
