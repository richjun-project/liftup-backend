package com.richjun.liftupai.domain.reco3.facade

import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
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
    fun findByUserIdAndSetDateGreaterThanEqual(userId: Long, from: LocalDate): List<RecoWorkingWeight>
    fun findFirstByUserIdAndExerciseIdAndSetDate(userId: Long, exerciseId: Long, setDate: LocalDate): RecoWorkingWeight?
}

interface RecoCatchUpDismissalRepository : JpaRepository<RecoCatchUpDismissal, Long> {
    fun findByUserIdAndDismissedDateGreaterThanEqual(userId: Long, from: LocalDate): List<RecoCatchUpDismissal>
    fun existsByUserIdAndExerciseIdAndDismissedDate(userId: Long, exerciseId: Long, dismissedDate: LocalDate): Boolean
}

interface RecoFeedbackRepository : JpaRepository<RecoFeedback, Long> {
    fun findByUserIdAndAppliedFalseAndCreatedAtGreaterThanEqualOrderByCreatedAtDescIdDesc(userId: Long, from: LocalDateTime): List<RecoFeedback>
}
