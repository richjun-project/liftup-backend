import json, time, urllib.parse, urllib.request, sys
APP=6752910787
Q={
 'de':['KI Personal Trainer','KI Fitness Trainer','KI Trainer','Fitness Coach KI','Trainingsplan KI','ai personal trainer'],
 'fr':['coach sportif IA','coach IA','coach musculation IA','programme musculation','ai personal trainer'],
 'mx':['entrenador personal IA','entrenador IA','rutina gimnasio IA','ai personal trainer'],
 'es':['entrenador personal IA','entrenador IA'],
 'br':['personal trainer IA','treino IA','treino academia','ai personal trainer'],
 'tw':['AI健身教練','AI教練','健身教練','AI 健身'],
 'it':['personal trainer IA','allenatore IA'],
 'id':['pelatih pribadi AI','pelatih gym AI'],
 'th':['เทรนเนอร์ AI'],
 'vn':['huấn luyện viên AI'],
}
out={}
for c,terms in Q.items():
    for t in terms:
        url="https://itunes.apple.com/search?"+urllib.parse.urlencode({'term':t,'country':c,'entity':'software','limit':50})
        r=None
        for _ in range(3):
            try: r=json.load(urllib.request.urlopen(url,timeout=20)).get('results',[]); break
            except Exception: time.sleep(6)
        time.sleep(3.2)
        if r is None: print(c,t,'ERR'); continue
        top=r[:10]
        weak=sum(1 for a in top if (a.get('userRatingCount') or 0)<200)
        ai=sum(1 for a in top if any(k in (a.get('trackName') or '').lower() for k in ['ai','ki ','ia','人工','智能']))
        ours=next((i+1 for i,a in enumerate(r) if a.get('trackId')==APP),None)
        names=[f"{(a.get('trackName') or '')[:28]}({a.get('userRatingCount') or 0})" for a in top[:5]]
        print(f"{c} | {t} | n={len(r)} weak10={weak} aiNamed10={ai} ours={ours} | "+'; '.join(names), flush=True)
