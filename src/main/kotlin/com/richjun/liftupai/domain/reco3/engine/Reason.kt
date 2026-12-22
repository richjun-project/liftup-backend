package com.richjun.liftupai.domain.reco3.engine

/**
 * 이유 문장(DESIGN 7.5). 코드 + 변수 → 언어별 틀. ko / en / ja, 그 밖의 언어는 en.
 * 숫자는 엔진이 정하고, 문장은 그 숫자를 그대로 옮길 뿐이다.
 */
object ReasonText {
    fun lang(locale: String?): String {
        val l = locale?.lowercase()?.take(2)
        return if (l == "ko" || l == "ja") l else "en"
    }

    /** 27.5 → "27.5kg", 10.0 → "10kg" */
    fun kg(x: Double): String = "${kgNumber(x)}kg"

    fun kgNumber(x: Double): String {
        val r = r2(x)
        return if (r == Math.floor(r)) r.toLong().toString() else r.toString()
    }

    fun build(code: ReasonCode, params: Map<String, String>, locale: String?): Reason =
        Reason(code, params, text(code, params, lang(locale)))

    private fun text(code: ReasonCode, p: Map<String, String>, lang: String): String {
        fun v(k: String) = p[k].orEmpty()
        val variant = p["variant"]
        val unit = when (lang) { "ko" -> if (variant?.startsWith("hold") == true) "초" else "회"; "ja" -> if (variant?.startsWith("hold") == true) "秒" else "回"; else -> if (variant?.startsWith("hold") == true) "s" else " reps" }
        if (p["assist"] == "true") assisted(code, p, lang)?.let { return it }
        return when (lang) {
            "ko" -> when (code) {
                ReasonCode.PROGRESS_REPS -> when (variant) {
                    "bw", "hold" -> "지난번 ${v("reps")}$unit 성공 → 오늘은 ${v("target")}$unit"
                    "bw_top", "hold_top" -> "가장 높은 단계까지 왔어요. 오늘도 ${v("target")}$unit 유지해요"
                    "quiet" -> "지난번 ${v("load")} × ${v("reps")}회 성공 → 같은 무게로 ${v("target")}회"
                    "top" -> "지난번 ${v("load")} × ${v("reps")}회 성공 → 가장 무거운 칸이라 ${v("target")}회로"
                    "coarse" -> "쉬웠다고 하셨지만 다음 칸이 한참 무거워요 → 같은 무게로 ${v("target")}회까지 늘려요"
                    else -> "지난번 ${v("load")} × ${v("reps")}회 성공 → 오늘은 ${v("target")}회"
                }
                ReasonCode.PROGRESS_LOAD -> when (variant) {
                    "bw_tempo" -> "${v("hi")}회까지 채웠어요 → 이번엔 3초에 걸쳐 내려가며 ${v("lo")}회부터"
                    "bw_up" -> "${v("hi")}회까지 채웠어요 → 다음 단계인 ${v("exercise")}에 도전해요"
                    "hold_up" -> "${v("hi")}초까지 버텼어요 → 다음 단계인 ${v("exercise")}에 도전해요"
                    else -> "${v("hi")}회까지 채웠어요 → ${v("load")}로 올리고 ${v("lo")}회부터"
                }
                ReasonCode.EASY_UP -> when (variant) {
                    "bw", "hold" -> "지난번에 쉬웠다고 하셔서 ${v("target")}${unit}로 늘렸어요"
                    "by_reps" -> "지난번에 ${v("reps")}회나 하셔서 ${v("load")}로 올렸어요"
                    "between" -> "지난번 ${v("prevLoad")}은 쉬웠고 더 올린 무게는 무거웠어요. 오늘은 그 사이 ${v("load")}"
                    else -> "지난번에 쉬웠다고 하셔서 ${v("load")}로 올렸어요"
                }
                ReasonCode.HARD_HOLD -> if (variant == "bw" || variant == "hold") "지난번에 힘들었으니 같은 목표로 한 번 더" else "지난번에 힘들었으니 같은 무게로 한 번 더"
                ReasonCode.RETRY -> "지난번 ${v("reps")}${unit}까지 했어요. 오늘 ${v("target")}${unit}에 다시 도전"
                ReasonCode.TOO_HEAVY_DOWN -> when (variant) {
                    "no_lower" -> "지난번에 가장 가벼운 칸도 무거웠어요 → 더 가벼운 장비나 쉬운 동작으로 바꿔 보세요"
                    "coarse" -> "지난번 무게가 무거웠어요 → 한 칸 내리면 너무 가벼워서, 같은 무게로 ${v("target")}회만 목표로 해요"
                    "unverified" -> "지난번에 적힌 ${v("record")}은 평소 무게와 차이가 커서 계산에서 뺐어요 → 오늘은 ${v("load")}. 그 무게가 맞다면 '내 무게'에 알려 주세요"
                    "tapped" -> "지난번 ${v("record")} 기록은 몇 초 만에 눌린 것이라 운동 기록으로 치지 않았어요 → 오늘은 ${v("load")}. 그 무게가 맞다면 '내 무게'에 알려 주세요"
                    "bw_down" -> "지난번 동작이 아직 어려웠어요 → 한 단계 쉬운 ${v("exercise")}부터 해요"
                    "bw_min" -> "지난번에 ${v("reps")}회까지 했어요. ${v("target")}회를 편하게 할 수 있는 더 쉬운 동작으로 바꾸거나 이 종목을 건너뛰세요"
                    "bw_tempo_off" -> "천천히 내려가기가 아직 어려웠어요 → 평소 속도로 ${v("target")}회부터"
                    else -> "지난번 무게가 무거웠어요 → ${v("load")}로 낮춰 자세부터"
                }
                ReasonCode.USER_SET -> when (variant) {
                    "working" -> "직접 알려 주신 무게예요 (${v("load")} × ${v("target")}회)"
                    "working_max" -> "알려 주신 최대 무게 ${v("prevLoad")}에서 계산했어요 (${v("load")} × ${v("target")}회)"
                    "plan_time" -> "플랜에 정해 둔 시간이에요"
                    else -> "지난번에 직접 고른 무게예요 (${v("load")} × ${v("target")}회)"
                }
                ReasonCode.RETURN_AFTER_BREAK -> when (variant) {
                    "bw", "hold" -> "${v("weeks")}주 만이라 ${v("target")}${unit}부터 가볍게 시작해요"
                    "same" -> "${v("weeks")}주 만이에요. 지난번 ${v("base")} 그대로 ${v("target")}회부터 시작해요"
                    else -> "${v("weeks")}주 만이라 ${v("pct")}% 낮춰 시작해요 (지난번 ${v("base")})"
                }
                ReasonCode.RETURN_UP -> if (variant == "partial") "지난번 무리 없이 마쳐서 ${v("load")}로 올려요 (원래 ${v("base")})" else "지난번 무리 없이 마쳐서 원래 무게로 돌아가요"
                ReasonCode.COLD_START -> when (variant) {
                    "below_swap" -> "빈 봉도 아직 무거워서 ${v("from")} 대신 ${v("exercise")}부터 해요. 첫 세트 후 알려 주세요"
                    "bw_down" -> "처음이라 한 단계 쉬운 ${v("exercise")}부터 권해요. 첫 세트 후 알려 주세요"
                    else -> "처음이라 가볍게 시작해요. 첫 세트 후 알려 주시면 바로 맞출게요"
                }
                ReasonCode.TRANSFER -> "${v("source")} 기록(${v("sourceLoad")})으로 계산했어요"
                ReasonCode.STALL_RESET -> "3번 연속 막혔어요 → 10% 낮춰 다시 쌓아 올려요"
                ReasonCode.RECOVERY_SESSION -> "최근 계속 힘드셨죠. 오늘은 세트를 줄여 회복해요"
                ReasonCode.CATCH_UP -> "${v("part")} ${v("weeks")}주 쉬었어요. ${v("exercise")} 2세트만 먼저 할게요"
            }
            "ja" -> when (code) {
                ReasonCode.PROGRESS_REPS -> when (variant) {
                    "bw", "hold" -> "前回 ${v("reps")}$unit 達成 → 今日は ${v("target")}$unit"
                    "bw_top", "hold_top" -> "いちばん上の段階まで来ました。今日も ${v("target")}$unit をキープ"
                    "quiet" -> "前回 ${v("load")} × ${v("reps")}回 達成 → 同じ重さで ${v("target")}回"
                    "top" -> "前回 ${v("load")} × ${v("reps")}回 達成 → いちばん重い設定なので ${v("target")}回に"
                    "coarse" -> "楽だったとのことですが、次の重さはかなり重くなります → 同じ重さで ${v("target")}回まで増やします"
                    else -> "前回 ${v("load")} × ${v("reps")}回 達成 → 今日は ${v("target")}回"
                }
                ReasonCode.PROGRESS_LOAD -> when (variant) {
                    "bw_tempo" -> "${v("hi")}回までできました → 今回は3秒かけて下ろしながら ${v("lo")}回から"
                    "bw_up" -> "${v("hi")}回までできました → 次の段階の${v("exercise")}に挑戦します"
                    "hold_up" -> "${v("hi")}秒までキープできました → 次の段階の${v("exercise")}に挑戦します"
                    else -> "${v("hi")}回までできました → ${v("load")}に上げて ${v("lo")}回から"
                }
                ReasonCode.EASY_UP -> when (variant) {
                    "bw", "hold" -> "前回は楽だったとのことなので ${v("target")}${unit}に増やしました"
                    "by_reps" -> "前回 ${v("reps")}回もできたので ${v("load")}に上げました"
                    "between" -> "前回 ${v("prevLoad")}は楽で、上げた重さは重すぎました。今日はその間の ${v("load")}"
                    else -> "前回は楽だったとのことなので ${v("load")}に上げました"
                }
                ReasonCode.HARD_HOLD -> if (variant == "bw" || variant == "hold") "前回はきつかったので、同じ目標でもう一度" else "前回はきつかったので、同じ重さでもう一度"
                ReasonCode.RETRY -> "前回は ${v("reps")}${unit}まででした。今日は ${v("target")}${unit}に再挑戦"
                ReasonCode.TOO_HEAVY_DOWN -> when (variant) {
                    "no_lower" -> "前回は一番軽い設定でも重すぎました → より軽い器具か簡単な種目に替えてみましょう"
                    "coarse" -> "前回は重すぎました → 一段下げると軽すぎるので、同じ重さで ${v("target")}回だけを目標に"
                    "unverified" -> "前回記録された ${v("record")} はふだんの重さと差が大きいため計算から外しました → 今日は ${v("load")}。その重さで合っていれば「マイ重量」で教えてください"
                    "tapped" -> "前回の ${v("record")} は数秒で押された記録のため、トレーニング記録として数えていません → 今日は ${v("load")}。その重さで合っていれば「マイ重量」で教えてください"
                    "bw_down" -> "前回の動きはまだ難しかったです → 一段階やさしい${v("exercise")}から"
                    "bw_min" -> "前回は${v("reps")}回まででした。${v("target")}回無理なくできるやさしい動きに替えるか、この種目をスキップしましょう"
                    "bw_tempo_off" -> "ゆっくり下ろすのはまだ難しかったです → ふつうの速さで ${v("target")}回から"
                    else -> "前回は重すぎました → ${v("load")}に下げてフォームから"
                }
                ReasonCode.USER_SET -> when (variant) {
                    "working" -> "ご自身で教えてくれた重さです (${v("load")} × ${v("target")}回)"
                    "working_max" -> "教えてくれた最大重量 ${v("prevLoad")} から計算しました (${v("load")} × ${v("target")}回)"
                    "plan_time" -> "プランで決めた時間です"
                    else -> "前回ご自身で選んだ重さです (${v("load")} × ${v("target")}回)"
                }
                ReasonCode.RETURN_AFTER_BREAK -> when (variant) {
                    "bw", "hold" -> "${v("weeks")}週間ぶりなので ${v("target")}${unit}から軽く始めます"
                    "same" -> "${v("weeks")}週間ぶりです。前回の ${v("base")} のまま ${v("target")}回から始めます"
                    else -> "${v("weeks")}週間ぶりなので ${v("pct")}% 下げて始めます (前回 ${v("base")})"
                }
                ReasonCode.RETURN_UP -> if (variant == "partial") "前回無理なく終えたので ${v("load")}に上げます (元は ${v("base")})" else "前回無理なく終えたので、元の重さに戻します"
                ReasonCode.COLD_START -> when (variant) {
                    "below_swap" -> "空のバーでもまだ重いので、${v("from")}の代わりに${v("exercise")}から始めます。1セット目のあとに教えてください"
                    "bw_down" -> "初めてなので一段階やさしい${v("exercise")}からおすすめします。1セット目のあとに教えてください"
                    else -> "初めてなので軽めに始めます。1セット目のあとに教えてくれればすぐ合わせます"
                }
                ReasonCode.TRANSFER -> "${v("source")}の記録(${v("sourceLoad")})から計算しました"
                ReasonCode.STALL_RESET -> "3回続けて伸びませんでした → 10% 下げて積み直します"
                ReasonCode.RECOVERY_SESSION -> "最近ずっときつかったですね。今日はセットを減らして回復します"
                ReasonCode.CATCH_UP -> "${v("part")}${v("weeks")}週間休んでいます。${v("exercise")}を2セットだけ先にやります"
            }
            else -> when (code) {
                ReasonCode.PROGRESS_REPS -> when (variant) {
                    "bw", "hold" -> "Last time you hit ${v("reps")}$unit → today ${v("target")}$unit"
                    "bw_top", "hold_top" -> "You're at the top step. Keep ${v("target")}$unit today"
                    "quiet" -> "Last time you hit ${v("load")} × ${v("reps")} → same weight for ${v("target")} reps"
                    "top" -> "Last time you hit ${v("load")} × ${v("reps")} → that's the heaviest setting, so ${v("target")} reps"
                    "coarse" -> "You said it was easy, but the next weight is a big jump → same weight, up to ${v("target")} reps"
                    else -> "Last time you hit ${v("load")} × ${v("reps")} → today ${v("target")} reps"
                }
                ReasonCode.PROGRESS_LOAD -> when (variant) {
                    "bw_tempo" -> "You reached ${v("hi")} reps → this time lower for 3 seconds, starting at ${v("lo")} reps"
                    "bw_up" -> "You reached ${v("hi")} reps → move up to ${v("exercise")}"
                    "hold_up" -> "You held ${v("hi")}s → move up to ${v("exercise")}"
                    else -> "You reached ${v("hi")} reps → up to ${v("load")}, starting at ${v("lo")} reps"
                }
                ReasonCode.EASY_UP -> when (variant) {
                    "bw", "hold" -> "You said last time was easy, so it's up to ${v("target")}$unit"
                    "by_reps" -> "You did ${v("reps")} reps last time, so it's up to ${v("load")}"
                    "between" -> "Last time ${v("prevLoad")} was easy and the heavier try was too much, so today is in between: ${v("load")}"
                    else -> "You said last time was easy, so it's up to ${v("load")}"
                }
                ReasonCode.HARD_HOLD -> if (variant == "bw" || variant == "hold") "Last time was hard, so the same target once more" else "Last time was hard, so the same weight once more"
                ReasonCode.RETRY -> "Last time you got ${v("reps")}$unit. Try ${v("target")}$unit again today"
                ReasonCode.TOO_HEAVY_DOWN -> when (variant) {
                    "no_lower" -> "The lightest setting was too heavy last time → try lighter equipment or an easier exercise"
                    "coarse" -> "Last time was too heavy → one step down would be too light, so same weight, aiming for just ${v("target")} reps"
                    "unverified" -> "The ${v("record")} logged last time is far from your usual weight, so we left it out → ${v("load")} today. If that weight was right, tell us in My Weights"
                    "tapped" -> "Last time's ${v("record")} was tapped through in seconds, so it doesn't count as a workout record → ${v("load")} today. If that weight was right, tell us in My Weights"
                    "bw_down" -> "That move was still too hard → start with the easier ${v("exercise")}"
                    "bw_min" -> "You did ${v("reps")} reps last time. Switch to an easier move you can do for ${v("target")} comfortable reps or skip this exercise."
                    "bw_tempo_off" -> "The slow lowering was still too hard → normal speed, starting at ${v("target")} reps"
                    else -> "Last time was too heavy → down to ${v("load")} to build your form"
                }
                ReasonCode.USER_SET -> when (variant) {
                    "working" -> "The weight you told us (${v("load")} × ${v("target")})"
                    "working_max" -> "Calculated from the max you told us, ${v("prevLoad")} (${v("load")} × ${v("target")})"
                    "plan_time" -> "The time set in your plan"
                    else -> "The weight you chose last time (${v("load")} × ${v("target")})"
                }
                ReasonCode.RETURN_AFTER_BREAK -> when (variant) {
                    "bw", "hold" -> "It's been ${v("weeks")} weeks, so start light at ${v("target")}$unit"
                    "same" -> "It's been ${v("weeks")} weeks. Same ${v("base")} as last time, starting at ${v("target")} reps"
                    else -> "It's been ${v("weeks")} weeks, so start ${v("pct")}% lighter (last time ${v("base")})"
                }
                ReasonCode.RETURN_UP -> if (variant == "partial") "Last time went fine, so up to ${v("load")} (originally ${v("base")})" else "Last time went fine, so back to your usual weight"
                ReasonCode.COLD_START -> when (variant) {
                    "below_swap" -> "The empty bar is still heavy for ${v("from")}, so start with ${v("exercise")} instead. Tell us after the first set"
                    "bw_down" -> "It's your first time, so we suggest the easier ${v("exercise")}. Tell us after the first set"
                    else -> "It's your first time, so start light. Tell us after the first set and we'll adjust right away"
                }
                ReasonCode.TRANSFER -> "Calculated from your ${v("source")} record (${v("sourceLoad")})"
                ReasonCode.STALL_RESET -> "Stuck three times in a row → down 10% to build back up"
                ReasonCode.RECOVERY_SESSION -> "It's been hard lately. Fewer sets today to recover"
                ReasonCode.CATCH_UP -> "No ${v("part")} for ${v("weeks")} weeks. Just 2 sets of ${v("exercise")} first"
            }
        }
    }

