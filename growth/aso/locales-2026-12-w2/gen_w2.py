# 2차 새 현지화 10개 언어(2026-12-03) — App Store 메타데이터 생성 + 글자 수 검사.
# 사용: python3 gen_w2.py <app>/ios/fastlane/metadata   (검사만: python3 gen_w2.py -)
# 근거: probe_w2.py(iTunes 검색) — 현지어 'AI 트레이너' 검색 상위 10 중 평점 200 미만 앱이 9~10개(스웨덴·덴마크·노르웨이·
# 핀란드·폴란드·체코·터키·사우디), 평점 0 앱도 이름이 맞으면 상위. 1차(1.1.59)는 공개 16시간 만에 오스트리아·스위스·
# 아르헨티나·콜롬비아·칠레·미국(es-MX)에서 11~23위로 색인 시작.
# 설명 구조·사실은 1차(gen.py)·en-US 와 같다 — 앱 화면은 영어(한·일) 고지, 현지어 채팅은 약속하지 않음.
import os, sys
OUT = sys.argv[1]
TERMS = "https://relic-baboon-412.notion.site/AI-278766a8bb4680b884ccd0de8c31f6e0?pvs=74"
PRIV = "https://liftupai.net/en/privacy"
L = {}

L['sv'] = dict(
name="LiftUp: AI Personlig Tränare",
subtitle="Träningsprogram & gymdagbok",
keywords="gym,träning,styrketräning,gymapp,övningar,hemmaträning,vikter,muskler,coach,PT,fitness,workout",
promo="Din AI-tränare läser först din träningslogg. Be den byta en övning – så ändras ditt program på riktigt. 7 dagar gratis, påminnelse dagen innan provperioden slutar.",
notes="• Ny här? Välj vilken som helst av de 6 premiumtränarna från start – ingår i den 7 dagar långa gratisperioden\n• Stängde du appen under konfigureringen? Dina svar sparas – fortsätt där du slutade",
desc=f"""LiftUp AI är en app för personlig träning som kollar din träningslogg innan den svarar. Be din tränare byta en övning – så byts övningen i ditt program på riktigt. Flytta din träningstid – så flyttas påminnelsen också. Berätta om en skada eller vad du gillar, så minns tränaren det till nästa förslag.

Vad din AI-tränare gör
• Innan den svarar kollar den det som behövs: senaste passen, vikthistorik per övning, dagens pass, muskelåterhämtning och dagens måltider
• Den byter övningar i ditt program bara när du ber om det, och visar i chatten vad som ändrats
• När du ändrar träningstid uppdateras även påminnelserna
• Den minns upp till 30 saker du berättar, till exempel en skadad kroppsdel eller övningar du undviker, och du kan radera dem när du vill
• Välj bland 10 AI-tränare med olika stil (4 gratis)

Program och träningslogg
• Dagens pass utgår från ditt mål, din erfarenhet, tillgänglig utrustning och återhämtning
• Logga vikt och repetitioner för varje set; ditt senaste pass styr nästa föreslagna vikt
• Över 1 300 övningar med instruktioner per muskelgrupp
• Vilotimer och träningspåminnelser

Passar dig som
• Precis har börjat på gymmet och inte vet hur man lägger upp ett program
• Vill följa dina framsteg och justera vikterna utan att betala för en personlig tränare
• Är trött på att förklara din träning för en AI-chattbot varje gång

Obs: Själva appen är just nu på engelska (även koreanska och japanska).

Gratis
• Träningslogg, set och repetitioner, över 1 300 övningar, vilotimer och påminnelser – utan tidsgräns
• Snabba passförslag och chatt med AI-tränaren, 3 gånger per dag vardera
• 4 grundläggande AI-tränare

LiftUp Pro
• Obegränsad chatt med AI-tränaren och AI-planering av pass
• Alla 10 AI-tränare
• Fotoanalys av måltider (kalorier och näringsämnen) och måltidsförslag efter ditt mål
• Vecko- och månadsstatistik, 1RM-utveckling, muskelåterhämtning och viktförslag för progressiv överbelastning
• Månads- och årsabonnemang börjar med 1 veckas gratis provperiod. Ett engångsköp för livstid finns också

Om abonnemanget
• Betalningen debiteras ditt Apple-ID-konto när köpet bekräftas
• Abonnemanget förnyas automatiskt om det inte sägs upp minst 24 timmar före slutet av den aktuella perioden
• Förnyelsen debiteras inom 24 timmar före slutet av den aktuella perioden
• Säger du upp under gratisperioden debiteras du ingenting
• Hantera eller säg upp abonnemanget i inställningarna för ditt App Store-konto efter köpet

Användarvillkor: {TERMS}
Integritetspolicy: {PRIV}""")

