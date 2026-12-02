import os, sys, json
OUT = sys.argv[1]
TERMS = "https://relic-baboon-412.notion.site/AI-278766a8bb4680b884ccd0de8c31f6e0?pvs=74"
PRIV = "https://liftupai.net/en/privacy"
L = {}

L['de-DE'] = dict(
name="LiftUp: KI Personal Trainer",
subtitle="Fitness Coach & Trainingsplan",
keywords="Krafttraining,Gym,Workout,Muskelaufbau,Fitnessstudio,Trainingstagebuch,Übungen,Heimtraining,Gewichte",
promo="Dein KI-Coach liest zuerst dein Trainingsprotokoll. Bitte ihn, eine Übung zu tauschen – dein Plan ändert sich wirklich. 7 Tage gratis, Erinnerung am Tag vor Ende.",
notes="• Neu hier? Wähle von Anfang an einen der 6 Premium-Coaches – in der 7-tägigen Gratis-Testphase enthalten\n• App während der Einrichtung geschlossen? Deine Antworten bleiben gespeichert – mach genau dort weiter",
desc=f"""LiftUp AI ist eine Personal-Trainer-App, die zuerst dein Trainingsprotokoll prüft und dann antwortet. Bitte deinen Coach, eine Übung zu ersetzen – und die Übung in deinem Plan wird wirklich ausgetauscht. Verschiebe deine Trainingszeit – und die Erinnerung zieht mit. Erzähl von einer Verletzung oder was du gern trainierst, und dein Coach merkt es sich für den nächsten Vorschlag.

Was dein KI-Coach macht
• Vor jeder Antwort prüft er die nötigen Daten: letzte Workouts, Gewichtsverlauf pro Übung, das heutige Training, Muskelregeneration und heutige Mahlzeiten
• Er tauscht Übungen in deinem Plan nur, wenn du darum bittest, und zeigt im Chat, was er geändert hat
• Wenn du deine Trainingszeit änderst, wird auch die Erinnerung angepasst
• Er merkt sich bis zu 30 Dinge, die du ihm sagst – etwa eine verletzte Stelle oder Übungen, die du meidest – und du kannst sie jederzeit löschen
• Wähle aus 10 KI-Coaches mit unterschiedlichem Stil (4 kostenlos)

Trainingsplan und Protokoll
• Dein heutiges Training richtet sich nach Ziel, Erfahrung, verfügbarer Ausrüstung und Regeneration
• Gewicht und Wiederholungen für jeden Satz eintragen; deine letzte Einheit bestimmt das nächste vorgeschlagene Gewicht
• Über 1.300 Übungen mit Anleitungen nach Muskelgruppe
• Pausentimer und Trainingserinnerungen

Passt zu dir, wenn du
• gerade im Fitnessstudio angefangen hast und nicht weißt, wie du einen Trainingsplan aufbaust
• Fortschritt und passende Gewichte willst, ohne einen Personal Trainer zu bezahlen
• es leid bist, einem KI-Chatbot jedes Mal dein Training neu zu erklären

Hinweis: Die App selbst ist derzeit auf Englisch (außerdem Koreanisch und Japanisch).

Kostenlos
• Trainingsprotokoll, Sätze und Wiederholungen, über 1.300 Übungen, Pausentimer und Erinnerungen – ohne Zeitlimit
• Schnelle Trainingsvorschläge und KI-Coach-Chat, jeweils 3-mal pro Tag
• 4 Basis-KI-Coaches

LiftUp Pro
• Unbegrenzter KI-Coach-Chat und KI-Trainingsplanung
• Alle 10 KI-Coaches
• Foto-Analyse von Mahlzeiten (Kalorien und Nährstoffe) und Essensvorschläge passend zu deinem Ziel
• Wochen- und Monatsstatistiken, 1RM-Verlauf, Muskelregeneration und Gewichtsvorschläge für progressive Überlastung
• Monats- und Jahresabo starten mit einer 1-wöchigen kostenlosen Testphase. Ein einmaliger Lifetime-Kauf ist ebenfalls möglich

Abodetails
• Die Zahlung wird bei Kaufbestätigung deinem Apple-ID-Konto belastet
• Abos verlängern sich automatisch, wenn sie nicht mindestens 24 Stunden vor Ende des aktuellen Zeitraums gekündigt werden
• Die Verlängerung wird innerhalb von 24 Stunden vor Ende des aktuellen Zeitraums berechnet
• Kündigst du während der kostenlosen Testphase, wird nichts berechnet
• Abos verwaltest oder kündigst du nach dem Kauf in den Einstellungen deines App-Store-Kontos

Nutzungsbedingungen: {TERMS}
Datenschutzerklärung: {PRIV}""")

