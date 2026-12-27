-- 2.0.8(91) 업데이트 권장 행(2026-12-27 매일 루프). 두 스토어 공개 확인(play.google.com 2.0.8 · iTunes lookup KR 2.0.8, 12-26 16:06 UTC).
-- 이유: 2.0.8 = 12-23 전체 리뷰(다른 세션) — 운동 중 앱을 다시 열어도 하던 운동이 이어짐·구독 후 채팅 잠김·잠깐의 네트워크 오류 로그아웃.
-- 유일한 유료 사용자 524 는 Android 2.0.7(운동 중 재시작 3모양이 있었던 사람). 2.0.x 는 최신 행보다 낮으면 실행 때 한 번 창.
-- iOS 행은 최신 활성 iOS 행(id 31)의 features(체험 필수 스위치)를 그대로 옮긴다. 되돌리기 = 그 행 is_active=0.
INSERT INTO app_versions (version, version_code, platform, minimum_version, minimum_version_code, force_update, update_url, release_notes, is_active, release_date, created_at, updated_at, maintenance_mode, recommend_update, features)
SELECT '2.0.8', 91, 'ANDROID', '1.1.28', 44, b'0', 'https://play.google.com/store/apps/details?id=com.richjun.liftupai',
  '{"ko":"운동 기록을 더 꼼꼼히 지켜요 — 인터넷이 끊기거나 앱을 다시 열어도 하던 운동이 그대로 이어져요. 구독 후에도 채팅이 잠겨 있던 문제와 잠깐의 네트워크 오류에 로그아웃되던 문제도 고쳤어요","en":"Your workout is kept safe — if the connection drops or you reopen the app, you pick up right where you left off. Also fixes chat staying locked after subscribing and being logged out by a brief network error","ja":"運動記録をよりしっかり守ります — 通信が切れたりアプリを開き直しても、続きからそのまま再開できます。購読後もチャットがロックされたままになる問題と、一時的な通信エラーでログアウトされる問題も修正しました"}',
  b'1', UTC_TIMESTAMP(), UTC_TIMESTAMP(), UTC_TIMESTAMP(), b'0', b'1', NULL
FROM DUAL WHERE NOT EXISTS (SELECT 1 FROM app_versions WHERE version_code=91 AND platform='ANDROID');
INSERT INTO app_versions (version, version_code, platform, minimum_version, minimum_version_code, force_update, update_url, release_notes, is_active, release_date, created_at, updated_at, maintenance_mode, recommend_update, features)
SELECT '2.0.8', 91, 'IOS', '1.1.28', 44, b'0', 'https://apps.apple.com/app/id6752910787',
  (SELECT release_notes FROM (SELECT release_notes FROM app_versions WHERE version_code=91 AND platform='ANDROID') r),
  b'1', UTC_TIMESTAMP(), UTC_TIMESTAMP(), UTC_TIMESTAMP(), b'0', b'1',
  (SELECT features FROM (SELECT features FROM app_versions WHERE platform='IOS' AND is_active=b'1' ORDER BY version_code DESC LIMIT 1) f)
FROM DUAL WHERE NOT EXISTS (SELECT 1 FROM app_versions WHERE version_code=91 AND platform='IOS');
SELECT id, platform, version, version_code, CAST(recommend_update AS UNSIGNED) rec, CAST(is_active AS UNSIGNED) act, features FROM app_versions ORDER BY id DESC LIMIT 4;
