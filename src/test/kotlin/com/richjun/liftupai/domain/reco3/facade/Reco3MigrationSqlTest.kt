package com.richjun.liftupai.domain.reco3.facade

import com.richjun.liftupai.domain.workout.entity.ExerciseSet
import com.richjun.liftupai.domain.workout.entity.UserWorkoutPlan
import com.richjun.liftupai.domain.workout.entity.WorkoutExercise
import com.richjun.liftupai.domain.workout.entity.WorkoutSession
import jakarta.persistence.Column
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.sql.Connection
import java.sql.DriverManager
import kotlin.reflect.KClass
import kotlin.reflect.full.primaryConstructor

/**
 * Flyway 마이그레이션 V20261205001 을 H2(MODE=MYSQL)에서 실제로 돌려 본다(테스트 컨텍스트는 ddl-auto 라 마이그레이션을 안 돈다).
 * 운영은 ddl-auto=validate — 새 엔티티의 모든 컬럼과 null 허용이 마이그레이션과 맞아야 배포 때 서버가 뜬다.
 * 추가만 하는 마이그레이션인지(기존 컬럼 변경·삭제 없음)도 본다.
 */
class Reco3MigrationSqlTest {
    private val sql = requireNotNull(javaClass.classLoader.getResource("db/migration/V20261205001__reco3_engine_storage.sql")) { "migration missing" }.readText()

    private fun statements(): List<String> =
        sql.lines().joinToString("\n") { it.substringBefore("--") }.split(';').map { it.trim().replace(Regex("\\s+"), " ") }.filter { it.isNotEmpty() }

    private fun <T> migrated(block: (Connection) -> T): T =
        DriverManager.getConnection("jdbc:h2:mem:reco3mig${System.nanoTime()};MODE=MYSQL", "sa", "").use { c ->
            c.createStatement().use { st ->
                for (t in listOf("workout_exercises", "exercise_sets", "workout_sessions", "user_workout_plans")) {
                    st.execute("CREATE TABLE $t (id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY)")
                }
                statements().forEach { st.execute(it) }
            }
            block(c)
        }

    /** 컬럼 이름(소문자) → null 허용 */
    private fun columns(c: Connection, table: String): Map<String, Boolean> =
        c.prepareStatement("select lower(column_name), is_nullable from information_schema.columns where lower(table_name) = ?").use { ps ->
            ps.setString(1, table)
            ps.executeQuery().use { rs -> buildMap { while (rs.next()) put(rs.getString(1), rs.getString(2) == "YES") } }
        }

    private fun columnName(type: KClass<*>, property: String): String =
        type.java.getDeclaredField(property).getAnnotation(Column::class.java)?.name?.takeIf { it.isNotEmpty() } ?: property

    /** 엔티티 생성자 프로퍼티 → (컬럼 이름, Kotlin 에서 null 가능) */
    private fun entityColumns(type: KClass<*>): Map<String, Boolean> =
        requireNotNull(type.primaryConstructor).parameters.associate { p -> columnName(type, p.name!!) to p.type.isMarkedNullable }

    @Test
    fun `migration runs on H2 in MySQL mode and only adds`() {
        val add = listOf(
            Regex("^CREATE TABLE IF NOT EXISTS reco_\\w+ \\(.*\\)$"),
            Regex("^CREATE INDEX idx_reco_\\w+ ON reco_\\w+ \\([\\w, ]+\\)$"),
            Regex("^ALTER TABLE \\w+ ADD COLUMN \\w+ [A-Z]+(\\(\\d+\\))? NULL$"),
        )
        val stmts = statements()
        assertTrue(stmts.size >= 20, "문장 수: ${stmts.size}")
        stmts.forEach { s -> assertTrue(add.any { it.matches(s) }, "추가가 아닌 문장: $s") }
        migrated { c -> assertTrue(columns(c, "reco_prescriptions").isNotEmpty()) }
    }

    @Test
    fun `new tables match the entities column for column, including nullability`() = migrated { c ->
        for ((table, type) in listOf(
            "reco_prescriptions" to RecoPrescription::class,
            "reco_working_weights" to RecoWorkingWeight::class,
            "reco_catch_up_dismissals" to RecoCatchUpDismissal::class,
            "reco_feedback" to RecoFeedback::class,
        )) {
            val db = columns(c, table)
            val entity = entityColumns(type)
            assertEquals(entity.keys.sorted(), db.keys.sorted(), "$table 컬럼")
            for ((col, nullable) in entity) assertEquals(nullable, db[col], "$table.$col null 허용(엔티티 ${if (nullable) "nullable" else "non-null"})")
        }
    }

    @Test
    fun `columns added to existing tables exist and are nullable for old rows`() = migrated { c ->
        val added = mapOf(
            WorkoutExercise::class to ("workout_exercises" to listOf("prescriptionId", "effort", "firstSetEffort", "effortAt")),
            ExerciseSet::class to ("exercise_sets" to listOf("prescribedWeight", "prescribedReps", "edited", "rir")),
            WorkoutSession::class to ("workout_sessions" to listOf("planId", "planDayNumber", "closeReason")),
            UserWorkoutPlan::class to ("user_workout_plans" to listOf("currentDaySetAt")),
        )
        for ((type, spec) in added) {
            val (table, props) = spec
            val db = columns(c, table)
            for (p in props) {
                val col = columnName(type, p)
                assertEquals(true, db[col], "$table.$col 가 null 허용 컬럼으로 있어야 한다(기존 행·v2 경로)")
            }
            assertEquals(props.size + 1, db.size, "$table 에 예상 밖 컬럼: ${db.keys}")
        }
    }

    @Test
    fun `one-row-per-day migration removes older duplicates and then forbids them`() = migrated { c ->
        val dedupe = requireNotNull(javaClass.classLoader.getResource("db/migration/V20261223101__reco3_one_row_per_day.sql")).readText()
        c.createStatement().use { st ->
            fun insert(user: Int, load: Int, at: String) = st.execute(
                "INSERT INTO reco_working_weights (user_id, exercise_id, load_kg, reps, set_date, created_at) VALUES ($user, 1, $load, 8, '2026-12-23', '$at')"
            )
            insert(1, 40, "2026-12-23 01:00:00"); insert(1, 60, "2026-12-23 01:00:01"); insert(1, 50, "2026-12-23 01:00:00")
            insert(2, 40, "2026-12-23 01:00:00"); insert(2, 60, "2026-12-23 01:00:00")
            repeat(2) { st.execute("INSERT INTO reco_catch_up_dismissals (user_id, exercise_id, dismissed_date, created_at) VALUES (1, 1, '2026-12-23', '2026-12-23 01:00:00')") }

            dedupe.lines().joinToString("\n") { it.substringBefore("--") }.split(';').filter { it.isNotBlank() }.forEach { st.execute(it) }

            st.executeQuery("select load_kg from reco_working_weights order by user_id").use { rs ->
                assertEquals(listOf(60.0, 60.0), buildList { while (rs.next()) add(rs.getDouble(1)) })
            }
            st.executeQuery("select count(*) from reco_catch_up_dismissals").use { rs -> rs.next(); assertEquals(1, rs.getInt(1)) }
            org.junit.jupiter.api.Assertions.assertThrows(java.sql.SQLException::class.java) { insert(1, 70, "2026-12-23 02:00:00") }
        }
    }
}