L['fr-FR'] = dict(
name="LiftUp : Coach Sportif IA",
subtitle="Programme musculation & suivi",
keywords="entraîneur,personnel,salle,sport,fitness,entraînement,séance,maison,carnet,muscu,gym,poids,force",
promo="Votre coach IA lit d'abord votre carnet. Demandez-lui de changer un exercice : votre programme change vraiment. Essai gratuit de 7 jours, rappel la veille de la fin.",
notes="• Nouveau ? Choisissez dès le départ l'un des 6 coachs premium, inclus dans l'essai gratuit de 7 jours\n• Vous avez fermé l'app pendant la configuration ? Vos réponses sont enregistrées : reprenez là où vous en étiez",
desc=f"""LiftUp AI est une app de coach personnel qui consulte votre carnet d'entraînement avant de répondre. Demandez à votre coach de remplacer un exercice : l'exercice de votre programme change vraiment. Changez votre heure d'entraînement : le rappel suit. Parlez-lui d'une blessure ou de ce que vous aimez, il s'en souviendra pour la prochaine suggestion.

Ce que fait votre coach IA
• Avant de répondre, il vérifie les données utiles : séances récentes, évolution des charges par exercice, séance du jour, récupération musculaire et repas du jour
• Il ne remplace un exercice de votre programme que si vous le demandez, et montre dans le chat ce qu'il a modifié
• Changer votre heure d'entraînement met aussi à jour vos rappels
• Il retient jusqu'à 30 informations que vous lui donnez, comme une zone blessée ou des exercices à éviter, et vous pouvez les supprimer à tout moment
• 10 coachs IA au style différent (4 gratuits)

Programme et suivi
• La séance du jour s'adapte à votre objectif, votre niveau, votre matériel et votre récupération
• Notez charge et répétitions pour chaque série ; votre dernière séance fixe la prochaine charge suggérée
• Plus de 1 300 exercices avec explications par groupe musculaire
• Minuteur de repos et rappels d'entraînement

Pour vous si
• Vous débutez en salle et ne savez pas construire un programme
• Vous voulez suivre vos progrès et ajuster vos charges sans payer un coach
• Vous en avez assez de réexpliquer votre entraînement à un chatbot IA à chaque fois

Remarque : l'app elle-même est pour l'instant en anglais (ainsi qu'en coréen et en japonais).

Gratuit
• Carnet d'entraînement, séries et répétitions, plus de 1 300 exercices, minuteur de repos et rappels, sans limite de durée
• Suggestions de séance rapides et chat avec le coach IA, 3 fois par jour chacun
• 4 coachs IA de base

LiftUp Pro
• Chat avec le coach IA et programmes IA illimités
• Les 10 coachs IA
• Analyse de repas en photo (calories et nutriments) et suggestions de repas selon votre objectif
• Statistiques hebdomadaires et mensuelles, évolution du 1RM, suivi de la récupération musculaire et suggestions de charge en surcharge progressive
• Les abonnements mensuel et annuel commencent par un essai gratuit d'une semaine. Un achat unique à vie est aussi proposé

Détails de l'abonnement
• Le paiement est débité de votre compte Apple ID à la confirmation de l'achat
• L'abonnement se renouvelle automatiquement sauf s'il est résilié au moins 24 heures avant la fin de la période en cours
• Le renouvellement est facturé dans les 24 heures précédant la fin de la période en cours
• Si vous résiliez pendant l'essai gratuit, rien ne vous est facturé
• Gérez ou résiliez votre abonnement dans les réglages de votre compte App Store après l'achat

Conditions d'utilisation : {TERMS}
Politique de confidentialité : {PRIV}""")