L['da'] = dict(
name="LiftUp: AI Personlig Træner",
subtitle="Træningsprogram & træningslog",
keywords="gym,træning,styrketræning,fitness,øvelser,hjemmetræning,vægte,muskler,coach,PT,workout,fitnesscenter",
promo="Din AI-træner læser først din træningslog. Bed den skifte en øvelse – så ændres dit program for alvor. 7 dages gratis prøve, påmindelse dagen før den slutter.",
notes="• Ny her? Vælg en hvilken som helst af de 6 premium-trænere fra start – inkluderet i den 7-dages gratis prøveperiode\n• Lukkede du appen under opsætningen? Dine svar er gemt – fortsæt, hvor du slap",
desc=f"""LiftUp AI er en personlig træner-app, der tjekker din træningslog, før den svarer. Bed din træner om at skifte en øvelse – så bliver øvelsen i dit program faktisk skiftet. Flyt din træningstid – så flytter påmindelsen med. Fortæl om en skade eller hvad du kan lide, så husker træneren det til næste forslag.

Hvad din AI-træner gør
• Før den svarer, tjekker den de data, den skal bruge: seneste træninger, vægthistorik pr. øvelse, dagens træning, muskelrestitution og dagens måltider
• Den skifter kun øvelser i dit program, når du beder om det, og viser i chatten, hvad den har ændret
• Når du ændrer træningstid, opdateres påmindelserne også
• Den husker op til 30 ting, du fortæller den, fx et skadet område eller øvelser, du undgår, og du kan slette dem når som helst
• Vælg mellem 10 AI-trænere med forskellig stil (4 gratis)

Program og log
• Dagens træning bygger på dit mål, din erfaring, tilgængeligt udstyr og restitution
• Log vægt og gentagelser for hvert sæt; din seneste træning bestemmer den næste foreslåede vægt
• Over 1.300 øvelser med vejledning pr. muskelgruppe
• Pausetimer og træningspåmindelser

Passer til dig, hvis du
• Lige er startet i fitnesscentret og ikke ved, hvordan du lægger et program
• Vil følge dine fremskridt og justere vægtene uden at betale for en personlig træner
• Er træt af at forklare din træning for en AI-chatbot hver gang

Bemærk: Selve appen er indtil videre på engelsk (samt koreansk og japansk).

Gratis
• Træningslog, sæt og gentagelser, over 1.300 øvelser, pausetimer og påmindelser – uden tidsbegrænsning
• Hurtige træningsforslag og chat med AI-træneren, 3 gange om dagen hver
• 4 grundlæggende AI-trænere

LiftUp Pro
• Ubegrænset chat med AI-træneren og AI-træningsplanlægning
• Alle 10 AI-trænere
• Fotoanalyse af måltider (kalorier og næringsstoffer) og måltidsforslag efter dit mål
• Uge- og månedsstatistik, 1RM-udvikling, muskelrestitution og vægtforslag til progressiv overbelastning
• Måneds- og årsabonnement starter med 1 uges gratis prøveperiode. Et engangskøb for livstid er også muligt

Om abonnementet
• Betalingen trækkes på din Apple-ID-konto, når købet bekræftes
• Abonnementet fornyes automatisk, medmindre det opsiges mindst 24 timer før udgangen af den aktuelle periode
• Fornyelsen opkræves inden for 24 timer før udgangen af den aktuelle periode
• Opsiger du i den gratis prøveperiode, bliver du ikke opkrævet noget
• Administrer eller opsig abonnementet i indstillingerne for din App Store-konto efter købet

Brugsvilkår: {TERMS}
Privatlivspolitik: {PRIV}""")

L['no'] = dict(
name="LiftUp: AI Personlig Trener",
subtitle="Treningsprogram & treningslogg",
keywords="gym,trening,styrketrening,fitness,øvelser,hjemmetrening,vekter,muskler,coach,PT,treningssenter",
promo="AI-treneren din leser først treningsloggen din. Be den bytte en øvelse – så endres programmet ditt på ordentlig. 7 dager gratis, påminnelse dagen før prøven slutter.",
notes="• Ny her? Velg hvilken som helst av de 6 premiumtrenerne fra start – inkludert i den 7-dagers gratis prøveperioden\n• Lukket du appen under oppsettet? Svarene dine er lagret – fortsett der du slapp",
desc=f"""LiftUp AI er en personlig trener-app som sjekker treningsloggen din før den svarer. Be treneren bytte en øvelse – så byttes øvelsen i programmet ditt på ordentlig. Flytt treningstiden – så flytter påminnelsen seg også. Fortell om en skade eller hva du liker, så husker treneren det til neste forslag.

Hva AI-treneren din gjør
• Før den svarer, sjekker den dataene den trenger: siste økter, vekthistorikk per øvelse, dagens økt, muskelrestitusjon og dagens måltider
• Den bytter øvelser i programmet ditt bare når du ber om det, og viser i chatten hva den har endret
• Når du endrer treningstid, oppdateres også påminnelsene
• Den husker opptil 30 ting du forteller den, for eksempel et skadet område eller øvelser du unngår, og du kan slette dem når som helst
• Velg blant 10 AI-trenere med ulik stil (4 gratis)

Program og logg
• Dagens økt bygger på målet ditt, erfaringen din, tilgjengelig utstyr og restitusjon
• Loggfør vekt og repetisjoner for hvert sett; forrige økt bestemmer neste foreslåtte vekt
• Over 1 300 øvelser med veiledning per muskelgruppe
• Pausetimer og treningspåminnelser

Passer for deg som
• Nettopp har begynt på treningssenteret og ikke vet hvordan du setter opp et program
• Vil følge fremgangen og justere vektene uten å betale for en personlig trener
• Er lei av å forklare treningen din for en AI-chatbot hver gang

Merk: Selve appen er foreløpig på engelsk (i tillegg til koreansk og japansk).

Gratis
• Treningslogg, sett og repetisjoner, over 1 300 øvelser, pausetimer og påminnelser – uten tidsbegrensning
• Raske øktforslag og chat med AI-treneren, 3 ganger om dagen hver
• 4 grunnleggende AI-trenere

LiftUp Pro
• Ubegrenset chat med AI-treneren og AI-planlegging av økter
• Alle 10 AI-trenerne
• Fotoanalyse av måltider (kalorier og næringsstoffer) og måltidsforslag etter målet ditt
• Uke- og månedsstatistikk, 1RM-utvikling, muskelrestitusjon og vektforslag for progressiv overbelastning
• Måneds- og årsabonnement starter med 1 ukes gratis prøveperiode. Et engangskjøp for livstid er også tilgjengelig

Om abonnementet
• Betalingen belastes Apple-ID-kontoen din når kjøpet bekreftes
• Abonnementet fornyes automatisk med mindre det sies opp minst 24 timer før slutten av gjeldende periode
• Fornyelsen belastes innen 24 timer før slutten av gjeldende periode
• Sier du opp i gratisperioden, belastes du ikke
• Administrer eller si opp abonnementet i innstillingene for App Store-kontoen din etter kjøpet

Vilkår for bruk: {TERMS}
Personvernerklæring: {PRIV}""")

