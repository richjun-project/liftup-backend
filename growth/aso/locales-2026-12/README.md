# 새 스토어 현지화 7개 언어(2026-12-02, iOS 1.1.59)

- 근거: `locale_probe.py`(iTunes 검색) — 독·프·스페인(멕시코·스페인)·브라질·이탈리아·대만의 현지어 'AI 트레이너' 검색어는
  상위 10 중 평점 200 미만 앱이 6~9개, 평점 0 앱도 이름이 맞으면 5위 안. 우리 앱은 그 나라들에서 영어 페이지라 0건.
- `gen.py <app>/ios/fastlane/metadata` — App Store 메타데이터(이름·부제·키워드·설명·프로모션·릴리스 노트·URL) 생성 + 글자 수 검사.
  `gen.py -` 는 검사만. 설명에 "앱 화면은 영어(한·일)" 고지를 넣었다 — 앱은 지원 안 하는 언어 기기에서 영어로 뜬다
  (iOS developmentRegion en, `detectSystemLocaleSync` 대체 en).
  AI 트레이너가 현지어로 답한다는 말은 넣지 않았다(확인 안 됨).
- `play_gen.py <app>/android/fastlane/metadata/android` — 같은 번역으로 Play 등록정보(체험·자동 갱신 문구 대신 Play 선불 안내).
  **아직 안 보냈다**: Play 는 11-01 '개인정보 페이지에 Play 앱 이름 없음'으로 정책 거절한 적이 있다 →
  보내기 전에 랜딩 `src/lib/legal.ts`(en 개인정보·계정 삭제 페이지)에 새 언어 제목을 같이 적는다.
- 기준선 `growth/aso/2026-12-02-locales-baseline.json`(ASC 28일: 대상 16개국 검색 노출 25·탭 0·첫 DL 0, 순위 0/27).
  판정: 1.1.59 공개 2주 뒤 같은 길이 창. 재측정 `python3 scripts/growth/aso_rank.py --only de,fr,mx,es,br,it,tw`.
