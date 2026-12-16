-- 트레이너가 채팅에서 진행 중인 운동에 넣은 종목 표시(COACH, 2026-12-16). 앱(2.0.3+)이 이어하기 응답에서 이 행만 골라 화면에 더한다.
-- 추가만 하는 마이그레이션 — 예전 서버·앱은 이 컬럼을 모른 채 그대로 돈다.
ALTER TABLE workout_exercises ADD COLUMN added_by VARCHAR(16) NULL;