L['fi'] = dict(
name="LiftUp: AI-valmentaja & PT",
subtitle="Treeniohjelma & salipäiväkirja",
keywords="treeni,kuntosali,sali,voimaharjoittelu,harjoitukset,kotitreeni,painot,lihakset,valmennus,fitness,gym",
promo="AI-valmentajasi lukee ensin treenipäiväkirjasi. Pyydä sitä vaihtamaan liike, niin ohjelmasi todella muuttuu. 7 päivää ilmaiseksi, muistutus päivää ennen kokeilun loppua.",
notes="• Uusi käyttäjä? Valitse alusta asti kuka tahansa kuudesta premium-valmentajasta – sisältyy 7 päivän ilmaiseen kokeiluun\n• Suljitko sovelluksen kesken käyttöönoton? Vastauksesi on tallennettu – jatka siitä, mihin jäit",
desc=f"""LiftUp AI on personal trainer -sovellus, joka tarkistaa treenipäiväkirjasi ennen kuin vastaa. Pyydä valmentajaa vaihtamaan liike, niin liike vaihtuu ohjelmassasi oikeasti. Siirrä treeniaikaasi, niin muistutus siirtyy mukana. Kerro vammasta tai mieltymyksistäsi, niin valmentaja muistaa ne seuraavaa ehdotusta varten.

Mitä AI-valmentajasi tekee
• Ennen vastaamista se tarkistaa tarvittavat tiedot: viimeisimmät treenit, painohistorian liikkeittäin, päivän treenin, lihasten palautumisen ja päivän ateriat
• Se vaihtaa ohjelmasi liikkeitä vain pyynnöstäsi ja näyttää chatissa, mitä muutti
• Kun muutat treeniaikaa, myös muistutukset päivittyvät
• Se muistaa jopa 30 asiaa, jotka kerrot sille, kuten loukkaantuneen kohdan tai liikkeet, joita vältät, ja voit poistaa ne milloin tahansa
• Valitse 10 tyyliltään erilaisesta AI-valmentajasta (4 ilmaista)

Ohjelma ja päiväkirja
• Päivän treeni perustuu tavoitteeseesi, kokemukseesi, käytettävissä oleviin välineisiin ja palautumiseen
• Kirjaa paino ja toistot jokaisesta sarjasta; edellinen treeni määrää seuraavan ehdotetun painon
• Yli 1 300 liikettä ohjeineen lihasryhmittäin
• Palautusajastin ja treenimuistutukset

Sopii sinulle, jos
• Olet vasta aloittanut salilla etkä tiedä, miten treeniohjelma rakennetaan
• Haluat seurata kehitystäsi ja säätää painoja maksamatta personal trainerille
• Olet kyllästynyt selittämään treenejäsi AI-chatbotille joka kerta uudelleen

Huom: Itse sovellus on toistaiseksi englanniksi (lisäksi korea ja japani).

Ilmainen
• Treenipäiväkirja, sarjat ja toistot, yli 1 300 liikettä, palautusajastin ja muistutukset – ilman aikarajaa
• Nopeat treeniehdotukset ja chat AI-valmentajan kanssa, kumpaakin 3 kertaa päivässä
• 4 perus-AI-valmentajaa

LiftUp Pro
• Rajaton chat AI-valmentajan kanssa ja AI-treenisuunnittelu
• Kaikki 10 AI-valmentajaa
• Aterioiden kuva-analyysi (kalorit ja ravintoaineet) ja tavoitteeseesi sopivat ateriaehdotukset
• Viikko- ja kuukausitilastot, 1RM-kehitys, lihasten palautumisen seuranta ja painoehdotukset progressiiviseen ylikuormitukseen
• Kuukausi- ja vuositilaus alkavat 1 viikon ilmaisella kokeilulla. Tarjolla on myös kertaosto koko eliniäksi

Tilauksen tiedot
• Maksu veloitetaan Apple ID -tililtäsi, kun osto vahvistetaan
• Tilaus uusiutuu automaattisesti, ellei sitä peruta viimeistään 24 tuntia ennen nykyisen jakson päättymistä
• Uusinta veloitetaan 24 tunnin sisällä ennen nykyisen jakson päättymistä
• Jos perut ilmaisen kokeilun aikana, sinulta ei veloiteta mitään
• Hallitse tai peru tilaus App Store -tilisi asetuksissa oston jälkeen

Käyttöehdot: {TERMS}
Tietosuojakäytäntö: {PRIV}""")

