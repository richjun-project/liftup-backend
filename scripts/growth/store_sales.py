"""스토어 판매·설치를 운영 서버(SSH·DB) 없이 본다(2027-01-01).

  kw run asc-chrobox -- python3 scripts/growth/store_sales.py [--days 30] [--json]

왜: 운영 서버 SSH 는 허용 IP 하나만 받는다 — 맥이 다른 회선(테더링 등)이면 KPI 수집이 통째로 빈다(01-01).
스토어 리포트는 서버와 무관하게 실제 설치·체험·결제를 보여 준다. 매일 루프가 kpi/<날짜>.sales.json 으로 모은다.

- iOS Sales and Trends(벤더 번호 = daily-report config 의 asc_vendor_number, 날짜는 태평양 시간, 보통 다음 날 오후 KST 에 나옴)
  · SALES SUMMARY: 제품 유형 1*=첫 다운로드(분석 동의와 무관한 전체 — asc_funnel 의 첫 DL 보다 크다), 3*=재다운로드,
    7*=업데이트, IA*=앱 안 구매(IAY 자동 갱신: Subscription New/Renewal, 가격 0 = 무료 체험 시작)
  · SUBSCRIPTION_EVENT 1_4: Start Introductory Offer(체험 시작) · Paid Subscription from Introductory Offer(체험 → 결제) ·
    Subscribe · Renew · Cancel · Refund …
  · 받은 날은 growth/kpi/sales_cache/<날짜>.json 에 LiftUp 행만 저장(다시 안 받음). 아직 없는 날(404)은 다음에 다시 시도.
- Play 일괄 리포트(GCS, 서비스 계정 가장 — daily-report store_revenue 와 같은 방식, 3~6일 늦음)
  · stats/installs/..._country.csv 의 Daily User Installs · sales/salesreport_<월>.zip 의 LiftUp 주문(Charged/Refund)
- 출력: 기간(1·7·30일)별 합계 + 날짜별 값. 비밀값 출력 없음.
"""
import argparse, collections, csv, datetime as dt, gzip, io, json, os, subprocess, sys, tempfile, urllib.error, urllib.request, zipfile

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import asc  # noqa: E402

APP_ID = '6752910787'
APP_SKU = 'com.example.liftupai'          # 앱 안 구매 행의 Parent Identifier
PKG = 'com.richjun.liftupai'
CACHE = os.path.expanduser('~/Develop/liftupai/growth/kpi/sales_cache')
BUCKET = 'gs://pubsite_prod_8984121933467424867'
PLAY_SA = 'play-publisher@pacific-pride-475309-e4.iam.gserviceaccount.com'
PLAY_ACCOUNT = 'ggprgrkjh3@gmail.com'      # 이 SA 를 가장할 권한이 있는 gcloud 계정
CONFIG = os.path.expanduser('~/orca/projects/daily-report/config.json')


def vendor():
    try:
        return json.load(open(CONFIG)).get('asc_vendor_number') or '92266288'
    except Exception:
        return '92266288'


def asc_report(tok, rtype, day, version):
    url = ('https://api.appstoreconnect.apple.com/v1/salesReports?filter[frequency]=DAILY'
           f'&filter[reportType]={rtype}&filter[reportSubType]=SUMMARY&filter[vendorNumber]={vendor()}'
           f'&filter[reportDate]={day.isoformat()}&filter[version]={version}')
    req = urllib.request.Request(url, headers={'Authorization': 'Bearer ' + tok, 'Accept': 'application/a-gzip'})
    try:
        raw = urllib.request.urlopen(req, timeout=60).read()
    except urllib.error.HTTPError as e:
        if e.code == 404:
            return None  # 아직 안 나옴(또는 그날 판매 0 — Apple 은 빈 날도 404)
        raise
    return list(csv.DictReader(io.StringIO(gzip.decompress(raw).decode()), delimiter='\t'))


