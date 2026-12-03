# 2차 현지화 후보 나라의 현지어 'AI 트레이너' 검색 경쟁(1차 locale_probe.py 와 같은 방법, 2026-12-03)
import json, time, urllib.parse, urllib.request
APP = 6752910787
Q = {
 'nl': ['AI personal trainer', 'AI fitness coach', 'fitness schema', 'trainingsschema'],
 'se': ['AI personlig tränare', 'AI tränare', 'träningsprogram', 'gym app'],
 'dk': ['AI personlig træner', 'AI træner', 'træningsprogram'],
 'no': ['AI personlig trener', 'AI trener', 'treningsprogram'],
 'fi': ['AI personal trainer', 'AI valmentaja', 'treeniohjelma'],
 'pl': ['trener personalny AI', 'trener AI', 'plan treningowy'],
 'tr': ['yapay zeka antrenör', 'kişisel antrenör', 'spor salonu programı', 'fitness koçu'],
 'sa': ['مدرب شخصي', 'مدرب ذكاء اصطناعي', 'تمارين جيم'],
 'ae': ['مدرب شخصي', 'AI personal trainer'],
 'il': ['מאמן כושר', 'מאמן אישי'],
 'cz': ['osobní trenér', 'AI trenér', 'tréninkový plán'],
 'ca': ['entraîneur personnel IA', 'entraîneur IA', 'AI personal trainer'],
 'ch': ['KI Personal Trainer'],
 'at': ['KI Personal Trainer'],
 'pt': ['personal trainer IA'],
 'ar': ['entrenador personal IA'],
 'co': ['entrenador personal IA'],
 'cl': ['entrenador personal IA'],
 'us': ['entrenador personal IA', 'coach sportif IA', 'personal trainer IA'],
}
res = []
for c, terms in Q.items():
    for t in terms:
        url = "https://itunes.apple.com/search?" + urllib.parse.urlencode({'term': t, 'country': c, 'entity': 'software', 'limit': 50})
        r = None
        for _ in range(3):
            try:
                r = json.load(urllib.request.urlopen(url, timeout=20)).get('results', []); break
            except Exception:
                time.sleep(6)
        time.sleep(3.2)
        if r is None:
            print(c, t, 'ERR'); continue
        top = r[:10]
        weak = sum(1 for a in top if (a.get('userRatingCount') or 0) < 200)
        ours = next((i + 1 for i, a in enumerate(r) if a.get('trackId') == APP), None)
        names = [f"{(a.get('trackName') or '')[:26]}({a.get('userRatingCount') or 0})" for a in top[:5]]
        res.append(dict(c=c, t=t, n=len(r), weak10=weak, ours=ours, top5=names))
        print(f"{c} | {t} | n={len(r)} weak10={weak} ours={ours} | " + '; '.join(names), flush=True)
json.dump(res, open('probe_w2_2026-12-03.json', 'w'), ensure_ascii=False, indent=1)