L['pl'] = dict(
name="LiftUp: Trener Personalny AI",
subtitle="Plan treningowy i dziennik",
keywords="siłownia,trening,ćwiczenia,fitness,siła,masa,odchudzanie,dom,ciężary,mięśnie,coach,gym,workout",
promo="Twój trener AI najpierw sprawdza dziennik treningowy. Poproś o zmianę ćwiczenia, a plan naprawdę się zmieni. 7 dni za darmo, przypomnienie dzień przed końcem.",
notes="• Nowy użytkownik? Od początku wybierz dowolnego z 6 trenerów premium – w ramach 7-dniowego bezpłatnego okresu próbnego\n• Aplikacja zamknięta w trakcie konfiguracji? Twoje odpowiedzi są zapisane – kontynuuj tam, gdzie przerwano",
desc=f"""LiftUp AI to aplikacja z trenerem personalnym, który przed odpowiedzią sprawdza Twój dziennik treningowy. Poproś trenera o zamianę ćwiczenia, a ćwiczenie w Twoim planie naprawdę się zmieni. Przesuń godzinę treningu, a przypomnienie przesunie się razem z nią. Powiedz o kontuzji albo o tym, co lubisz, a trener zapamięta to przy następnej propozycji.

Co robi Twój trener AI
• Przed odpowiedzią sprawdza potrzebne dane: ostatnie treningi, historię ciężarów dla każdego ćwiczenia, dzisiejszy trening, regenerację mięśni i dzisiejsze posiłki
• Zmienia ćwiczenia w Twoim planie tylko na Twoją prośbę i pokazuje na czacie, co zmienił
• Gdy zmienisz godzinę treningu, aktualizują się też przypomnienia
• Zapamiętuje do 30 rzeczy, które mu powiesz, np. kontuzjowane miejsce albo ćwiczenia, których unikasz – w każdej chwili możesz je usunąć
• Wybierz spośród 10 trenerów AI o różnym stylu (4 za darmo)

Plan i dziennik
• Dzisiejszy trening zależy od Twojego celu, doświadczenia, dostępnego sprzętu i regeneracji
• Zapisuj ciężar i powtórzenia w każdej serii; ostatni trening wyznacza następny proponowany ciężar
• Ponad 1300 ćwiczeń z instrukcjami według grup mięśni
• Minutnik przerw i przypomnienia o treningu

Dla Ciebie, jeśli
• Dopiero zaczynasz na siłowni i nie wiesz, jak ułożyć plan treningowy
• Chcesz śledzić postępy i dobierać ciężary bez płacenia trenerowi personalnemu
• Masz dość tłumaczenia swojego treningu chatbotowi AI za każdym razem od nowa

Uwaga: sama aplikacja jest na razie po angielsku (oraz po koreańsku i japońsku).

Za darmo
• Dziennik treningowy, serie i powtórzenia, ponad 1300 ćwiczeń, minutnik przerw i przypomnienia – bez limitu czasu
• Szybkie propozycje treningu i czat z trenerem AI, każde 3 razy dziennie
• 4 podstawowych trenerów AI

LiftUp Pro
• Nielimitowany czat z trenerem AI i planowanie treningów przez AI
• Wszystkich 10 trenerów AI
• Analiza posiłków ze zdjęcia (kalorie i składniki odżywcze) oraz propozycje posiłków pod Twój cel
• Statystyki tygodniowe i miesięczne, postęp 1RM, śledzenie regeneracji mięśni i propozycje ciężaru w progresywnym przeciążeniu
• Subskrypcje miesięczna i roczna zaczynają się od 1 tygodnia bezpłatnego okresu próbnego. Dostępny jest też jednorazowy zakup dożywotni

Szczegóły subskrypcji
• Płatność jest pobierana z konta Apple ID po potwierdzeniu zakupu
• Subskrypcja odnawia się automatycznie, chyba że zostanie anulowana co najmniej 24 godziny przed końcem bieżącego okresu
• Opłata za odnowienie jest pobierana w ciągu 24 godzin przed końcem bieżącego okresu
• Jeśli anulujesz w trakcie bezpłatnego okresu próbnego, nic nie zapłacisz
• Subskrypcją zarządzasz lub ją anulujesz w ustawieniach konta App Store po zakupie

Warunki korzystania: {TERMS}
Polityka prywatności: {PRIV}""")

