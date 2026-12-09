"""2차 현지화 10개 언어 → Play 등록정보(2026-12-09). 1차 `locales-2026-12/play_gen.py` 와 같은 방식.

iOS 1.1.60 메타데이터(gen_w2.py 의 L)를 그대로 쓰고 두 군데만 바꾼다.
- 'LiftUp Pro' 단락의 체험 문장(1주 무료 체험 — Play 월·연은 선불 요금제라 체험이 없다)을 뺀다.
- 구독 단락(Apple ID 결제·자동 갱신)을 Play 안내(월·연·평생, 가격·갱신 여부는 구매 화면과 Play 결제창, Google Play 계정 결제)로.
제목 = iOS 이름(30자), 짧은 설명 = 새로 씀(80자).

    python3 play_gen_w2.py -                                  # 검사만
    python3 play_gen_w2.py <app>/android/fastlane/metadata/android
"""
import contextlib, io, os, runpy, sys

OUT = sys.argv[1] if len(sys.argv) > 1 else '-'
_argv = sys.argv
sys.argv = ['gen_w2.py', '-']
with contextlib.redirect_stdout(io.StringIO()):
    g = runpy.run_path(os.path.join(os.path.dirname(os.path.abspath(__file__)), 'gen_w2.py'))
sys.argv = _argv
L = g['L']

# iOS 로캘 → Play 언어 코드
MAP = {'sv': 'sv-SE', 'da': 'da-DK', 'no': 'no-NO', 'fi': 'fi-FI', 'pl': 'pl-PL', 'cs': 'cs-CZ', 'tr': 'tr-TR',
       'ar-SA': 'ar', 'nl-NL': 'nl-NL', 'fr-CA': 'fr-CA'}

PRO = {
'sv': ("Så fungerar Pro", [
    "Pro finns som månads-, års- och livstidsalternativ",
    "Pris, åtkomstperiod och om ett abonnemang förnyas automatiskt visas på köpskärmen och i Google Plays kassa",
    "Betalningen debiteras ditt Google Play-konto när du bekräftar köpet. Abonnemang som förnyas automatiskt kan hanteras eller sägas upp när som helst under Prenumerationer i Google Play"]),
'da': ("Sådan fungerer Pro", [
    "Pro findes som måneds-, års- og livstidsmulighed",
    "Pris, adgangsperiode og om en plan fornyes automatisk, vises på købsskærmen og i Google Play-betalingen",
    "Betalingen trækkes fra din Google Play-konto, når du bekræfter købet. Planer, der fornyes automatisk, kan til enhver tid administreres eller opsiges under Abonnementer i Google Play"]),
'no': ("Slik fungerer Pro", [
    "Pro finnes som måneds-, års- og livstidsalternativ",
    "Pris, tilgangsperiode og om en plan fornyes automatisk, vises på kjøpsskjermen og i Google Play-betalingen",
    "Betalingen belastes Google Play-kontoen din når du bekrefter kjøpet. Planer som fornyes automatisk, kan når som helst administreres eller sies opp under Abonnementer i Google Play"]),
'fi': ("Näin Pro toimii", [
    "Pro on saatavana kuukausi-, vuosi- ja elinikäisenä vaihtoehtona",
    "Hinta, käyttöaika ja se, uusiutuuko tilaus automaattisesti, näkyvät ostonäytöllä ja Google Playn maksuvaiheessa",
    "Maksu veloitetaan Google Play -tililtäsi, kun vahvistat oston. Automaattisesti uusiutuvia tilauksia voi hallita tai ne voi perua milloin tahansa Google Playn tilauksissa"]),
'pl': ("Jak działa Pro", [
    "Pro jest dostępne jako opcja miesięczna, roczna i dożywotnia",
    "Cena, okres dostępu oraz to, czy plan odnawia się automatycznie, są widoczne na ekranie zakupu i przy płatności w Google Play",
    "Płatność jest pobierana z Twojego konta Google Play po potwierdzeniu zakupu. Planami odnawianymi automatycznie możesz w każdej chwili zarządzać lub je anulować w subskrypcjach Google Play"]),
'cs': ("Jak funguje Pro", [
    "Pro je k dispozici jako měsíční, roční a doživotní varianta",
    "Cena, doba přístupu a to, zda se plán automaticky obnovuje, se zobrazí na obrazovce nákupu a při platbě v Google Play",
    "Platba se strhne z tvého účtu Google Play po potvrzení nákupu. Automaticky obnovované plány můžeš kdykoli spravovat nebo zrušit v předplatných Google Play"]),
'tr': ("Pro nasıl çalışır", [
    "Pro aylık, yıllık ve ömür boyu seçenekleriyle sunulur",
    "Fiyat, erişim süresi ve planın otomatik olarak yenilenip yenilenmediği satın alma ekranında ve Google Play ödeme adımında gösterilir",
    "Ödeme, satın almayı onayladığında Google Play hesabından alınır. Otomatik yenilenen planları istediğin zaman Google Play abonelikleri bölümünden yönetebilir veya iptal edebilirsin"]),
'ar-SA': ("كيف يعمل Pro", [
    "يتوفر Pro باشتراك شهري أو سنوي أو مدى الحياة",
    "يظهر السعر ومدة الوصول وما إذا كانت الخطة تتجدد تلقائيًا في شاشة الشراء وفي صفحة الدفع على Google Play",
    "يُخصم المبلغ من حسابك على Google Play عند تأكيد الشراء. يمكنك إدارة الخطط ذات التجديد التلقائي أو إلغاؤها في أي وقت من اشتراكات Google Play"]),
'nl-NL': ("Zo werkt Pro", [
    "Pro is er als maand-, jaar- en levenslange optie",
    "Prijs, toegangsperiode en of een abonnement automatisch verlengt, zie je op het aankoopscherm en bij het afrekenen in Google Play",
    "De betaling wordt bij bevestiging van de aankoop afgeschreven van je Google Play-account. Automatisch verlengende abonnementen beheer of annuleer je op elk moment in je Google Play-abonnementen"]),
'fr-CA': ("Fonctionnement de Pro", [
    "Pro existe en formule mensuelle, annuelle et à vie",
    "Le prix, la durée d'accès et le renouvellement automatique éventuel sont indiqués sur l'écran d'achat et lors du paiement Google Play",
    "Le paiement est débité de votre compte Google Play à la confirmation de l'achat. Les formules à renouvellement automatique se gèrent ou se résilient en tout temps dans les abonnements Google Play"]),
}