ES = dict(
name="LiftUp: Entrenador Personal IA",
subtitle="Rutinas de gimnasio y fitness",
keywords="gym,ejercicio,entrenamiento,pesas,musculación,casa,registro,coach,fuerza,plan,workout,tracker",
promo="Tu entrenador IA revisa primero tu registro. Pídele cambiar un ejercicio y tu plan cambia de verdad. Prueba gratis de 7 días, con aviso el día antes de que termine.",
notes="• ¿Eres nuevo? Elige desde el principio cualquiera de los 6 entrenadores premium, incluidos en la prueba gratis de 7 días\n• ¿Cerraste la app durante la configuración? Tus respuestas se guardan: sigue justo donde lo dejaste",
desc=f"""LiftUp AI es una app de entrenador personal que revisa tu registro de entrenamientos antes de responder. Pídele que cambie un ejercicio y el ejercicio de tu plan cambia de verdad. Cambia tu hora de entrenamiento y el recordatorio se mueve con ella. Cuéntale una lesión o lo que te gusta, y lo recordará para la próxima sugerencia.

Qué hace tu entrenador IA
• Antes de responder, revisa los datos que necesita: entrenamientos recientes, historial de peso por ejercicio, el entrenamiento de hoy, recuperación muscular y comidas de hoy
• Solo cambia ejercicios de tu plan cuando se lo pides, y te muestra en el chat qué cambió
• Si cambias tu hora de entrenamiento, también se actualizan los recordatorios
• Recuerda hasta 30 cosas que le digas, como una zona lesionada o ejercicios que evitas, y puedes borrarlas cuando quieras
• Elige entre 10 entrenadores IA con estilos distintos (4 gratis)

Plan y registro
• El entrenamiento de hoy se arma según tu objetivo, experiencia, equipo disponible y recuperación
• Registra peso y repeticiones de cada serie; tu última sesión define el siguiente peso sugerido
• Más de 1.300 ejercicios con guías por grupo muscular
• Temporizador de descanso y recordatorios de entrenamiento

Ideal si
• Acabas de empezar en el gimnasio y no sabes cómo armar una rutina
• Quieres seguir tu progreso y ajustar los pesos sin pagar un entrenador personal
• Te cansaste de volver a explicarle tu entrenamiento a un chatbot de IA cada vez

Nota: por ahora la app está en inglés (también en coreano y japonés).

Gratis
• Registro de entrenamientos, series y repeticiones, más de 1.300 ejercicios, temporizador de descanso y recordatorios, sin límite de tiempo
• Sugerencias rápidas de entrenamiento y chat con el entrenador IA, 3 veces al día cada uno
• 4 entrenadores IA básicos

LiftUp Pro
• Chat con el entrenador IA y planificación con IA ilimitados
• Los 10 entrenadores IA
• Análisis de comidas por foto (calorías y nutrientes) y sugerencias de comidas según tu objetivo
• Estadísticas semanales y mensuales, evolución del 1RM, seguimiento de la recuperación muscular y sugerencias de peso con sobrecarga progresiva
• Los planes mensual y anual empiezan con 1 semana de prueba gratis. También hay una compra única de por vida

Detalles de la suscripción
• El pago se carga a tu cuenta de Apple ID al confirmar la compra
• La suscripción se renueva automáticamente salvo que se cancele al menos 24 horas antes del final del periodo actual
• La renovación se cobra dentro de las 24 horas previas al final del periodo actual
• Si cancelas durante la prueba gratis, no se te cobra nada
• Gestiona o cancela tu suscripción en los ajustes de tu cuenta de App Store después de la compra

Términos de uso: {TERMS}
Política de privacidad: {PRIV}""")
L['es-MX'] = ES
L['es-ES'] = dict(ES)

