package com.richjun.liftupai.domain.reco3.facade

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.LocalDate
import java.time.LocalDateTime

interface RecoPrescriptionRepository : JpaRepository<RecoPrescription, Long> {
    fun findByUserIdAndIssuedDateAndShadow(userId: Long, issuedDate: LocalDate, shadow: Boolean): List<RecoPrescription>

    /** 세션 저장 때 연결할 후보: 그 사용자·종목들의 실제(shadow 아님) 처방 중 시간 창 안의 것 */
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
    fun findByUserIdAndAppliedFalseAndCreatedAtGreaterThanEqualOrderByCreatedAtAsc(userId: Long, from: LocalDateTime): List<RecoFeedback>
}
