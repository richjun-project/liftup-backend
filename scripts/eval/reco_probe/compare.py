"""추천 전 조합 탐침 전후 비교 — RecoComboProbe 의 TSV 두 개. A 기구인데 홈트 · B 감량 안 골랐는데 다이어트 · C 상급자에게 초급 이름 · D 집 장비인데 헬스장 · E 하체 안 골랐는데 하체 전용"""
import collections, sys
def load(f):
    d={}
    for l in open(f):
        r=l.rstrip('\n').split('\t')
        if len(r)<13: continue
        d[tuple(r[:6])]=r
    return d
b=load(sys.argv[1]); a=load(sys.argv[2])
keys=[k for k in b if k in a]
print('before',len(b),'after',len(a),'overlap',len(keys))
GYM={'gym','machine_cable','machine','machine_db','machine_cable_db','barbell_db'}
LOSSY={'weight_loss','endurance'}
def flags(r):
    f=set()
    if r[4] in GYM and r[6].startswith('home_'): f.add('A_home_for_gym')
    if r[8]=='weight_loss' and not (set(r[1].split('+'))&LOSSY): f.add('B_diet_for_nonloss')
    if r[0] in('advanced','expert') and r[6].startswith('beginner'): f.add('C_beginner_for_adv')
    if r[4] not in GYM and not r[6].startswith('home_') and r[6] not in ('beginner_2day',): f.add('D_gym_for_home')
    if r[6].startswith('glute_leg') and not (set(r[1].split('+')) & {'glutes','thick_legs','slim_legs'}): f.add('E_lower_specialist_for_other')
    return f
for name in ['A_home_for_gym','B_diet_for_nonloss','C_beginner_for_adv','D_gym_for_home','E_lower_specialist_for_other']:
    nb=sum(name in flags(b[k]) for k in keys); na=sum(name in flags(a[k]) for k in keys)
    print(f'{name}: {nb} -> {na}')
changed=[k for k in keys if b[k][6]!=a[k][6]]
print('changed', len(changed))
print(' transitions', collections.Counter((b[k][6],a[k][6]) for k in changed).most_common(25))
print(' changed by eq', collections.Counter(k[4] for k in changed).most_common())
# changes for non-gym users (should be ~0)
ng=[k for k in changed if k[4] not in GYM]
print(' non-gym changed', len(ng), collections.Counter((b[k][6],a[k][6]) for k in ng).most_common(8))
newB=[k for k in keys if 'B_diet_for_nonloss' in flags(a[k]) and 'B_diet_for_nonloss' not in flags(b[k])]
print(' new B', len(newB)); [print('   ','\t'.join(a[k])) for k in newB[:6]]
remA=[k for k in keys if 'A_home_for_gym' in flags(a[k])]
print(' remaining A by (lvl,days,inj)', collections.Counter((k[0],k[2],k[5]) for k in remA).most_common(12))
for k in remA[:5]: print('   ','\t'.join(a[k]))