L['pt-BR'] = dict(
name="LiftUp: Personal Trainer IA",
subtitle="Treino de academia e fitness",
keywords="musculação,exercícios,ficha,casa,registro,coach,força,hipertrofia,gym,plano,rotina,workout,treinador",
promo="Seu coach de IA lê primeiro seu histórico de treinos. Peça para trocar um exercício e seu plano muda de verdade. Teste grátis de 7 dias, com aviso um dia antes do fim.",
notes="• Novo por aqui? Escolha desde o início qualquer um dos 6 treinadores premium, incluídos no teste grátis de 7 dias\n• Fechou o app durante a configuração? Suas respostas ficam salvas: continue de onde parou",
desc=f"""LiftUp AI é um app de personal trainer que confere seu histórico de treinos antes de responder. Peça para trocar um exercício e o exercício do seu plano muda de verdade. Mude o horário do treino e o lembrete muda junto. Conte sobre uma lesão ou do que você gosta, e ele lembra na próxima sugestão.

O que seu coach de IA faz
• Antes de responder, confere os dados necessários: treinos recentes, histórico de carga por exercício, o treino de hoje, recuperação muscular e refeições do dia
• Só troca exercícios do seu plano quando você pede, e mostra no chat o que mudou
• Mudar o horário do treino também atualiza os lembretes
• Guarda até 30 coisas que você conta, como uma região lesionada ou exercícios que você evita, e você pode apagar quando quiser
• Escolha entre 10 coaches de IA com estilos diferentes (4 grátis)

Plano e registro
• O treino de hoje é montado conforme seu objetivo, experiência, equipamento disponível e recuperação
• Registre carga e repetições de cada série; a última sessão define a próxima carga sugerida
• Mais de 1.300 exercícios com instruções por grupo muscular
• Cronômetro de descanso e lembretes de treino

Para você se
• Acabou de começar na academia e não sabe montar uma ficha de treino
• Quer acompanhar a evolução e ajustar as cargas sem pagar um personal
• Cansou de explicar seu treino de novo para um chatbot de IA toda vez

Observação: por enquanto o app está em inglês (também em coreano e japonês).

Grátis
• Registro de treinos, séries e repetições, mais de 1.300 exercícios, cronômetro de descanso e lembretes, sem limite de tempo
• Sugestões rápidas de treino e chat com o coach de IA, 3 vezes por dia cada
• 4 coaches de IA básicos

LiftUp Pro
• Chat com o coach de IA e planejamento com IA ilimitados
• Todos os 10 coaches de IA
• Análise de refeições por foto (calorias e nutrientes) e sugestões de refeição para o seu objetivo
• Estatísticas semanais e mensais, evolução do 1RM, acompanhamento da recuperação muscular e sugestões de carga com sobrecarga progressiva
• Os planos mensal e anual começam com 1 semana de teste grátis. Também há uma compra vitalícia única

Detalhes da assinatura
• O pagamento é cobrado na sua conta Apple ID na confirmação da compra
• A assinatura é renovada automaticamente, a menos que seja cancelada pelo menos 24 horas antes do fim do período atual
• A renovação é cobrada nas 24 horas anteriores ao fim do período atual
• Se cancelar durante o teste grátis, nada é cobrado
• Gerencie ou cancele a assinatura nos ajustes da sua conta da App Store após a compra

Termos de uso: {TERMS}
Política de privacidade: {PRIV}""")