L['cs'] = dict(
name="LiftUp: Osobní Trenér AI",
subtitle="Tréninkový plán a deník",
keywords="posilovna,trénink,cvičení,fitness,síla,svaly,hubnutí,doma,činky,kouč,gym,workout,cviky,kulturistika",
promo="Tvůj AI trenér si nejdřív přečte tvůj tréninkový deník. Požádej ho o výměnu cviku a plán se opravdu změní. 7 dní zdarma, připomenutí den před koncem.",
notes="• Jsi tu nový? Hned od začátku si vyber kteréhokoli ze 6 prémiových trenérů – v rámci 7denní zkušební verze zdarma\n• Aplikace se zavřela během nastavení? Tvoje odpovědi jsou uložené – pokračuj tam, kde jsi přestal",
desc=f"""LiftUp AI je aplikace s osobním trenérem, který si před odpovědí zkontroluje tvůj tréninkový deník. Požádej trenéra o výměnu cviku a cvik v tvém plánu se opravdu vymění. Posuň čas tréninku a připomenutí se posune s ním. Řekni mu o zranění nebo o tom, co máš rád, a trenér si to zapamatuje pro další návrh.

Co dělá tvůj AI trenér
• Před odpovědí zkontroluje potřebná data: poslední tréninky, historii vah u každého cviku, dnešní trénink, regeneraci svalů a dnešní jídla
• Cviky ve tvém plánu mění jen na tvou žádost a v chatu ukáže, co změnil
• Když změníš čas tréninku, aktualizují se i připomenutí
• Zapamatuje si až 30 věcí, které mu řekneš, například zraněné místo nebo cviky, kterým se vyhýbáš, a kdykoli je můžeš smazat
• Vyber si z 10 AI trenérů s různým stylem (4 zdarma)

Plán a deník
• Dnešní trénink vychází z tvého cíle, zkušeností, dostupného vybavení a regenerace
• Zapisuj váhu a opakování u každé série; poslední trénink určí další navrženou váhu
• Přes 1 300 cviků s návody podle svalových skupin
• Časovač pauzy a připomenutí tréninku

Hodí se pro tebe, pokud
• Teprve začínáš v posilovně a nevíš, jak si sestavit tréninkový plán
• Chceš sledovat pokrok a upravovat váhy bez placení osobního trenéra
• Už tě nebaví vysvětlovat svůj trénink AI chatbotu pokaždé znovu

Poznámka: Samotná aplikace je zatím v angličtině (a také v korejštině a japonštině).

Zdarma
• Tréninkový deník, série a opakování, přes 1 300 cviků, časovač pauzy a připomenutí – bez časového omezení
• Rychlé návrhy tréninku a chat s AI trenérem, obojí 3krát denně
• 4 základní AI trenéři

LiftUp Pro
• Neomezený chat s AI trenérem a plánování tréninků pomocí AI
• Všech 10 AI trenérů
• Analýza jídla z fotky (kalorie a živiny) a návrhy jídel podle tvého cíle
• Týdenní a měsíční statistiky, vývoj 1RM, sledování regenerace svalů a návrhy vah pro progresivní přetížení
• Měsíční a roční předplatné začíná 1týdenní zkušební verzí zdarma. K dispozici je i jednorázový doživotní nákup

Podrobnosti o předplatném
• Platba se strhne z tvého účtu Apple ID po potvrzení nákupu
• Předplatné se automaticky obnovuje, pokud ho nezrušíš alespoň 24 hodin před koncem aktuálního období
• Obnovení se účtuje během 24 hodin před koncem aktuálního období
• Když zrušíš během zkušební verze zdarma, nic nezaplatíš
• Předplatné můžeš po nákupu spravovat nebo zrušit v nastavení účtu App Store

Podmínky použití: {TERMS}
Zásady ochrany osobních údajů: {PRIV}""")

