package com.richjun.liftupai.domain.reco3.engine

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * 표 보정 자료(설계 9.4 "수정 방향 → 표 보정"): 운영 기록이 있는 사람마다, 기록이 없었다면 엔진이 냈을 첫 처방(COLD_START)과
 * 그 사람이 실제로 든 무게(세션별 최고 e1RM)를 나란히 놓는다. 판정(assert) 없음 — 결과만 build/reco3/calib.tsv.
 *
 *   RECO3_CALIB_TSV=<세션별 e1RM 표> ./gradlew cleanTest test --tests '*Reco3CalibProbe'
 * 입력 열: user_id gender age weight height experience_level slug session_id d e1rm nsets(운영 조회 결과, 저장소 밖 .unlazy).
 */
class Reco3CalibProbe {
    @Test
    fun calib() {
        val path = System.getenv("RECO3_CALIB_TSV")
        assumeTrue(path != null && File(path).exists(), "RECO3_CALIB_TSV 없음 — 건너뜀")
        val lines = File(path!!).readLines().filter { it.isNotBlank() }
        val head = lines.first().split('\t')
        val rows = lines.drop(1).map { l -> head.zip(l.split('\t')).toMap() }
        val skip = (System.getenv("RECO3_CALIB_SKIP_USERS") ?: "").split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        val out = StringBuilder("user\tslug\tunit\tladder\trole\trx_load\test_e1rm\tactual_e1rm_med\tactual_e1rm_max\tsessions\n")
        for ((key, rs) in rows.filter { it["user_id"] !in skip }.groupBy { it["user_id"]!! to it["slug"]!! }) {
            val r = rs.first()
            val ref = runCatching { Kit.id(key.second) }.getOrNull() ?: continue
            val p = Kit.profileOf(key.second)
            if (!p.weighted) continue
            val profile = ProfileSnapshot(
                sex = if (r["gender"]?.lowercase() == "female") Sex.FEMALE else Sex.MALE,
                age = r["age"]?.toDoubleOrNull()?.toInt(),
                weightKg = r["weight"]?.toDoubleOrNull(),
                heightCm = r["height"]?.toDoubleOrNull(),
                level = runCatching { Level.valueOf(r["experience_level"]!!.uppercase()) }.getOrDefault(Level.BEGINNER),
                goal = Goal.GENERAL,
                locale = "ko",
            )
            val rx = Reco3.exercise(Kit.input("2026-12-08", profile = profile), ref)
            val e = rs.mapNotNull { it["e1rm"]?.toDoubleOrNull() }.sorted()
            val med = e[e.size / 2]
            out.append("${key.first}\t${key.second}\t${p.loadUnit}\t${p.ladder}\t${p.role}\t${rx.loadKg}\t${rx.estE1rm}\t${"%.1f".format(med)}\t${"%.1f".format(e.last())}\t${e.size}\n")
        }
        File("build/reco3").mkdirs()
        File("build/reco3/calib.tsv").writeText(out.toString())
    }
}
