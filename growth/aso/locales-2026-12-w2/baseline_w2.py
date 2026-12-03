# 2차 현지화 대상 나라의 28일 기준선(ASC 분석 캐시 growth/asc/ — 오늘 아침 KPI 수집이 받아 둔 것).
import collections, json, os, sys
sys.path.insert(0, os.path.expanduser('~/Develop/liftupai/scripts/growth'))
import asc_funnel as af
T = {'SE': 'sv', 'DK': 'da', 'NO': 'no', 'FI': 'fi', 'PL': 'pl', 'CZ': 'cs', 'TR': 'tr', 'SA': 'ar-SA', 'AE': 'ar-SA',
     'EG': 'ar-SA', 'KW': 'ar-SA', 'QA': 'ar-SA', 'NL': 'nl-NL', 'BE': 'nl-NL', 'CA': 'fr-CA'}
last = max(r['Date'] for r in af.rows('engagement'))
import datetime as dt
lo = (dt.date.fromisoformat(last) - dt.timedelta(days=27)).isoformat()
c = collections.defaultdict(collections.Counter)
for r in af.rows('engagement'):
    if lo <= r['Date'] <= last and r['Territory'] in T:
        n = int(r['Unique Counts'] or 0)
        if r['Event'] == 'Impression':
            c[r['Territory']]['all_impr'] += n
            if r['Source Type'] == 'App Store search': c[r['Territory']]['search_impr'] += n
        if r['Event'] == 'Tap' and r['Source Type'] == 'App Store search': c[r['Territory']]['search_taps'] += n
        if r['Event'] == 'Page view': c[r['Territory']]['page_views'] += n
for r in af.rows('downloads'):
    if lo <= r['Date'] <= last and r['Territory'] in T and r['Download Type'] == 'First-time download':
        c[r['Territory']]['first_dl'] += int(r['Counts'] or 0)
out = {'window': [lo, last], 'note': '28일 iOS(분석 동의 기기만). 2차 새 현지화(1.1.60) 전 기준선',
       'by_territory': {t: dict(locale=T[t], **{k: c[t][k] for k in ('search_impr', 'search_taps', 'all_impr', 'page_views', 'first_dl')}) for t in T}}
tot = collections.Counter()
for v in out['by_territory'].values():
    for k in ('search_impr', 'search_taps', 'all_impr', 'page_views', 'first_dl'): tot[k] += v[k]
out['total'] = dict(tot)
json.dump(out, open(os.path.expanduser('~/Develop/liftupai/growth/aso/2026-12-03-locales-w2-baseline.json'), 'w'), ensure_ascii=False, indent=1)
print(out['window'], dict(tot))
for t, v in out['by_territory'].items():
    if v['all_impr'] or v['page_views'] or v['first_dl']: print(t, v)
