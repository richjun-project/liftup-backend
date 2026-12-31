-- LiftUp 일일 KPI (읽기 전용 SELECT 1개, 2026-10-21). 출력: 지표 이름·d·키 를 세는 행들 → kpi_daily.sh 가 JSON 으로 묶는다.
-- DB 시각은 UTC. d=0 은 최근 24시간, d=1 은 그 전 24시간, d 0..6 은 최근 7일.
-- 실사용자: 개발자 계정(22) 제외. 매일 오는 Google 테스트 기기(Google 로그인 → 온보딩 없음)는 가입 수에서 따로 센다(signups_no_onboarding).
-- 테스트 사용자(tu): 테스트 기기 이벤트가 하나라도 있는 사용자 — Play 사전 출시 로봇·Play 심사자(Google 망 IP, 2026-10-26 서버가 표시)는
-- 온보딩·첫 세트·채팅까지 해서 실가입으로 세지고 있었다(30일 16명 중 5명). 사용자 단위 지표에서 뺀다.
-- Play 심사 계정(play.review@liftupai.net, 2026-11-22 대표가 만듦)은 스크립트로 온보딩까지 채워 실가입으로 세졌다 → 테스트로 뺀다.
WITH tu AS (SELECT DISTINCT user_id FROM app_events WHERE test_device = 1 AND user_id IS NOT NULL
            UNION SELECT id FROM users WHERE email LIKE 'play.review@%'),