    /** 보조 머신: 숫자가 '드는 무게'가 아니라 '보조 무게'라 방향 말이 반대다. 방향 말이 없는 문장은 null(공통 문장). */
    private fun assisted(code: ReasonCode, p: Map<String, String>, lang: String): String? {
        fun v(k: String) = p[k].orEmpty()
        val variant = p["variant"]
        fun t(ko: String, ja: String, en: String) = when (lang) { "ko" -> ko; "ja" -> ja; else -> en }
        val load = v("load"); val reps = v("reps"); val target = v("target"); val lo = v("lo"); val hi = v("hi")
        val prev = v("prevLoad"); val base = v("base"); val weeks = v("weeks")
        return when (code) {
            ReasonCode.PROGRESS_REPS -> when (variant) {
                "quiet" -> t("지난번 보조 $load × ${reps}회 성공 → 같은 보조로 ${target}회", "前回 補助$load × ${reps}回 達成 → 同じ補助で ${target}回", "Last time $load assistance × $reps → same assistance for $target reps")
                "top" -> t("지난번 보조 $load × ${reps}회 성공 → 보조가 가장 적은 칸이라 ${target}회로", "前回 補助$load × ${reps}回 達成 → 補助がいちばん少ない設定なので ${target}回に", "Last time $load assistance × $reps → that's the least assistance, so $target reps")
                "coarse" -> t("쉬웠다고 하셨지만 보조를 한 칸 줄이면 한참 힘들어져요 → 같은 보조로 ${target}회까지 늘려요", "楽だったとのことですが、補助を一段減らすとかなりきつくなります → 同じ補助で ${target}回まで増やします", "You said it was easy, but one notch less assistance is a big jump → same assistance, up to $target reps")
                else -> t("지난번 보조 $load × ${reps}회 성공 → 오늘은 ${target}회", "前回 補助$load × ${reps}回 達成 → 今日は ${target}回", "Last time $load assistance × $reps → today $target reps")
            }
            ReasonCode.PROGRESS_LOAD -> t("${hi}회까지 채웠어요 → 보조를 ${load}로 줄이고 ${lo}회부터", "${hi}回までできました → 補助を${load}に減らして ${lo}回から", "You reached $hi reps → less assistance ($load), starting at $lo reps")
            ReasonCode.EASY_UP -> when (variant) {
                "by_reps" -> t("지난번에 ${reps}회나 하셔서 보조를 ${load}로 줄였어요", "前回 ${reps}回もできたので補助を${load}に減らしました", "You did $reps reps last time, so assistance is down to $load")
                "between" -> t("지난번 보조 ${prev}은 쉬웠고 더 줄인 보조는 힘들었어요. 오늘은 그 사이 $load", "前回 補助${prev}は楽で、減らした補助はきつすぎました。今日はその間の $load", "Last time $prev assistance was easy and less was too much, so today is in between: $load")
                else -> t("지난번에 쉬웠다고 하셔서 보조를 ${load}로 줄였어요", "前回は楽だったとのことなので補助を${load}に減らしました", "You said last time was easy, so assistance is down to $load")
            }
            ReasonCode.HARD_HOLD -> t("지난번에 힘들었으니 같은 보조로 한 번 더", "前回はきつかったので、同じ補助でもう一度", "Last time was hard, so the same assistance once more")
            ReasonCode.TOO_HEAVY_DOWN -> when (variant) {
                "no_lower" -> t("지난번에 보조를 가장 크게 해도 힘들었어요 → 더 쉬운 동작으로 바꿔 보세요", "前回は補助を最大にしてもきつすぎました → もっと簡単な種目に替えてみましょう", "Even the most assistance was too hard last time → try an easier exercise")
                "coarse" -> t("지난번이 힘들었어요 → 보조를 한 칸 늘리면 너무 쉬워서, 같은 보조로 ${target}회만 목표로 해요", "前回はきつすぎました → 補助を一段増やすと楽すぎるので、同じ補助で ${target}回だけを目標に", "Last time was too hard → one notch more assistance would be too easy, so same assistance, aiming for just $target reps")
                "unverified", "tapped" -> null
                else -> t("지난번이 힘들었어요 → 보조를 ${load}로 늘려 자세부터", "前回はきつすぎました → 補助を${load}に増やしてフォームから", "Last time was too hard → more assistance ($load) to build your form")
            }
            ReasonCode.USER_SET -> when (variant) {
                "working" -> t("직접 알려 주신 보조 무게예요 (보조 $load × ${target}회)", "ご自身で教えてくれた補助の重さです (補助$load × ${target}回)", "The assistance you told us ($load × $target)")
                "working_max", "plan_time" -> null
                else -> t("지난번에 직접 고른 보조 무게예요 (보조 $load × ${target}회)", "前回ご自身で選んだ補助です (補助$load × ${target}回)", "The assistance you chose last time ($load × $target)")
            }
            ReasonCode.RETURN_AFTER_BREAK -> if (variant == "same") t("${weeks}주 만이에요. 지난번 보조 $base 그대로 ${target}회부터 시작해요", "${weeks}週間ぶりです。前回の補助 $base のまま ${target}回から始めます", "It's been $weeks weeks. Same $base assistance as last time, starting at $target reps")
                else t("${weeks}주 만이라 보조를 늘려 시작해요 (지난번 보조 $base)", "${weeks}週間ぶりなので補助を増やして始めます (前回の補助 $base)", "It's been $weeks weeks, so start with more assistance (last time $base)")
            ReasonCode.RETURN_UP -> if (variant == "partial") t("지난번 무리 없이 마쳐서 보조를 ${load}로 줄여요 (원래 $base)", "前回無理なく終えたので補助を${load}に減らします (元は $base)", "Last time went fine, so assistance is down to $load (originally $base)")
                else t("지난번 무리 없이 마쳐서 원래 보조로 돌아가요", "前回無理なく終えたので、元の補助に戻します", "Last time went fine, so back to your usual assistance")
            ReasonCode.STALL_RESET -> t("3번 연속 막혔어요 → 보조를 늘려 다시 쌓아 올려요", "3回続けて伸びませんでした → 補助を増やして積み直します", "Stuck three times in a row → more assistance to build back up")
            else -> null
        }
    }

