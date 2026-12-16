-- Play 월·연 요금제는 지금까지 선불(prepaid)만 팔았는데(Play Console 기본 요금제 monthly·yearly) 웹훅이 자동 갱신으로 저장했다.
-- 살아 있는 Play 구독의 표시만 바로잡는다 — 만료 하루 전 알림(prepaid_ending)이 이 값을 본다. 이용 권한·만료일은 그대로다.
UPDATE subscriptions SET auto_renew = 0 WHERE store = 'PLAY_STORE' AND status = 'ACTIVE' AND auto_renew = 1;
