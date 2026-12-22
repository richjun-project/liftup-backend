-- "내 무게"·보충 빼기는 사용자·종목·날짜마다 한 줄. 동시에 처음 저장하면 두 줄이 생길 수 있었다(2026-12-23).
-- 이미 겹친 줄은 마지막에 쓴 것(created_at, id)만 남기고 지운 뒤 UNIQUE 를 건다. MySQL 8 과 H2(MODE=MYSQL) 둘 다에서 돈다.
DELETE FROM reco_working_weights WHERE id IN (
    SELECT id FROM (
        SELECT DISTINCT a.id FROM reco_working_weights a
        JOIN reco_working_weights b ON a.user_id = b.user_id AND a.exercise_id = b.exercise_id AND a.set_date = b.set_date
        WHERE a.created_at < b.created_at OR (a.created_at = b.created_at AND a.id < b.id)
    ) AS older
);
ALTER TABLE reco_working_weights ADD CONSTRAINT uk_reco_ww_user_ex_date UNIQUE (user_id, exercise_id, set_date);

DELETE FROM reco_catch_up_dismissals WHERE id IN (
    SELECT id FROM (
        SELECT DISTINCT a.id FROM reco_catch_up_dismissals a
        JOIN reco_catch_up_dismissals b ON a.user_id = b.user_id AND a.exercise_id = b.exercise_id AND a.dismissed_date = b.dismissed_date
        WHERE a.created_at < b.created_at OR (a.created_at = b.created_at AND a.id < b.id)
    ) AS older
);
ALTER TABLE reco_catch_up_dismissals ADD CONSTRAINT uk_reco_dismiss_user_ex_date UNIQUE (user_id, exercise_id, dismissed_date);
