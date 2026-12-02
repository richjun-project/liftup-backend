import sys, os, runpy
OUT = sys.argv[1]
sys.argv = ['gen.py', '-']
import io, contextlib
with contextlib.redirect_stdout(io.StringIO()):
    g = runpy.run_path(os.path.join(os.path.dirname(os.path.abspath(__file__)), 'gen.py'))
L, TERMS, PRIV = g['L'], g['TERMS'], g['PRIV']
MAP = {'de-DE': 'de-DE', 'fr-FR': 'fr-FR', 'es-MX': 'es-419', 'es-ES': 'es-ES', 'pt-BR': 'pt-BR', 'it': 'it-IT', 'zh-Hant': 'zh-TW'}
CUT = {'de-DE': 'Abodetails', 'fr-FR': "Détails de l'abonnement", 'es-MX': 'Detalles de la suscripción', 'es-ES': 'Detalles de la suscripción',
       'pt-BR': 'Detalhes da assinatura', 'it': "Dettagli dell'abbonamento", 'zh-Hant': '訂閱說明'}
TRIAL = {'de-DE': '1-wöchigen', 'fr-FR': "essai gratuit d'une semaine", 'es-MX': '1 semana de prueba', 'es-ES': '1 semana de prueba',
         'pt-BR': '1 semana de teste', 'it': '1 settimana di prova', 'zh-Hant': '1 週免費試用'}
PRO = {
'de-DE': ("So funktioniert Pro", ["Pro gibt es als Monats-, Jahres- und Lifetime-Option", "Preis, Zugangsdauer und ob sich ein Plan automatisch verlängert, siehst du auf dem Kaufbildschirm und beim Google-Play-Checkout", "Die Zahlung wird bei Kaufbestätigung deinem Google-Play-Konto belastet. Automatisch verlängernde Pläne kannst du jederzeit in den Google-Play-Abo-Einstellungen verwalten oder kündigen"], "Nutzungsbedingungen: ", "Datenschutzerklärung: "),
'fr-FR': ("Fonctionnement de Pro", ["Pro existe en formule mensuelle, annuelle et à vie", "Le prix, la durée d'accès et le renouvellement automatique éventuel sont indiqués sur l'écran d'achat et lors du paiement Google Play", "Le paiement est débité de votre compte Google Play à la confirmation de l'achat. Les formules à renouvellement automatique se gèrent ou se résilient à tout moment dans les abonnements Google Play"], "Conditions d'utilisation : ", "Politique de confidentialité : "),
'es-MX': ("Cómo funciona Pro", ["Pro está disponible en plan mensual, anual y de por vida", "El precio, el periodo de acceso y si el plan se renueva automáticamente se muestran en la pantalla de compra y en el pago de Google Play", "El pago se carga a tu cuenta de Google Play al confirmar la compra. Los planes con renovación automática se gestionan o cancelan cuando quieras en las suscripciones de Google Play"], "Términos de uso: ", "Política de privacidad: "),
'pt-BR': ("Como funciona o Pro", ["O Pro tem opções mensal, anual e vitalícia", "Preço, período de acesso e se o plano renova automaticamente aparecem na tela de compra e no pagamento do Google Play", "O pagamento é cobrado na sua conta do Google Play na confirmação da compra. Planos com renovação automática podem ser gerenciados ou cancelados a qualquer momento nas assinaturas do Google Play"], "Termos de uso: ", "Política de privacidade: "),
'it': ("Come funziona Pro", ["Pro è disponibile in versione mensile, annuale e a vita", "Prezzo, durata dell'accesso e rinnovo automatico sono indicati nella schermata di acquisto e nel pagamento Google Play", "Il pagamento viene addebitato sul tuo account Google Play alla conferma dell'acquisto. I piani a rinnovo automatico si gestiscono o annullano in qualsiasi momento negli abbonamenti Google Play"], "Termini di utilizzo: ", "Informativa sulla privacy: "),
'zh-Hant': ("Pro 方案說明", ["提供月方案、年方案與終身方案", "價格、使用期間以及是否自動續訂，都會顯示在購買畫面與 Google Play 結帳畫面", "確認購買時從你的 Google Play 帳戶扣款。自動續訂方案可隨時在 Google Play 訂閱設定中管理或取消"], "使用條款：", "隱私權政策："),
}
PRO['es-ES'] = PRO['es-MX']
SHORT = {
'de-DE': "KI-Personal-Trainer, der dein Protokoll liest und den Plan anpasst. Gym & Home",
'fr-FR': "Coach sportif IA qui lit votre carnet et adapte votre programme. Salle et maison",
'es-MX': "Entrenador personal IA que lee tu registro y ajusta tu plan. Gimnasio y casa",
'es-ES': "Entrenador personal IA que lee tu registro y ajusta tu plan. Gimnasio y casa",
'pt-BR': "Personal trainer IA que lê seu histórico e ajusta seu treino. Academia e casa",
'it': "Personal trainer IA che legge il tuo diario e adatta la scheda. Palestra e casa",
'zh-Hant': "會先看你的訓練紀錄、幫你調整課表的 AI 私人教練。健身房與居家訓練都適用",
}
errs = []
for loc, d in L.items():
    desc = d['desc']
    head = desc.split('\n\n' + CUT[loc] + '\n')[0]
    assert head != desc, loc
    lines = [l for l in head.split('\n') if TRIAL[loc] not in l]
    assert len(lines) == len(head.split('\n')) - 1, loc
    t, bullets, tl, pl = PRO[loc]
    full = '\n'.join(lines) + '\n\n' + t + '\n' + '\n'.join('• ' + b for b in bullets) + '\n\n' + tl + TERMS + '\n' + pl + PRIV + '\n'
    title, short = d['name'], SHORT[loc]
    for k, v, m in (('title', title, 30), ('short', short, 80), ('full', full, 4000)):
        if len(v) > m: errs.append(f'{loc} {k} {len(v)}>{m}')
    print(f'{MAP[loc]:7} title={len(title)} short={len(short)} full={len(full)}')
    if OUT != '-':
        p = os.path.join(OUT, MAP[loc]); os.makedirs(p, exist_ok=True)
        open(os.path.join(p, 'title.txt'), 'w', encoding='utf8').write(title)
        open(os.path.join(p, 'short_description.txt'), 'w', encoding='utf8').write(short)
        open(os.path.join(p, 'full_description.txt'), 'w', encoding='utf8').write(full)
print('ERRORS', errs or 'none')
