package com.richjun.liftupai.domain.reco3.facade

import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.LocalDate
import java.time.LocalDateTime

interface RecoPrescriptionRepository : JpaRepository<RecoPrescription, Long> {
    fun findByUserIdAndIssuedDateAndShadow(userId: Long, issuedDate: LocalDate, shadow: Boolean): List<RecoPrescription>

    /** 세션 저장 때 연결할 후보: 그 사용자·종목들의 실제(shadow 아님) 처방 중 시간 창 안의 것 */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query(
        "select p from RecoPrescription p where p.userId = :userId and p.shadow = false " +
            "and p.exerciseId in :exerciseIds and p.issuedAt >= :from and p.issuedAt <= :to order by p.issuedAt asc, p.id asc"
    )
    fun findLinkCandidates(
        @Param("userId") userId: Long,
        @Param("exerciseIds") exerciseIds: Collection<Long>,
        @Param("from") from: LocalDateTime,
        @Param("to") to: LocalDateTime,
    ): List<RecoPrescription>

    @Query("select p from RecoPrescription p where p.id in :ids and p.shadow = false")
    fun findIssuedByIds(@Param("ids") ids: Collection<Long>): List<RecoPrescription>

    /** 피드백에서 처방을 먼저 연결할 때도 다른 세션이 동시에 가져갈 수 없게 한다. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from RecoPrescription p where p.id = :id and p.userId = :uid and p.exerciseId = :eid and p.shadow = false")
    fun findForFeedback(@Param("id") id: Long, @Param("uid") userId: Long, @Param("eid") exerciseId: Long): RecoPrescription?
}

interface RecoWorkingWeightRepository : JpaRepository<RecoWorkingWeight, Long> {
    @Query("select w from RecoWorkingWeight w where w.userId = :userId and w.setDate >= :from order by w.createdAt, w.id")
    fun findByUserIdAndSetDateGreaterThanEqual(@Param("userId") userId: Long, @Param("from") from: LocalDate): List<RecoWorkingWeight>
    fun findFirstByUserIdAndExerciseIdAndSetDate(userId: Long, exerciseId: Long, setDate: LocalDate): RecoWorkingWeight?

    /** 사용자·종목·날짜에 한 줄(uk_reco_ww_user_ex_date). 동시에 처음 저장해도 한 줄만 남는다. */
    @Modifying(flushAutomatically = true)
    @Query(
        value = "INSERT INTO reco_working_weights (user_id, exercise_id, load_kg, reps, set_date, created_at) " +
            "VALUES (:userId, :exerciseId, :loadKg, :reps, :setDate, :createdAt) " +
            "ON DUPLICATE KEY UPDATE load_kg = VALUES(load_kg), reps = VALUES(reps), created_at = VALUES(created_at)",
        nativeQuery = true,
    )
    fun upsert(
        @Param("userId") userId: Long,
        @Param("exerciseId") exerciseId: Long,
        @Param("loadKg") loadKg: Double,
        @Param("reps") reps: Int,
        @Param("setDate") setDate: LocalDate,
        @Param("createdAt") createdAt: LocalDateTime,
    )
}

interface RecoCatchUpDismissalRepository : JpaRepository<RecoCatchUpDismissal, Long> {
    @Query("select d from RecoCatchUpDismissal d where d.userId = :userId and d.dismissedDate >= :from order by d.createdAt, d.id")
    fun findByUserIdAndDismissedDateGreaterThanEqual(@Param("userId") userId: Long, @Param("from") from: LocalDate): List<RecoCatchUpDismissal>

    /** 이미 뺀 날이면 처음 시각을 그대로 둔다(uk_reco_dismiss_user_ex_date). */
    @Modifying(flushAutomatically = true)
    @Query(
        value = "INSERT INTO reco_catch_up_dismissals (user_id, exercise_id, dismissed_date, created_at) " +
            "VALUES (:userId, :exerciseId, :date, :createdAt) ON DUPLICATE KEY UPDATE created_at = created_at",
        nativeQuery = true,
    )
    fun insertIfAbsent(
        @Param("userId") userId: Long,
        @Param("exerciseId") exerciseId: Long,
        @Param("date") date: LocalDate,
        @Param("createdAt") createdAt: LocalDateTime,
    )
}

interface RecoFeedbackRepository : JpaRepository<RecoFeedback, Long> {
    fun findByUserIdAndAppliedFalseAndCreatedAtGreaterThanEqualOrderByCreatedAtDescIdDesc(userId: Long, from: LocalDateTime): List<RecoFeedback>
}
