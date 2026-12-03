# 2차 새 스토어 현지화 10개 언어(2026-12-03, iOS 1.1.60)

- 대상: sv(스웨덴) · da(덴마크) · no(노르웨이) · fi(핀란드) · pl(폴란드) · cs(체코) · tr(터키) · ar-SA(사우디·UAE·이집트 등) ·
  nl-NL(네덜란드·벨기에) · fr-CA(캐나다 퀘벡 — 캐나다는 en-CA·fr-CA 가 없으면 en-GB 가 보였다).
- 근거 `probe_w2.py` → `probe_w2_2026-12-03.json`(iTunes 검색, 1차 `locale_probe.py` 와 같은 방법):
  현지어 'AI 트레이너' 검색 상위 10 중 평점 200 미만 앱 — 스웨덴 9·덴마크 9·노르웨이 10·핀란드(AI valmentaja) 10·
  폴란드 10·체코 9·터키 10·사우디 10·캐나다 프랑스어 8 · 네덜란드는 영어 검색어(7)라 en-GB 로 이미 걸림 → 네덜란드어 이름은
  'AI Fitness Coach'·부제 'Trainingsschema & sportschool' 로 다른 단어를 잡는다.
- 같은 날 1차(1.1.59, 12-02 18:17 UTC 공개) 조기 확인: 공개 16시간에 오스트리아·스위스 'KI Personal Trainer' 18·20위,
  아르헨티나·콜롬비아·칠레 'entrenador personal IA' 11~17위, **미국 'entrenador personal IA' 14위·'coach sportif IA' 23위**
  (es-MX·fr 메타데이터가 미국 스토어 보조 언어로 색인됨). 같은 시각 독일·멕시코 본국 검색은 아직 50위 밖(반영 중).
- `gen_w2.py <app>/ios/fastlane/metadata` — 메타데이터 생성 + 글자 수·키워드 중복 검사(`gen_w2.py -` 는 검사만).
  설명 구조·사실은 1차·en-US 와 같다. 앱 화면은 영어(한·일) 고지, 현지어 채팅은 약속하지 않음. 스크린샷은 en-US 를 빌림.
  fr-CA 설명은 fr-FR(1차) 설명 사본 `fr_FR_description.txt` 를 'entraîneur' 표현으로 바꾼 것.
- 기준선 `growth/aso/2026-12-03-locales-w2-baseline.json`(ASC 28일 11-04~12-01: 대상 15개국 검색 노출 26·탭 0·페이지 3·첫 DL 0),
  순위 `probe_w2_2026-12-03.json`(우리 앱 0/37). 재측정 `python3 scripts/growth/aso_rank.py --only se,dk,no,fi,pl,cz,tr,sa,nl,ca`.
- 판정: 1차(12-16)·2차(공개 2주 뒤)를 합쳐 '새 현지화 나라 검색 노출·첫 DL'. 노출이 늘지 않으면 더 넓히지 않는다.
- Play 는 1차와 같은 이유로 보류(11-01 '개인정보 페이지에 Play 앱 이름' 거절 이력).