    /** 건너뛴 Day 유형의 이름. 한국어·일본어는 조사까지 붙여 준다("하체를", "下半身を"). */
    fun part(type: String, locale: String?): String {
        val t = type.uppercase()
        val key = when {
            t.contains("LOWER") || t.contains("LEG") -> "lower"
            t.contains("UPPER") -> "upper"
            t.contains("PUSH") -> "push"
            t.contains("PULL") -> "pull"
            else -> "other"
        }
        return when (lang(locale)) {
            "ko" -> when (key) { "lower" -> "하체를"; "upper" -> "상체를"; "push" -> "밀기 운동을"; "pull" -> "당기기 운동을"; else -> "이 부위를" }
            "ja" -> when (key) { "lower" -> "下半身を"; "upper" -> "上半身を"; "push" -> "プッシュ種目を"; "pull" -> "プル種目を"; else -> "この部位を" }
            else -> when (key) { "lower" -> "lower-body work"; "upper" -> "upper-body work"; "push" -> "push work"; "pull" -> "pull work"; else -> "work on this area" }
        }
    }

    fun day(code: DayReasonCode, locale: String?, day: String = "", other: String = ""): DayReason {
        val text = when (lang(locale)) {
            "ko" -> when (code) {
                DayReasonCode.NO_PLAN -> "아직 플랜이 없어요"
                DayReasonCode.FIRST_DAY -> "첫 운동이에요. ${day}부터 시작해요"
                DayReasonCode.NEXT_IN_ROTATION -> "지난번 $other 다음 순서예요"
                DayReasonCode.RECOVERY_48H -> "$other 근육은 어제 썼어요. 오늘은 $day 먼저 해요"
                DayReasonCode.USER_PICK -> "직접 고른 날이에요"
            }
            "ja" -> when (code) {
                DayReasonCode.NO_PLAN -> "まだプランがありません"
                DayReasonCode.FIRST_DAY -> "最初のトレーニングです。${day}から始めます"
                DayReasonCode.NEXT_IN_ROTATION -> "前回の${other}の次の順番です"
                DayReasonCode.RECOVERY_48H -> "${other}の筋肉は昨日使いました。今日は${day}を先にやります"
                DayReasonCode.USER_PICK -> "ご自身で選んだ日です"
            }
            else -> when (code) {
                DayReasonCode.NO_PLAN -> "No plan yet"
                DayReasonCode.FIRST_DAY -> "Your first workout. Start with $day"
                DayReasonCode.NEXT_IN_ROTATION -> "Next in line after $other"
                DayReasonCode.RECOVERY_48H -> "You trained the $other muscles yesterday. $day comes first today"
                DayReasonCode.USER_PICK -> "The day you picked"
            }
        }
        return DayReason(code, text)
    }
}