ev AS (
  SELECT 'signups_all' m, FLOOR(TIMESTAMPDIFF(SECOND, u.join_date, UTC_TIMESTAMP()) / 86400) d, u.id k
    FROM users u WHERE u.id <> 22
  -- 앱 이벤트가 하나도 없는 프로필 계정은 뺀다(2026-12-05): 시뮬레이터 통합 테스트가 남긴 기기 계정(454)이
  -- 이벤트 없이 프로필만 있어 tu 로 못 걸러 '실가입'으로 세졌다. 실사용자는 온보딩에서 반드시 이벤트를 남긴다.
  UNION ALL SELECT 'signups_onboarded', FLOOR(TIMESTAMPDIFF(SECOND, u.join_date, UTC_TIMESTAMP()) / 86400), u.id
    FROM users u JOIN user_profiles p ON p.user_id = u.id WHERE u.id <> 22 AND u.id NOT IN (SELECT user_id FROM tu)
     AND EXISTS (SELECT 1 FROM app_events ev WHERE ev.user_id = u.id)
  UNION ALL SELECT CONCAT('signups_onboarded_', COALESCE(s.language, 'none')), FLOOR(TIMESTAMPDIFF(SECOND, u.join_date, UTC_TIMESTAMP()) / 86400), u.id
    FROM users u JOIN user_profiles p ON p.user_id = u.id LEFT JOIN user_settings s ON s.user_id = u.id WHERE u.id <> 22 AND u.id NOT IN (SELECT user_id FROM tu)
     AND EXISTS (SELECT 1 FROM app_events ev WHERE ev.user_id = u.id)
  -- 나이대(2026-12-14): 최근 Android 실가입 6명(426·472·491·494·514·515)이 모두 11~17세였다 — 미성년은 결제를 거의 못 한다.
  -- 매출로 이어질 수 있는 실가입을 따로 본다: adult = 만 18세 이상, minor = 18세 미만, 나이를 비운 사람은 어느 쪽에도 안 센다.
  UNION ALL SELECT IF(p.age >= 18, 'signups_onboarded_adult', 'signups_onboarded_minor'), FLOOR(TIMESTAMPDIFF(SECOND, u.join_date, UTC_TIMESTAMP()) / 86400), u.id
    FROM users u JOIN user_profiles p ON p.user_id = u.id WHERE u.id <> 22 AND u.id NOT IN (SELECT user_id FROM tu) AND p.age IS NOT NULL
     AND EXISTS (SELECT 1 FROM app_events ev WHERE ev.user_id = u.id)
  UNION ALL SELECT 'deleted_accounts', FLOOR(TIMESTAMPDIFF(SECOND, u.deleted_at, UTC_TIMESTAMP()) / 86400), u.id
    FROM users u WHERE u.deleted_at IS NOT NULL AND u.id <> 22
  -- 활성화: 처음으로 세트를 완료한 사용자(그 날짜 기준)
  UNION ALL SELECT 'first_set_users', FLOOR(TIMESTAMPDIFF(SECOND, f.first_at, UTC_TIMESTAMP()) / 86400), f.user_id
    FROM (SELECT w.user_id, MIN(COALESCE(es.completed_at, w.start_time)) first_at
            FROM workout_sessions w JOIN workout_exercises we ON we.session_id = w.id JOIN exercise_sets es ON es.workout_exercise_id = we.id
           WHERE es.completed = 1 AND w.user_id <> 22 AND w.user_id NOT IN (SELECT user_id FROM tu) GROUP BY w.user_id) f
  UNION ALL SELECT 'workouts_completed', FLOOR(TIMESTAMPDIFF(SECOND, COALESCE(w.end_time, w.start_time), UTC_TIMESTAMP()) / 86400), w.id
    FROM workout_sessions w WHERE w.status = 'COMPLETED' AND w.user_id <> 22 AND w.user_id NOT IN (SELECT user_id FROM tu)
  UNION ALL SELECT 'workout_users', FLOOR(TIMESTAMPDIFF(SECOND, w.start_time, UTC_TIMESTAMP()) / 86400), w.user_id
    FROM workout_sessions w WHERE w.user_id <> 22 AND w.user_id NOT IN (SELECT user_id FROM tu)
  UNION ALL SELECT 'chat_messages', FLOOR(TIMESTAMPDIFF(SECOND, c.timestamp, UTC_TIMESTAMP()) / 86400), c.id
    FROM chat_messages c WHERE c.message_type <> 'SYSTEM' AND COALESCE(c.user_message, '') <> '' AND c.user_id <> 22 AND c.user_id NOT IN (SELECT user_id FROM tu)
  UNION ALL SELECT 'chat_users', FLOOR(TIMESTAMPDIFF(SECOND, c.timestamp, UTC_TIMESTAMP()) / 86400), c.user_id
    FROM chat_messages c WHERE c.message_type <> 'SYSTEM' AND COALESCE(c.user_message, '') <> '' AND c.user_id <> 22 AND c.user_id NOT IN (SELECT user_id FROM tu)
  UNION ALL SELECT 'chat_agent_tool_turns', FLOOR(TIMESTAMPDIFF(SECOND, c.timestamp, UTC_TIMESTAMP()) / 86400), c.id
    FROM chat_messages c WHERE COALESCE(c.tool_trace, '') <> '' AND c.user_id <> 22 AND c.user_id NOT IN (SELECT user_id FROM tu)
  UNION ALL SELECT 'chat_errors', FLOOR(TIMESTAMPDIFF(SECOND, c.timestamp, UTC_TIMESTAMP()) / 86400), c.id
    FROM chat_messages c WHERE c.message_type <> 'SYSTEM' AND c.user_id <> 22 AND (c.status <> 'COMPLETED' OR c.error IS NOT NULL)
  UNION ALL SELECT 'meal_logs', FLOOR(TIMESTAMPDIFF(SECOND, m.timestamp, UTC_TIMESTAMP()) / 86400), m.id
    FROM meal_logs m WHERE m.user_id <> 22 AND m.user_id NOT IN (SELECT user_id FROM tu)
  UNION ALL SELECT 'coach_memories_saved', FLOOR(TIMESTAMPDIFF(SECOND, cm.created_at, UTC_TIMESTAMP()) / 86400), cm.id
    FROM coach_memories cm WHERE cm.user_id <> 22 AND cm.user_id NOT IN (SELECT user_id FROM tu)
  -- 앱 이벤트(테스트 기기 제외). app_unclean_exit·app_error = 앱 안정성(1.1.49~, 지난 실행이 화면이 떠 있는 채로 꺼짐·Dart 오류). store_ad_attribution = 서버가 RevenueCat 웹훅의 Apple Search Ads 귀속으로 남긴 행(체험·결제 이벤트마다, 2026-11-07). workout_auto_closed = 끝내기를 안 누른 운동을 서버가 3시간 뒤 완료로 닫음(2026-12-07)
  UNION ALL SELECT CONCAT('ev_', e.name), FLOOR(TIMESTAMPDIFF(SECOND, e.created_at, UTC_TIMESTAMP()) / 86400), e.user_id
    FROM app_events e WHERE COALESCE(e.user_id, 0) <> 22 AND COALESCE(e.test_device, 0) = 0
     AND e.name IN ('onboarding_start', 'onboarding_complete', 'paywall_view', 'purchase_result', 'workout_start', 'workout_complete', 'notification_permission_result', 'store_ad_attribution', 'app_unclean_exit', 'app_error', 'workout_auto_closed')
  UNION ALL SELECT 'purchase_success', FLOOR(TIMESTAMPDIFF(SECOND, e.created_at, UTC_TIMESTAMP()) / 86400), e.user_id
    FROM app_events e WHERE e.name = 'purchase_result' AND e.params LIKE '%"success"%' AND COALESCE(e.user_id, 0) <> 22
  -- 온보딩 끝 '7일 무료로 시작'(닫기 없는 결제 화면, iOS 1.1.54~·서버 스위치 onboarding_trial_required) 도달.
  -- 이 길에선 체험을 시작해야 온보딩이 끝나 실가입(user_profiles)이 생긴다 → 온보딩을 다 답한 사람은 이 값으로 센다
  UNION ALL SELECT 'paywall_required_view', FLOOR(TIMESTAMPDIFF(SECOND, e.created_at, UTC_TIMESTAMP()) / 86400), e.user_id
    FROM app_events e WHERE e.name = 'paywall_view' AND e.params LIKE '%onboarding_required%'
     AND COALESCE(e.user_id, 0) <> 22 AND COALESCE(e.test_device, 0) = 0
  -- 온보딩 끝에서 떠난 사람이 기기 알림(다음 날·사흘 뒤, 앱 1.1.61~)을 눌러 돌아옴
  UNION ALL SELECT 'onboarding_return_tap', FLOOR(TIMESTAMPDIFF(SECOND, e.created_at, UTC_TIMESTAMP()) / 86400), e.user_id
    FROM app_events e WHERE e.name = 'onboarding_start' AND e.params LIKE '%return_reminder%'
     AND COALESCE(e.user_id, 0) <> 22 AND COALESCE(e.test_device, 0) = 0
  -- 매출: 실제 결제(금액>0, 샌드박스 제외). 체험 시작은 금액 0 결제 행으로 들어온다
  UNION ALL SELECT CONCAT('paid_', ph.currency), FLOOR(TIMESTAMPDIFF(SECOND, ph.payment_date, UTC_TIMESTAMP()) / 86400), ph.id
    FROM payment_history ph WHERE ph.amount > 0 AND ph.status = 'SUCCESS' AND ph.payment_method NOT LIKE 'SANDBOX%' AND ph.user_id <> 22
  UNION ALL SELECT 'trials_started', FLOOR(TIMESTAMPDIFF(SECOND, ph.payment_date, UTC_TIMESTAMP()) / 86400), ph.id
    FROM payment_history ph WHERE ph.amount = 0 AND ph.payment_method NOT LIKE 'SANDBOX%' AND ph.user_id <> 22
  UNION ALL SELECT 'subscriptions_cancelled', FLOOR(TIMESTAMPDIFF(SECOND, s.cancelled_at, UTC_TIMESTAMP()) / 86400), s.id
    FROM subscriptions s WHERE s.cancelled_at IS NOT NULL AND s.user_id <> 22 AND s.store NOT LIKE 'SANDBOX%'
  UNION ALL SELECT 'push_sent', FLOOR(TIMESTAMPDIFF(SECOND, n.created_at, UTC_TIMESTAMP()) / 86400), n.id
    FROM notification_history n WHERE n.user_id <> 22
)
SELECT 'metric', m, SUM(d = 0), SUM(d = 1), SUM(d BETWEEN 0 AND 6), COUNT(DISTINCT CASE WHEN d = 0 THEN k END), COUNT(DISTINCT CASE WHEN d BETWEEN 0 AND 6 THEN k END), COUNT(DISTINCT CASE WHEN d BETWEEN 0 AND 29 THEN k END)
  FROM ev WHERE d BETWEEN 0 AND 29 GROUP BY m
