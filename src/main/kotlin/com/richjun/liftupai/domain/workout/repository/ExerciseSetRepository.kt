package com.richjun.liftupai.domain.workout.repository

import com.richjun.liftupai.domain.workout.entity.ExerciseSet
import com.richjun.liftupai.domain.workout.entity.SessionStatus
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.stereotype.Repository
import java.time.LocalDateTime

@Repository
interface ExerciseSetRepository : JpaRepository<ExerciseSet, Long> {
    fun findByWorkoutExerciseId(workoutExerciseId: Long): List<ExerciseSet>

    /** WorkoutExercise.recordedSets와 같은 기준. 저장·이어하기·추천 엔진은 미완료까지 읽는 위 메서드를 쓴다. */
    @Query("SELECT es FROM ExerciseSet es WHERE es.workoutExercise.id = :id AND (es.completed = true OR es.workoutExercise.session.closeReason IS NULL)")
    fun findRecordedByWorkoutExerciseId(@Param("id") workoutExerciseId: Long): List<ExerciseSet>

    @Query("SELECT es FROM ExerciseSet es WHERE es.workoutExercise.id IN :workoutExerciseIds")
    fun findByWorkoutExerciseIdIn(@Param("workoutExerciseIds") workoutExerciseIds: List<Long>): List<ExerciseSet>

    @Query("""
        SELECT es FROM ExerciseSet es
        JOIN es.workoutExercise we
        JOIN we.session ws
        WHERE ws.user.id = :userId
        AND we.exercise.id = :exerciseId
        AND ws.startTime >= :since
        AND (es.completed = true OR ws.closeReason IS NULL)
        ORDER BY ws.startTime DESC
    """)
    fun findRecentByUserAndExercise(
        @Param("userId") userId: Long,
        @Param("exerciseId") exerciseId: Long,
        @Param("since") since: LocalDateTime
    ): List<ExerciseSet>

    @Query("""
        SELECT es FROM ExerciseSet es
        JOIN es.workoutExercise we
        JOIN we.session ws
        WHERE ws.user.id = :userId
        AND we.exercise.id = :exerciseId
        AND ws.startTime >= :since
        AND es.completed = true
        AND ws.status = :status
        ORDER BY ws.startTime DESC, es.setNumber ASC
    """)
    fun findCompletedSetsByUserAndExercise(
        @Param("userId") userId: Long,
        @Param("exerciseId") exerciseId: Long,
        @Param("since") since: LocalDateTime,
        @Param("status") status: SessionStatus = SessionStatus.COMPLETED
    ): List<ExerciseSet>

    /**
     * 무게 근거가 되는 세트: 완료한 세션 + [abandonedSince] 이후의 중단 세션('완료'를 안 눌렀을 뿐 실제로 한 세트).
     * 너무 빨리 눌러 넘긴 세션(data_quality 표시)은 뺀다. 최근 세션부터.
     */
    @Query("""
        SELECT es FROM ExerciseSet es
        JOIN es.workoutExercise we
        JOIN we.session ws
        WHERE ws.user.id = :userId
        AND we.exercise.id = :exerciseId
        AND ws.startTime >= :since
        AND es.completed = true
        AND ws.dataQuality IS NULL
        AND (ws.status = :completedStatus OR (ws.status = :abandonedStatus AND ws.startTime >= :abandonedSince))
        ORDER BY ws.startTime DESC, es.setNumber ASC
    """)
    fun findPerformedSetsForLoad(
        @Param("userId") userId: Long,
        @Param("exerciseId") exerciseId: Long,
        @Param("since") since: LocalDateTime,
        @Param("abandonedSince") abandonedSince: LocalDateTime,
        @Param("completedStatus") completedStatus: SessionStatus = SessionStatus.COMPLETED,
        @Param("abandonedStatus") abandonedStatus: SessionStatus = SessionStatus.ABANDONED,
    ): List<ExerciseSet>
}