SHORT = {
'sv': "AI-tränare som läser din träningslogg och anpassar ditt program. Gym och hemma",
'da': "AI-træner, der læser din træningslog og tilpasser dit program. Fitness og hjemme",
'no': "AI-trener som leser treningsloggen og tilpasser programmet ditt. Gym og hjemme",
'fi': "AI-valmentaja, joka lukee treenipäiväkirjasi ja muokkaa ohjelmaasi. Sali ja koti",
'pl': "Trener personalny AI, który czyta Twój dziennik i dopasowuje plan. Siłownia, dom",
'cs': "Osobní trenér AI, který čte tvůj deník a upravuje tvůj plán. Posilovna i doma",
'tr': "Antrenman kaydını okuyup programını uyarlayan yapay zeka antrenör. Salon ve ev",
'ar-SA': "مدرب شخصي بالذكاء الاصطناعي يقرأ سجل تمارينك ويعدّل خطتك. في النادي أو المنزل",
'nl-NL': "AI-coach die je trainingslog leest en je schema aanpast. Sportschool en thuis",
'fr-CA': "Entraîneur IA qui lit votre carnet et adapte votre programme. Gym et maison",
}

assert set(MAP) == set(L) == set(PRO) == set(SHORT), set(L) ^ set(PRO)
errs = []
for loc, d in L.items():
    paras = d['desc'].split('\n\n')
    # 끝 두 단락 = 구독 단락(Apple) · 이용약관·개인정보 링크
    sub, links = paras[-2], paras[-1]
    if 'Apple' not in sub: errs.append(f'{loc} 구독 단락 위치가 다르다')
    body = []
    for p in paras[:-2]:
        if p.startswith('LiftUp Pro'):
            lines = p.split('\n')
            assert len(lines) >= 3, loc
            body.append('\n'.join(lines[:-1]))  # 마지막 줄 = 1주 무료 체험 문장
        else:
            body.append(p)
    if not any(p.startswith('LiftUp Pro') for p in paras): errs.append(f'{loc} LiftUp Pro 단락 없음')
    t, bullets = PRO[loc]
    full = '\n\n'.join(body) + '\n\n' + t + '\n' + '\n'.join('• ' + b for b in bullets) + '\n\n' + links + '\n'
    for bad in ('Apple', 'App Store', 'iPhone'):
        if bad in full: errs.append(f'{loc} full 에 {bad}')
    title, short = d['name'], SHORT[loc]
    for k, v, m in (('title', title, 30), ('short', short, 80), ('full', full, 4000)):
        if len(v) > m: errs.append(f'{loc} {k} {len(v)}>{m}')
    print(f'{MAP[loc]:6} title={len(title):2} short={len(short):2} full={len(full)}')
    if OUT != '-':
        p = os.path.join(OUT, MAP[loc]); os.makedirs(p, exist_ok=True)
        for fn, v in (('title.txt', title), ('short_description.txt', short), ('full_description.txt', full)):
            with open(os.path.join(p, fn), 'w', encoding='utf8') as f:
                f.write(v)
print('ERRORS', errs or 'none')
sys.exit(1 if errs else 0)