UNION ALL
-- 현재 상태: 실제로 돈을 낸 활성 구독(최근 40일 안 결제>0), 체험 중, 프로모션, 누적 사용자, 30일 활성
SELECT 'state', 'paying_subscribers', COUNT(*), 0, 0, 0, 0, 0 FROM subscriptions s
 WHERE s.status = 'ACTIVE' AND s.user_id <> 22 AND s.store IN ('APP_STORE', 'PLAY_STORE') AND s.expiry_date > UTC_TIMESTAMP()
   AND EXISTS (SELECT 1 FROM payment_history ph WHERE ph.user_id = s.user_id AND ph.amount > 0 AND ph.payment_date > UTC_TIMESTAMP() - INTERVAL 40 DAY)
UNION ALL
SELECT 'state', 'mrr_krw_est', COALESCE(SUM(CASE ph.currency WHEN 'KRW' THEN ph.amount WHEN 'JPY' THEN ph.amount * 9.2 WHEN 'USD' THEN ph.amount * 1400 ELSE 0 END), 0), 0, 0, 0, 0, 0
  FROM payment_history ph WHERE ph.amount > 0 AND ph.status = 'SUCCESS' AND ph.payment_method NOT LIKE 'SANDBOX%' AND ph.user_id <> 22
   AND ph.payment_date > UTC_TIMESTAMP() - INTERVAL 30 DAY