L['it'] = dict(
name="LiftUp: Personal Trainer IA",
subtitle="Allenatore e schede palestra",
keywords="allenamento,fitness,esercizi,coach,pesi,casa,diario,muscoli,forza,gym,programma,workout,tracker",
promo="Il tuo coach IA legge prima il tuo diario. Chiedigli di cambiare un esercizio e la scheda cambia davvero. Prova gratuita di 7 giorni, avviso il giorno prima della fine.",
notes="• Nuovo utente? Scegli fin dall'inizio uno dei 6 coach premium, inclusi nella prova gratuita di 7 giorni\n• Hai chiuso l'app durante la configurazione? Le risposte restano salvate: riprendi da dove avevi lasciato",
desc=f"""LiftUp AI è un'app di personal trainer che controlla il tuo diario di allenamento prima di rispondere. Chiedi al tuo coach di sostituire un esercizio e l'esercizio nella tua scheda cambia davvero. Cambia l'orario dell'allenamento e il promemoria si sposta. Parlagli di un infortunio o di cosa ti piace, e se ne ricorderà al prossimo suggerimento.

Cosa fa il tuo coach IA
• Prima di rispondere controlla i dati che servono: allenamenti recenti, andamento dei carichi per esercizio, allenamento di oggi, recupero muscolare e pasti di oggi
• Sostituisce gli esercizi della scheda solo se glielo chiedi, e mostra in chat cosa ha cambiato
• Se cambi l'orario dell'allenamento, si aggiornano anche i promemoria
• Ricorda fino a 30 cose che gli dici, come una zona infortunata o esercizi che eviti, e puoi cancellarle quando vuoi
• Scegli tra 10 coach IA con stili diversi (4 gratuiti)

Scheda e diario
• L'allenamento di oggi si basa su obiettivo, esperienza, attrezzatura disponibile e recupero
• Registra carico e ripetizioni di ogni serie; l'ultima sessione decide il prossimo carico suggerito
• Oltre 1.300 esercizi con guide per gruppo muscolare
• Timer di recupero e promemoria di allenamento

Fa per te se
• Hai appena iniziato in palestra e non sai come costruire una scheda
• Vuoi seguire i progressi e regolare i carichi senza pagare un personal trainer
• Sei stanco di rispiegare ogni volta il tuo allenamento a un chatbot IA

Nota: per ora l'app è in inglese (oltre che in coreano e giapponese).

Gratis
• Diario di allenamento, serie e ripetizioni, oltre 1.300 esercizi, timer di recupero e promemoria, senza limiti di tempo
• Suggerimenti rapidi di allenamento e chat con il coach IA, 3 volte al giorno ciascuno
• 4 coach IA di base

LiftUp Pro
• Chat con il coach IA e programmazione IA illimitate
• Tutti i 10 coach IA
• Analisi dei pasti da foto (calorie e nutrienti) e suggerimenti di pasti per il tuo obiettivo
• Statistiche settimanali e mensili, andamento dell'1RM, monitoraggio del recupero muscolare e suggerimenti di carico in sovraccarico progressivo
• I piani mensile e annuale iniziano con 1 settimana di prova gratuita. È disponibile anche un acquisto unico a vita

Dettagli dell'abbonamento
• Il pagamento viene addebitato sul tuo account Apple ID alla conferma dell'acquisto
• L'abbonamento si rinnova automaticamente se non viene annullato almeno 24 ore prima della fine del periodo in corso
• Il rinnovo viene addebitato entro le 24 ore precedenti la fine del periodo in corso
• Se annulli durante la prova gratuita, non ti viene addebitato nulla
• Gestisci o annulla l'abbonamento nelle impostazioni del tuo account App Store dopo l'acquisto

Termini di utilizzo: {TERMS}
Informativa sulla privacy: {PRIV}""")