L['tr'] = dict(
name="LiftUp: Yapay Zeka Antrenör",
subtitle="Kişisel antrenör & spor planı",
keywords="fitness,salonu,programı,antrenman,egzersiz,ağırlık,kas,kilo,evde,koç,AI,gym,workout,vücut,geliştirme",
promo="Yapay zeka antrenörün önce antrenman kaydını okur. Bir hareketi değiştirmesini iste, programın gerçekten değişsin. 7 gün ücretsiz, bitmeden bir gün önce hatırlatma.",
notes="• Yeni misin? En baştan 6 premium antrenörden istediğini seç – 7 günlük ücretsiz denemeye dahil\n• Kurulum sırasında uygulamayı mı kapattın? Cevapların kaydedildi – kaldığın yerden devam et",
desc=f"""LiftUp AI, cevap vermeden önce antrenman kaydını kontrol eden bir kişisel antrenör uygulamasıdır. Antrenöründen bir hareketi değiştirmesini iste; programındaki hareket gerçekten değişir. Antrenman saatini değiştir; hatırlatma da onunla birlikte değişir. Bir sakatlığından ya da neyi sevdiğinden bahset; antrenörün bir sonraki önerisinde bunu hatırlar.

Yapay zeka antrenörün ne yapar
• Cevap vermeden önce gereken verileri kontrol eder: son antrenmanlar, hareket bazında ağırlık geçmişi, bugünün antrenmanı, kas toparlanması ve bugünkü öğünler
• Programındaki hareketleri yalnızca sen istediğinde değiştirir ve neyi değiştirdiğini sohbette gösterir
• Antrenman saatini değiştirdiğinde hatırlatmalar da güncellenir
• Ona söylediğin 30 şeye kadar bilgiyi hatırlar; örneğin sakat bölge ya da kaçındığın hareketler. Bunları istediğin zaman silebilirsin
• Farklı tarzlarda 10 yapay zeka antrenörü arasından seç (4'ü ücretsiz)

Program ve kayıt
• Bugünün antrenmanı hedefine, deneyimine, elindeki ekipmana ve toparlanmana göre hazırlanır
• Her set için ağırlık ve tekrar kaydet; son antrenmanın bir sonraki önerilen ağırlığı belirler
• Kas gruplarına göre anlatımlı 1.300'den fazla hareket
• Dinlenme zamanlayıcısı ve antrenman hatırlatmaları

Sana uygun, eğer
• Spor salonuna yeni başladıysan ve nasıl program yapacağını bilmiyorsan
• Kişisel antrenöre para ödemeden gelişimini takip edip ağırlıklarını ayarlamak istiyorsan
• Antrenmanını her seferinde bir yapay zeka sohbet botuna yeniden anlatmaktan sıkıldıysan

Not: Uygulamanın kendisi şimdilik İngilizce (ayrıca Korece ve Japonca).

Ücretsiz
• Antrenman kaydı, set ve tekrarlar, 1.300'den fazla hareket, dinlenme zamanlayıcısı ve hatırlatmalar – süre sınırı olmadan
• Hızlı antrenman önerileri ve yapay zeka antrenörüyle sohbet, her biri günde 3 kez
• 4 temel yapay zeka antrenörü

LiftUp Pro
• Sınırsız yapay zeka antrenör sohbeti ve yapay zeka ile antrenman planlama
• 10 yapay zeka antrenörünün tamamı
• Fotoğraftan öğün analizi (kalori ve besin değerleri) ve hedefine uygun öğün önerileri
• Haftalık ve aylık istatistikler, 1RM gelişimi, kas toparlanma takibi ve kademeli yüklenme için ağırlık önerileri
• Aylık ve yıllık abonelikler 1 haftalık ücretsiz denemeyle başlar. Tek seferlik ömür boyu satın alma da mevcuttur

Abonelik ayrıntıları
• Ödeme, satın alma onaylandığında Apple ID hesabından alınır
• Abonelik, mevcut dönemin bitiminden en az 24 saat önce iptal edilmezse otomatik olarak yenilenir
• Yenileme ücreti, mevcut dönemin bitiminden önceki 24 saat içinde alınır
• Ücretsiz deneme sırasında iptal edersen hiçbir ücret alınmaz
• Satın aldıktan sonra aboneliğini App Store hesap ayarlarından yönetebilir veya iptal edebilirsin

Kullanım Koşulları: {TERMS}
Gizlilik Politikası: {PRIV}""")