def ios_day(tok, day, refresh):
    """그날 LiftUp 행 {'sales': [...], 'events': [...]} — 캐시 우선. 리포트가 아직 없으면 None."""
    path = f'{CACHE}/{day.isoformat()}.json'
    if os.path.exists(path) and not refresh:
        return json.load(open(path))
    sales = asc_report(tok, 'SALES', day, '1_1')
    if sales is None:
        return None
    events = asc_report(tok, 'SUBSCRIPTION_EVENT', day, '1_4') or []
    out = {
        'sales': [{'ptype': r['Product Type Identifier'], 'country': r['Country Code'], 'units': int(r['Units'] or 0),
                   'price': float(r['Customer Price'] or 0), 'currency': r['Customer Currency'],
                   'proceeds': float(r['Developer Proceeds'] or 0), 'proceeds_currency': r['Currency of Proceeds'],
                   'subscription': r['Subscription'].strip(), 'sku': r['SKU'], 'version': r['Version'].strip()}
                  for r in sales if r['Apple Identifier'] == APP_ID or r['Parent Identifier'].strip() == APP_SKU],
        'events': [{'event': r['Event'], 'product': r['Subscription Name'], 'offer': r['Subscription Offer Type'].strip(),
                    'country': r['Country'], 'quantity': int(r['Quantity'] or 0),
                    'paid_periods': r['Consecutive Paid Periods'].strip(), 'days_before_cancel': r['Days Before Canceling'].strip()}
                   for r in events if r['App Apple ID'] == APP_ID],
    }
    os.makedirs(CACHE, exist_ok=True)
    json.dump(out, open(path, 'w'), ensure_ascii=False)
    return out


def ios_summarize(day_rows):
    s = {'first_downloads': 0, 'first_by_country': collections.Counter(), 'redownloads': 0, 'updates': 0,
         'trial_starts': 0, 'paid_units': 0, 'paid_by_currency': collections.defaultdict(float), 'events': collections.Counter()}
    for d in day_rows:
        for r in d['sales']:
            p, u = r['ptype'], r['units']
            if p.startswith('1'):
                s['first_downloads'] += u
                s['first_by_country'][r['country']] += u
            elif p.startswith('3'):
                s['redownloads'] += u
            elif p.startswith('7'):
                s['updates'] += u
            elif p.startswith('IA'):
                if r['price'] == 0 and r['subscription'] == 'New':
                    s['trial_starts'] += u
                elif r['price'] != 0:
                    s['paid_units'] += u
                    s['paid_by_currency'][r['currency']] += r['price'] * u
        for e in d['events']:
            key = e['event'] + (f" ({e['offer']})" if e['offer'] else '')
            s['events'][key] += e['quantity']
    s['first_by_country'] = dict(s['first_by_country'].most_common())
    s['paid_by_currency'] = dict(s['paid_by_currency'])
    s['events'] = dict(s['events'])
    return s


def gcs(src, dst):
    subprocess.run(['gcloud', 'storage', 'cp', src, dst, f'--impersonate-service-account={PLAY_SA}',
                    f'--account={PLAY_ACCOUNT}', '--quiet'], check=True, capture_output=True, timeout=120)


def play(start, end):
    tmp = tempfile.mkdtemp()
    months = sorted({start.strftime('%Y%m'), end.strftime('%Y%m')})
    installs, orders, errors = {}, [], []
    for ym in months:
        f = f'installs_{PKG}_{ym}_country.csv'
        try:
            gcs(f'{BUCKET}/stats/installs/{f}', tmp)
            rows = list(csv.reader(io.StringIO(open(f'{tmp}/{f}', 'rb').read().decode('utf-16'))))
            hdr = rows[0]
            iu, ic = hdr.index('Daily User Installs'), hdr.index('Country')
            for r in rows[1:]:
                day = r[0]
                installs.setdefault(day, collections.Counter())
                if r[iu] not in ('', '0'):
                    installs[day][r[ic] or '??'] += int(r[iu])
        except Exception as e:  # 월초엔 새 달 파일이 없다
            errors.append(f'installs {ym}: {type(e).__name__}')
        z = f'salesreport_{ym}.zip'
        try:
            gcs(f'{BUCKET}/sales/{z}', tmp)
            zf = zipfile.ZipFile(f'{tmp}/{z}')
            for r in csv.DictReader(io.TextIOWrapper(zf.open(zf.namelist()[0]), 'utf-8-sig')):
                if r['Package ID'] == PKG:
                    orders.append({'date': r['Order Charged Date'], 'status': r['Financial Status'], 'sku': r['SKU ID'],
                                   'plan': r['Base Plan or Purchase Option ID'], 'currency': r['Currency of Sale'],
                                   'amount': float(r['Charged Amount'].replace(',', '') or 0), 'country': r['Country of Buyer']})
        except Exception as e:
            errors.append(f'sales {ym}: {type(e).__name__}')
    latest = max(installs) if installs else None
    return {'latest_install_day': latest, 'installs': {d: dict(c) for d, c in sorted(installs.items()) if start.isoformat() <= d <= end.isoformat()},
            'orders': [o for o in orders if start.isoformat() <= o['date'] <= end.isoformat()], 'errors': errors}


