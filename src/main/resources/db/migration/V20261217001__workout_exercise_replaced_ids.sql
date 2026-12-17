-- 트레이너가 채팅에서 진행 중인 운동의 종목을 바꿨을 때, 그 자리에 있던 종목 id 들(쉼표로 이음, 2026-12-17).
-- 앱(2.0.4+)이 이어하기 응답에서 이 값을 보고 화면의 그 종목을 새 종목으로 바꾼다.
-- 추가만 하는 마이그레이션 — 예전 서버·앱은 이 컬럼을 모른 채 그대로 돈다.
ALTER TABLE workout_exercises ADD COLUMN replaced_exercise_ids VARCHAR(255) NULL;