L['ar-SA'] = dict(
name="LiftUp: مدرب شخصي ذكاء اصطناعي",
subtitle="خطة تمارين وسجل الجيم",
keywords="جيم,رياضة,لياقة,عضلات,تخسيس,أوزان,المنزل,برنامج,تدريب,كمال,اجسام,كوتش,gym,workout,fitness",
promo="مدربك الذكي يقرأ سجل تمارينك أولًا. اطلب منه تغيير تمرين فيتغيّر برنامجك فعلًا. تجربة مجانية لمدة 7 أيام مع تذكير قبل انتهائها بيوم.",
notes="• جديد هنا؟ اختر من البداية أيًّا من المدربين المميزين الستة، ضمن التجربة المجانية لمدة 7 أيام\n• أغلقت التطبيق أثناء الإعداد؟ إجاباتك محفوظة، تابع من حيث توقفت",
desc=f"""LiftUp AI تطبيق مدرب شخصي يراجع سجل تمارينك قبل أن يجيب. اطلب من مدربك استبدال تمرين، فيتغيّر التمرين في برنامجك فعلًا. غيّر موعد تمرينك، فينتقل التذكير معه. أخبره بإصابة أو بما تحب، وسيتذكر ذلك في اقتراحه التالي.

ماذا يفعل مدربك الذكي
• قبل الإجابة يراجع البيانات التي يحتاجها: آخر التمارين، وسجل الأوزان لكل تمرين، وتمرين اليوم، وتعافي العضلات، ووجبات اليوم
• لا يستبدل تمارين برنامجك إلا إذا طلبت ذلك، ويعرض في المحادثة ما الذي غيّره
• عند تغيير موعد التمرين تتحدّث التذكيرات أيضًا
• يتذكر حتى 30 معلومة تخبره بها، مثل منطقة مصابة أو تمارين تتجنبها، ويمكنك حذفها في أي وقت
• اختر من بين 10 مدربين بالذكاء الاصطناعي بأساليب مختلفة (4 مجانًا)

البرنامج والسجل
• يُبنى تمرين اليوم على هدفك وخبرتك والأدوات المتاحة لديك وتعافيك
• سجّل الوزن والتكرارات لكل مجموعة، وتحدد حصتك الأخيرة الوزن المقترح التالي
• أكثر من 1300 تمرين مع شرح حسب المجموعة العضلية
• مؤقت راحة وتذكيرات بالتمرين

مناسب لك إذا كنت
• بدأت الجيم حديثًا ولا تعرف كيف تبني برنامجًا
• تريد متابعة تقدمك وضبط الأوزان دون الدفع لمدرب شخصي
• سئمت من شرح تمارينك لروبوت محادثة ذكي في كل مرة

ملاحظة: واجهة التطبيق حاليًا باللغة الإنجليزية (وكذلك الكورية واليابانية).

مجانًا
• سجل التمارين والمجموعات والتكرارات، وأكثر من 1300 تمرين، ومؤقت الراحة والتذكيرات، دون حد زمني
• اقتراحات تمرين سريعة ومحادثة مع المدرب الذكي، 3 مرات يوميًا لكل منهما
• 4 مدربين أساسيين بالذكاء الاصطناعي

LiftUp Pro
• محادثة غير محدودة مع المدرب الذكي وتخطيط تمارين بالذكاء الاصطناعي
• جميع المدربين العشرة
• تحليل الوجبات بالصور (السعرات والعناصر الغذائية) واقتراح وجبات تناسب هدفك
• إحصاءات أسبوعية وشهرية، وتطور 1RM، ومتابعة تعافي العضلات، واقتراحات أوزان للتحميل التدريجي
• يبدأ الاشتراكان الشهري والسنوي بتجربة مجانية لمدة أسبوع، ويتوفر أيضًا شراء لمرة واحدة مدى الحياة

تفاصيل الاشتراك
• يُخصم المبلغ من حساب Apple ID عند تأكيد الشراء
• يتجدد الاشتراك تلقائيًا ما لم يُلغَ قبل 24 ساعة على الأقل من نهاية الفترة الحالية
• تُحتسب رسوم التجديد خلال 24 ساعة قبل نهاية الفترة الحالية
• إذا ألغيت خلال التجربة المجانية فلن يُخصم منك شيء
• يمكنك إدارة الاشتراك أو إلغاؤه من إعدادات حساب App Store بعد الشراء

شروط الاستخدام: {TERMS}
سياسة الخصوصية: {PRIV}""")

L['nl-NL'] = dict(
name="LiftUp: AI Fitness Coach",
subtitle="Trainingsschema & sportschool",
keywords="krachttraining,workout,oefeningen,thuis,gewichten,spieren,logboek,gym,afvallen,schema,fitnessapp,pt",
promo="Je AI-coach leest eerst je trainingslogboek. Vraag hem een oefening te wisselen en je schema verandert echt. 7 dagen gratis, herinnering de dag voor het einde.",
notes="• Nieuw? Kies meteen een van de 6 premiumcoaches – inbegrepen in de gratis proefperiode van 7 dagen\n• App gesloten tijdens het instellen? Je antwoorden zijn bewaard – ga verder waar je gebleven was",
desc=f"""LiftUp AI is een personal trainer-app die eerst je trainingslogboek bekijkt voordat hij antwoordt. Vraag je coach een oefening te vervangen en de oefening in je schema wordt echt vervangen. Verplaats je trainingstijd en de herinnering schuift mee. Vertel over een blessure of wat je leuk vindt, en je coach onthoudt het voor de volgende suggestie.

Wat je AI-coach doet
• Voor hij antwoordt, bekijkt hij de gegevens die nodig zijn: recente trainingen, gewichtsverloop per oefening, de training van vandaag, spierherstel en de maaltijden van vandaag
• Hij vervangt oefeningen in je schema alleen als jij erom vraagt, en laat in de chat zien wat hij heeft aangepast
• Als je je trainingstijd wijzigt, worden ook je herinneringen bijgewerkt
• Hij onthoudt tot 30 dingen die je vertelt, zoals een geblesseerde plek of oefeningen die je vermijdt, en je kunt ze altijd verwijderen
• Kies uit 10 AI-coaches met elk een eigen stijl (4 gratis)

Schema en logboek
• De training van vandaag is afgestemd op je doel, ervaring, beschikbare materialen en herstel
• Leg gewicht en herhalingen vast voor elke set; je laatste training bepaalt het volgende voorgestelde gewicht
• Meer dan 1.300 oefeningen met uitleg per spiergroep
• Rusttimer en trainingsherinneringen

Iets voor jou als je
• Net bent begonnen in de sportschool en niet weet hoe je een schema opbouwt
• Je vooruitgang wilt volgen en gewichten wilt aanpassen zonder een personal trainer te betalen
• Het zat bent om je training elke keer opnieuw aan een AI-chatbot uit te leggen

Let op: de app zelf is voorlopig in het Engels (en ook in het Koreaans en Japans).

Gratis
• Trainingslogboek, sets en herhalingen, meer dan 1.300 oefeningen, rusttimer en herinneringen – zonder tijdslimiet
• Snelle trainingssuggesties en chatten met de AI-coach, elk 3 keer per dag
• 4 basis-AI-coaches

LiftUp Pro
• Onbeperkt chatten met de AI-coach en AI-trainingsplanning
• Alle 10 AI-coaches
• Maaltijdanalyse via foto (calorieën en voedingsstoffen) en maaltijdsuggesties voor je doel
• Week- en maandstatistieken, 1RM-verloop, spierherstel en gewichtssuggesties voor progressieve overload
• Maand- en jaarabonnementen beginnen met een gratis proefperiode van 1 week. Een eenmalige lifetime-aankoop is ook mogelijk

Abonnementsinformatie
• De betaling wordt bij bevestiging van de aankoop in rekening gebracht via je Apple ID-account
• Het abonnement wordt automatisch verlengd, tenzij het minstens 24 uur voor het einde van de huidige periode wordt opgezegd
• De verlenging wordt binnen 24 uur voor het einde van de huidige periode in rekening gebracht
• Zeg je op tijdens de gratis proefperiode, dan betaal je niets
• Beheer of annuleer je abonnement na aankoop in de instellingen van je App Store-account

Gebruiksvoorwaarden: {TERMS}
Privacybeleid: {PRIV}""")