def window(days_map, end, n):
    start = end - dt.timedelta(days=n - 1)
    return [v for d, v in days_map.items() if start.isoformat() <= d <= end.isoformat()]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--days', type=int, default=30)
    ap.add_argument('--json', action='store_true')
    ap.add_argument('--refresh', action='store_true', help='캐시를 무시하고 다시 받기')
    a = ap.parse_args()
    end = dt.date.today() - dt.timedelta(days=1)
    start = end - dt.timedelta(days=a.days - 1)

    tok = asc.token()
    ios_days, missing = {}, []
    d = start
    while d <= end:
        try:
            r = ios_day(tok, d, a.refresh)
            if r is None:
                missing.append(d.isoformat())
            else:
                ios_days[d.isoformat()] = r
        except Exception as e:
            missing.append(f'{d.isoformat()} {type(e).__name__}')
        d += dt.timedelta(days=1)
    ios_latest = max(ios_days) if ios_days else None

    out = {'generated_at': dt.datetime.now().isoformat(timespec='seconds'), 'range': [start.isoformat(), end.isoformat()],
           'ios': {'latest_day': ios_latest, 'missing_days': missing, 'windows': {}, 'by_day': {}},
           'play': {}}
    if ios_latest:
        last = dt.date.fromisoformat(ios_latest)
        for n in (1, 7, 30):
            if n <= a.days:
                out['ios']['windows'][f'{n}d'] = ios_summarize(window(ios_days, last, n))
        for day, rows in sorted(ios_days.items()):
            s = ios_summarize([rows])
            out['ios']['by_day'][day] = {k: s[k] for k in ('first_downloads', 'first_by_country', 'trial_starts', 'paid_units', 'events') if s[k]}
    try:
        p = play(start, end)
        out['play'] = p
        if p['latest_install_day']:
            last = dt.date.fromisoformat(p['latest_install_day'])
            for n in (7, 30):
                days = [d for d in p['installs'] if (last - dt.timedelta(days=n - 1)).isoformat() <= d <= last.isoformat()]
                tot = collections.Counter()
                for d2 in days:
                    tot.update(p['installs'][d2])
                p[f'installs_{n}d'] = sum(tot.values())
                p[f'installs_{n}d_by_country'] = dict(tot.most_common())
    except Exception as e:
        out['play'] = {'error': f'{type(e).__name__}: {str(e)[:120]}'}

    if a.json:
        print(json.dumps(out, ensure_ascii=False, indent=1))
        return
    i = out['ios']
    print(f"iOS (태평양 날짜, 최신 {i['latest_day']}, 빈 날 {len(i['missing_days'])})")
    for k, s in i['windows'].items():
        print(f"  {k}: 첫 다운로드 {s['first_downloads']} {s['first_by_country']} · 재다운로드 {s['redownloads']} · 업데이트 {s['updates']}"
              f" · 체험 시작 {s['trial_starts']} · 유료 {s['paid_units']} {s['paid_by_currency']} · 구독 이벤트 {s['events']}")
    p = out['play']
    if 'error' in p:
        print('Play 오류', p['error'])
    else:
        print(f"Play (최신 설치일 {p['latest_install_day']}): 7일 설치 {p.get('installs_7d')} {p.get('installs_7d_by_country')}"
              f" · 30일 {p.get('installs_30d')} {p.get('installs_30d_by_country')} · 주문 {p['orders']} {p['errors'] or ''}")


if __name__ == '__main__':
    main()