UNION ALL
SELECT 'state', 'in_trial', COUNT(*), 0, 0, 0, 0, 0 FROM subscriptions s
 WHERE s.status = 'ACTIVE' AND s.user_id <> 22 AND s.store IN ('APP_STORE', 'PLAY_STORE') AND s.expiry_date > UTC_TIMESTAMP()
   AND NOT EXISTS (SELECT 1 FROM payment_history ph WHERE ph.user_id = s.user_id AND ph.amount > 0)
UNION ALL
SELECT 'state', 'in_trial_auto_renew_off', COUNT(*), 0, 0, 0, 0, 0 FROM subscriptions s
 WHERE s.status = 'ACTIVE' AND s.user_id <> 22 AND s.store IN ('APP_STORE', 'PLAY_STORE') AND s.expiry_date > UTC_TIMESTAMP() AND s.auto_renew = 0
   AND NOT EXISTS (SELECT 1 FROM payment_history ph WHERE ph.user_id = s.user_id AND ph.amount > 0)
UNION ALL
-- iOS 체험 필수 스위치(2026-12-31): 서버가 고르는 iOS 최신 행(version_code 최대)의 features — 새 행을 넣을 때 빠지면 0 으로 보인다
SELECT 'state', 'ios_trial_required', COALESCE((SELECT JSON_UNQUOTE(JSON_EXTRACT(features, '$.onboarding_trial_required')) = 'true' FROM app_versions
 WHERE platform IN ('IOS', 'ALL') AND is_active = 1 ORDER BY version_code DESC, id DESC LIMIT 1), 0), 0, 0, 0, 0, 0
UNION ALL
SELECT 'state', 'users_onboarded_total', COUNT(*), 0, 0, 0, 0, 0 FROM user_profiles p JOIN users u ON u.id = p.user_id WHERE u.deleted_at IS NULL AND u.id <> 22 AND u.id NOT IN (SELECT user_id FROM tu)
UNION ALL
SELECT 'state', 'active_users_7d', COUNT(DISTINCT a.uid), 0, 0, 0, 0, 0 FROM (
  SELECT user_id uid FROM workout_sessions WHERE start_time > UTC_TIMESTAMP() - INTERVAL 7 DAY
  UNION SELECT user_id FROM chat_messages WHERE timestamp > UTC_TIMESTAMP() - INTERVAL 7 DAY AND message_type <> 'SYSTEM' AND COALESCE(user_message, '') <> ''
  UNION SELECT user_id FROM meal_logs WHERE timestamp > UTC_TIMESTAMP() - INTERVAL 7 DAY
  -- 앱 이벤트는 온보딩을 마친 사용자만(테스트 기기는 온보딩 첫 화면 이벤트만 남긴다)
  UNION SELECT e.user_id FROM app_events e JOIN user_profiles p ON p.user_id = e.user_id WHERE e.created_at > UTC_TIMESTAMP() - INTERVAL 7 DAY AND COALESCE(e.test_device, 0) = 0) a
 WHERE a.uid IS NOT NULL AND a.uid <> 22 AND a.uid NOT IN (SELECT user_id FROM tu)
UNION ALL
SELECT 'state', 'active_users_30d', COUNT(DISTINCT a.uid), 0, 0, 0, 0, 0 FROM (
  SELECT user_id uid FROM workout_sessions WHERE start_time > UTC_TIMESTAMP() - INTERVAL 30 DAY
  UNION SELECT user_id FROM chat_messages WHERE timestamp > UTC_TIMESTAMP() - INTERVAL 30 DAY AND message_type <> 'SYSTEM' AND COALESCE(user_message, '') <> ''
  UNION SELECT user_id FROM meal_logs WHERE timestamp > UTC_TIMESTAMP() - INTERVAL 30 DAY
  -- 앱 이벤트는 온보딩을 마친 사용자만(테스트 기기는 온보딩 첫 화면 이벤트만 남긴다)
  UNION SELECT e.user_id FROM app_events e JOIN user_profiles p ON p.user_id = e.user_id WHERE e.created_at > UTC_TIMESTAMP() - INTERVAL 30 DAY AND COALESCE(e.test_device, 0) = 0) a
 WHERE a.uid IS NOT NULL AND a.uid <> 22 AND a.uid NOT IN (SELECT user_id FROM tu);
