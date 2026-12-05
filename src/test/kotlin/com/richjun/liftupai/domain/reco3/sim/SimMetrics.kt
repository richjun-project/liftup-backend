package com.richjun.liftupai.domain.reco3.sim

/**
 * 지표 누적기. 사용자 한 명씩 따로 모으고 마지막에 합친다(병렬 실행해도 순서가 고정돼 결정적).
 * 분모(n)와 분자를 따로 두어 보고서에 같이 적는다.
 */
class Acc {
    val counts = LinkedHashMap<String, Long>()
    val samples = LinkedHashMap<String, MutableList<Double>>()
    /** 지표별 재현 예(사용자 번호·세션·종목). 지표마다 앞쪽 몇 개만. */
    val examples = LinkedHashMap<String, MutableList<String>>()

    fun inc(key: String, by: Long = 1) { counts[key] = (counts[key] ?: 0L) + by }
    fun n(key: String): Long = counts[key] ?: 0L
    fun sample(key: String, v: Double) { samples.getOrPut(key) { ArrayList() } += v }
    fun example(key: String, text: String) {
        val l = examples.getOrPut(key) { ArrayList() }
        if (l.size < MAX_EXAMPLES) l += text
    }

    fun merge(o: Acc) {
        for ((k, v) in o.counts) inc(k, v)
        for ((k, v) in o.samples) samples.getOrPut(k) { ArrayList() }.addAll(v)
        for ((k, v) in o.examples) for (e in v) example(k, e)
    }

    companion object {
        const val MAX_EXAMPLES = 12

        fun pct(xs: List<Double>, q: Double): Double {
            if (xs.isEmpty()) return Double.NaN
            val s = xs.sorted()
            val pos = q * (s.size - 1)
            val lo = kotlin.math.floor(pos).toInt()
            val hi = kotlin.math.ceil(pos).toInt()
            return s[lo] + (s[hi] - s[lo]) * (pos - lo)
        }
    }
}