L['zh-Hant'] = dict(
name="LiftUp：AI 健身教練",
subtitle="AI 私人教練・重訓菜單・健身紀錄",
keywords="健身,重訓,運動,訓練,增肌,減脂,減重,居家,健身房,教練,課表,肌力,啞鈴,深蹲,臥推,硬舉,有氧,體態,健身日記,運動日誌,workout,gym,tracker,fitness,1RM",
promo="AI 教練會先查看你的訓練紀錄再回答。請它替換動作，課表就會真的更新。月訂閱與年訂閱皆含 7 天免費試用，結束前一天會通知你。",
notes="• 新用戶？一開始就能從 6 位進階教練中任選，包含在 7 天免費試用內\n• 設定途中關閉了 App？你的回答會保留，下次從中斷處繼續",
desc=f"""LiftUp AI 是一款會先查看你的訓練紀錄再回答的私人教練 App。請教練替換某個動作，課表裡的動作就會真的換掉。改了訓練時間，提醒也會跟著調整。告訴它你的傷勢或喜好，下次建議時它都會記得。

AI 教練會做的事
• 回答前先查看需要的資料：最近的訓練、各動作的重量紀錄、今天的課表、肌肉恢復狀態和今天的飲食
• 只有在你要求時才替換課表中的動作，並在聊天中告訴你改了什麼
• 更改訓練時間時，提醒時間也會一起更新
• 最多記住你說過的 30 件事，例如受傷部位或想避開的動作，隨時都能刪除
• 10 位不同風格的 AI 教練可選（4 位免費）

課表與紀錄
• 依照你的目標、經驗、可用器材和恢復狀態安排今天的訓練
• 記錄每一組的重量與次數，上一次的訓練會決定下次建議的重量
• 超過 1,300 個動作，依肌群附動作教學
• 組間休息計時器與訓練提醒

適合這樣的你
• 剛開始上健身房，不知道怎麼安排課表
• 想追蹤進步、調整重量，但不想花錢請私人教練
• 受夠了每次都要重新跟 AI 聊天機器人解釋自己的訓練

注意：App 介面目前為英文（另有韓文、日文）。

免費
• 訓練紀錄、組數與次數、超過 1,300 個動作的資料庫、休息計時器與提醒，無使用期限
• 快速訓練建議與 AI 教練聊天，各每天 3 次
• 4 位基本 AI 教練

LiftUp Pro
• 無限次 AI 教練聊天與 AI 課表規劃
• 全部 10 位 AI 教練
• 拍照分析餐點的熱量與營養素，並依目標推薦餐點
• 每週、每月統計，1RM 趨勢，肌肉恢復追蹤與漸進式超負荷重量建議
• 月訂閱與年訂閱皆從 1 週免費試用開始，也提供一次性終身購買

訂閱說明
• 確認購買時，款項將從你的 Apple ID 帳號扣款
• 除非在目前週期結束前至少 24 小時取消，否則訂閱會自動續訂
• 續訂費用會在目前週期結束前 24 小時內扣款
• 在免費試用期間取消則不會被收費
• 購買後可在 App Store 帳號設定中管理或取消訂閱

使用條款：{TERMS}
隱私權政策：{PRIV}""")

errs = []
for loc, d in L.items():
    names = set((d['name'] + ' ' + d['subtitle']).lower().replace(':', ' ').replace('：',' ').replace('&',' ').split())
    kws = d['keywords'].split(',')
    rep = [k for k in kws if k.lower() in names]
    lim = dict(name=30, subtitle=30, keywords=100, promo=170, notes=4000, desc=4000)
    for k, m in lim.items():
        if len(d[k]) > m: errs.append(f"{loc} {k} {len(d[k])}>{m}")
    if any(' ' in k for k in kws if not loc.startswith('zh')): pass
    print(f"{loc:8} name={len(d['name'])} sub={len(d['subtitle'])} kw={len(d['keywords'])} promo={len(d['promo'])} desc={len(d['desc'])} repeat={rep}")
    if OUT != '-':
        p = os.path.join(OUT, loc); os.makedirs(p, exist_ok=True)
        files = dict(name=d['name'], subtitle=d['subtitle'], keywords=d['keywords'], promotional_text=d['promo'],
                     release_notes=d['notes'], description=d['desc'], marketing_url='https://liftupai.net/en',
                     privacy_url=PRIV, support_url='https://liftupai.net')
        for f, v in files.items():
            open(os.path.join(p, f + '.txt'), 'w', encoding='utf8').write(v + ('\n' if f in ('description',) else ''))
print('ERRORS', errs if errs else 'none')
