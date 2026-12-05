-- 운동 추천 v3(reco3) 저장(2026-12-05, docs/reco-v3/DESIGN.md 6.2). 추가만 하는 마이그레이션 — 기존 컬럼은 바꾸지 않는다.
-- v2 는 여기 추가한 테이블·컬럼을 읽지 않으므로, 되돌리기(RECO_ENGINE=v2)는 데이터 작업 없이 된다.
-- MySQL 8 과 테스트용 H2(MODE=MYSQL) 둘 다에서 돈다(Reco3MigrationSqlTest).

-- 서버가 내보낸 처방 한 줄. 같은 사용자·종목·날짜에 같은 값이면 새로 쓰지 않고 재사용한다.
-- shadow=1 은 비교용 기록(RECO_ENGINE=shadow) — 엔진 입력(IssuedRx)으로 쓰지 않고, 세션에 연결하지도 않는다.
CREATE TABLE IF NOT EXISTS reco_prescriptions (
    id BIGINT NOT NULL AUTO_INCREMENT,
    user_id BIGINT NOT NULL,
    exercise_id BIGINT NOT NULL,
    issued_at DATETIME(6) NOT NULL,
    issued_date DATE NOT NULL,
    plan_id BIGINT NULL,
    plan_day_number INT NULL,
    session_id BIGINT NULL,
    engine_version VARCHAR(20) NOT NULL,
    load_kg DOUBLE NULL,
    load_unit VARCHAR(10) NOT NULL,
    target_reps INT NOT NULL,
    rep_lo INT NOT NULL,
    rep_hi INT NOT NULL,
    target_seconds INT NULL,
    sets INT NOT NULL,
    rest_seconds INT NOT NULL,
    rir_target DOUBLE NULL,
    reason_code VARCHAR(30) NOT NULL,
    reason_params TEXT NULL,
    base_load_kg DOUBLE NULL,
    est_e1rm DOUBLE NULL,
    confidence DOUBLE NULL,
    adjust_easy_kg DOUBLE NULL,
    adjust_hard_kg DOUBLE NULL,
    ask_first_set TINYINT(1) NOT NULL DEFAULT 0,
    tempo TINYINT(1) NOT NULL DEFAULT 0,
    catch_up TINYINT(1) NOT NULL DEFAULT 0,
    shadow TINYINT(1) NOT NULL DEFAULT 0,
    PRIMARY KEY (id)
);
CREATE INDEX idx_reco_rx_user_date ON reco_prescriptions (user_id, issued_date);
CREATE INDEX idx_reco_rx_user_ex_issued ON reco_prescriptions (user_id, exercise_id, issued_at);

-- "내 무게"(앱 화면·채팅에서 사용자가 직접 알려 준 무게). 가장 센 근거.
CREATE TABLE IF NOT EXISTS reco_working_weights (
    id BIGINT NOT NULL AUTO_INCREMENT,
    user_id BIGINT NOT NULL,
    exercise_id BIGINT NOT NULL,
    load_kg DOUBLE NOT NULL,
    reps INT NOT NULL,
    set_date DATE NOT NULL,
    created_at DATETIME(6) NOT NULL,
    PRIMARY KEY (id)
);
CREATE INDEX idx_reco_ww_user_date ON reco_working_weights (user_id, set_date);

-- 건너뛴 Day 보충 종목을 뺀 기록(사용자 시간대 날짜, 하루 한 줄).
CREATE TABLE IF NOT EXISTS reco_catch_up_dismissals (
    id BIGINT NOT NULL AUTO_INCREMENT,
    user_id BIGINT NOT NULL,
    exercise_id BIGINT NOT NULL,
    dismissed_date DATE NOT NULL,
    created_at DATETIME(6) NOT NULL,
    PRIMARY KEY (id)
);
CREATE INDEX idx_reco_dismiss_user_date ON reco_catch_up_dismissals (user_id, dismissed_date);

-- 피드백 요청 원본. 세션·종목 행을 아직 못 찾았으면 applied=0 으로 두었다가 다음 세션 저장 때 연결한다.
CREATE TABLE IF NOT EXISTS reco_feedback (
    id BIGINT NOT NULL AUTO_INCREMENT,
    user_id BIGINT NOT NULL,
    session_id BIGINT NULL,
    exercise_id BIGINT NOT NULL,
    effort INT NOT NULL,
    stage VARCHAR(12) NOT NULL,
    prescription_id BIGINT NULL,
    created_at DATETIME(6) NOT NULL,
    applied TINYINT(1) NOT NULL DEFAULT 0,
    PRIMARY KEY (id)
);
CREATE INDEX idx_reco_feedback_user_applied ON reco_feedback (user_id, applied, created_at);

-- 세션의 종목: 연결된 처방과 피드백(1 쉬움 / 2 적당 / 3 힘듦).
ALTER TABLE workout_exercises ADD COLUMN prescription_id BIGINT NULL;
ALTER TABLE workout_exercises ADD COLUMN effort INT NULL;
ALTER TABLE workout_exercises ADD COLUMN first_set_effort INT NULL;
ALTER TABLE workout_exercises ADD COLUMN effort_at DATETIME(6) NULL;

-- 세트: 서버가 저장 때 처방과 비교해 채운다(edited = 완료 무게 ≠ 처방 무게). rir 은 나중을 위해 비워 둔다.
ALTER TABLE exercise_sets ADD COLUMN prescribed_weight DOUBLE NULL;
ALTER TABLE exercise_sets ADD COLUMN prescribed_reps INT NULL;
ALTER TABLE exercise_sets ADD COLUMN edited TINYINT(1) NULL;
ALTER TABLE exercise_sets ADD COLUMN rir DOUBLE NULL;

-- 세션: 어느 플랜의 몇 번째 Day 였는지(처방 연결 때 채움), 닫힌 이유(자동 종료는 다음 라운드 — 컬럼만).
ALTER TABLE workout_sessions ADD COLUMN plan_id BIGINT NULL;
ALTER TABLE workout_sessions ADD COLUMN plan_day_number INT NULL;
ALTER TABLE workout_sessions ADD COLUMN close_reason VARCHAR(20) NULL;

-- 사용자가 오늘 할 Day 를 직접 고른 시각 — v3 는 이 시각 뒤에 운동이 없으면 고른 Day 를, 있으면 회전 순서를 따른다.
ALTER TABLE user_workout_plans ADD COLUMN current_day_set_at DATETIME(6) NULL;