# fr-CA: fr-FR(1차) 설명을 캐나다 표현(entraîneur)으로. 캐나다 기본 언어는 en-CA·fr-CA — 둘 다 없으면 en-GB 가 보인다.
_FR = os.path.join(os.path.dirname(os.path.abspath(__file__)), 'fr_FR_description.txt')
_fr = open(_FR, encoding='utf8').read().rstrip('\n')
for a, b in [("app de coach personnel", "app d'entraîneur personnel"), ("votre coach", "votre entraîneur"),
             ("Votre coach", "Votre entraîneur"), ("coachs IA", "entraîneurs IA"), ("coach IA", "entraîneur IA"),
             ("payer un coach", "payer un entraîneur"), ("Vous débutez en salle", "Vous débutez au gym")]:
    _fr = _fr.replace(a, b)
L['fr-CA'] = dict(
name="LiftUp Entraîneur personnel IA",
subtitle="Coach sportif et musculation",
keywords="salle,gym,entraînement,séance,maison,carnet,muscu,poids,force,fitness,exercices,programme,workout",
promo="Votre entraîneur IA lit d'abord votre carnet. Demandez-lui de changer un exercice : votre programme change vraiment. Essai gratuit de 7 jours, rappel la veille.",
notes="• Nouveau? Choisissez dès le départ l'un des 6 entraîneurs premium, inclus dans l'essai gratuit de 7 jours\n• Vous avez fermé l'app pendant la configuration? Vos réponses sont enregistrées : reprenez là où vous étiez",
desc=_fr)

errs = []
for loc, d in L.items():
    names = set((d['name'] + ' ' + d['subtitle']).lower().replace(':', ' ').replace('&', ' ').split())
    kws = d['keywords'].split(',')
    rep = [k for k in kws if k.lower() in names]
    dup = sorted({k for k in kws if kws.count(k) > 1})
    lim = dict(name=30, subtitle=30, keywords=100, promo=170, notes=4000, desc=4000)
    for k, m in lim.items():
        if len(d[k]) > m: errs.append(f"{loc} {k} {len(d[k])}>{m}")
    if rep: errs.append(f"{loc} keyword repeats name/subtitle {rep}")
    if dup: errs.append(f"{loc} duplicate keywords {dup}")
    for must in ('LiftUp', TERMS, PRIV, '24'):
        if must not in d['desc'] and must not in d['name']: errs.append(f"{loc} desc missing {must[:20]}")
    if 'coach' in d['desc'] and loc == 'fr-CA' and 'coach IA' in d['desc']: errs.append('fr-CA still has coach IA')
    print(f"{loc:6} name={len(d['name'])} sub={len(d['subtitle'])} kw={len(d['keywords'])} promo={len(d['promo'])} desc={len(d['desc'])}")
    if OUT != '-':
        p = os.path.join(OUT, loc); os.makedirs(p, exist_ok=True)
        files = dict(name=d['name'], subtitle=d['subtitle'], keywords=d['keywords'], promotional_text=d['promo'],
                     release_notes=d['notes'], description=d['desc'], marketing_url='https://liftupai.net/en',
                     privacy_url=PRIV, support_url='https://liftupai.net')
        for f, v in files.items():
            open(os.path.join(p, f + '.txt'), 'w', encoding='utf8').write(v + ('\n' if f in ('description',) else ''))
print('ERRORS', errs if errs else 'none')
