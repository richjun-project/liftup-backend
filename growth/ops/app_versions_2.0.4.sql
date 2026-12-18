-- 2.0.4(87) 업데이트 권장 행(2026-12-18 매일 루프). 두 스토어 공개 확인(play.google.com 2.0.4 · iTunes lookup KR/JP/US 2.0.4, 12-17 19:49 UTC).
-- 이유: 유일한 유료 사용자 524 가 2.0.2 에 머물러 '운동 중 채팅으로 바꾼 종목이 화면에 반영·하던 운동 이어 열기'(2.0.3·2.0.4)를 못 받는다.
-- iOS 행은 최신 활성 iOS 행(id 29)의 features(체험 필수 스위치)를 그대로 옮긴다. 되돌리기 = 그 행 is_active=0.
INSERT INTO app_versions (version, version_code, platform, minimum_version, minimum_version_code, force_update, update_url, release_notes, is_active, release_date, created_at, updated_at, maintenance_mode, recommend_update, features)
SELECT '2.0.4', 87, 'ANDROID', '1.1.28', 44, b'0', 'https://play.google.com/store/apps/details?id=com.richjun.liftupai',
  '{"ko":"운동 중에 트레이너에게 종목을 바꿔 달라고 하면 하던 운동 화면에서도 바로 바뀌어요. 다친 부위에 부담이 갈 수 있는 종목에는 주의 표시가 붙어요","en":"Ask your trainer to swap an exercise mid-workout and it changes on your workout screen too. Exercises that may strain an injured area are now marked","ja":"トレーニング中にトレーナーへ種目の変更を頼むと、進行中の画面もすぐ切り替わります。痛めた部位に負担がかかりやすい種目には注意表示が付きます"}',
  b'1', UTC_TIMESTAMP(), UTC_TIMESTAMP(), UTC_TIMESTAMP(), b'0', b'1', NULL
FROM DUAL WHERE NOT EXISTS (SELECT 1 FROM app_versions WHERE version_code=87 AND platform='ANDROID');
INSERT INTO app_versions (version, version_code, platform, minimum_version, minimum_version_code, force_update, update_url, release_notes, is_active, release_date, created_at, updated_at, maintenance_mode, recommend_update, features)
SELECT '2.0.4', 87, 'IOS', '1.1.28', 44, b'0', 'https://apps.apple.com/app/id6752910787',
  (SELECT release_notes FROM (SELECT release_notes FROM app_versions WHERE version_code=87 AND platform='ANDROID') r),
  b'1', UTC_TIMESTAMP(), UTC_TIMESTAMP(), UTC_TIMESTAMP(), b'0', b'1',
  (SELECT features FROM (SELECT features FROM app_versions WHERE platform='IOS' AND is_active=b'1' ORDER BY version_code DESC LIMIT 1) f)
FROM DUAL WHERE NOT EXISTS (SELECT 1 FROM app_versions WHERE version_code=87 AND platform='IOS');
SELECT id, platform, version, version_code, CAST(recommend_update AS UNSIGNED) rec, CAST(is_active AS UNSIGNED) act, features FROM app_versions ORDER BY id DESC LIMIT 4;
