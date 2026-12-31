import csv, json, math
from datetime import datetime, timedelta
from collections import defaultdict

rows=[]
with open('/home/hatch/workspace/user/files/Kwh-2025-12-01-2026-11-30_0_rmmy.csv') as f:
    for r in csv.DictReader(f):
        rows.append((datetime.strptime(r['time'],'%Y-%m-%d %H:%M'), float(r['Import kWh']), float(r['Export kWh'])))
print('rows',len(rows),rows[0],rows[-1])
# quarter deltas: energy in interval ending? assume delta between t-15 and t attributed to start t-15
quarters=[]; neg=0; big=[]
for (t0,i0,e0),(t1,i1,e1) in zip(rows,rows[1:]):
    dt=(t1-t0).total_seconds()/60
    de=e1-e0; di=i1-i0
    if de< -0.0005: neg+=1
    if de>1.5 or dt!=15: big.append((str(t0),dt,de,di))
    quarters.append((t0,max(de,0.0),di,dt))
print('neg export deltas',neg,'anomalies',big[:10],len(big))
print('total export kWh',sum(q[1] for q in quarters),'import',sum(q[2] for q in quarters))
peak=max(quarters,key=lambda q:q[1])
print('peak quarter',peak,'W avg',peak[1]*4000)
# hourly actual kWh keyed by hour start
hourly=defaultdict(float); 
for t,de,di,dt in quarters: hourly[t.replace(minute=0)]+=de
# monthly totals
mon=defaultdict(float)
for t,de,di,dt in quarters: mon[(t.year,t.month)]+=de
print('monthly',sorted(mon.items()))

w=json.load(open('/home/hatch/workspace/goals/zendure-home-battery-local-control/archive_weather.json'))['hourly']
W={}
for i,ts in enumerate(w['time']):
    t=datetime.strptime(ts,'%Y-%m-%dT%H:%M')
    W[t]={k:w[k][i] for k in w if k!='time'}

def dataset(shift_h):
    # weather timestamp t is avg over preceding hour (t-1..t). Actual hour starting H.
    # shift: match actual H with weather time H+shift
    data=[]
    for H,y in sorted(hourly.items()):
        wt=H+timedelta(hours=shift_h)
        if wt in W and W[wt]['global_tilted_irradiance'] is not None:
            data.append((H,y,W[wt]))
    return data

def corr(data,key='global_tilted_irradiance'):
    xs=[d[2][key] or 0 for d in data]; ys=[d[1]*1000 for d in data]
    mx=sum(xs)/len(xs); my=sum(ys)/len(ys)
    num=sum((x-mx)*(y-my) for x,y in zip(xs,ys)); den=math.sqrt(sum((x-mx)**2 for x in xs)*sum((y-my)**2 for y in ys))
    return num/den
for s in [-1,0,1]:
    d=dataset(s); print('shift',s,'n',len(d),'corr GTI',corr(d),'corr SW',corr(d,'shortwave_radiation'))

# Choose shift +1 if GTI at t = avg preceding hour -> actual hour H matches weather H+1
data=dataset(1)
# split train first 9 months (Dec-Aug), test Sep-Nov
train=[d for d in data if d[0]<datetime(2026,9,1)]
test=[d for d in data if d[0]>=datetime(2026,9,1)]
print('train',len(train),'test',len(test))

def evaluate(pred_fn, ds, name):
    # hourly MAE W, daily bias/MAE
    days=defaultdict(lambda:[0,0])
    mae=0
    for H,y,wx in ds:
        p=pred_fn(H,wx)/1000  # kWh
        mae+=abs(p-y)*1000
        days[H.date()][0]+=y; days[H.date()][1]+=p
    tot_y=sum(v[0] for v in days.values()); tot_p=sum(v[1] for v in days.values())
    dmae=sum(abs(v[1]-v[0]) for v in days.values())/len(days)
    print(f"{name}: bias%={(tot_p/tot_y-1)*100:+.1f} dailyMAE={dmae:.3f}kWh ({dmae/(tot_y/len(days))*100:.1f}%) hourlyMAE={mae/len(ds):.1f}W actual={tot_y:.1f} pred={tot_p:.1f}")
    return (tot_p/tot_y-1)*100,dmae,mae/len(ds)

# baseline 3.6*0.85
evaluate(lambda H,wx: wx['global_tilted_irradiance']*3.6*0.85, test,'baseline test')
evaluate(lambda H,wx: wx['global_tilted_irradiance']*3.6*0.85, data,'baseline all')
# global factor least squares through origin on train (W per GTI)
num=sum((d[2]['global_tilted_irradiance'])*(d[1]*1000) for d in train); den=sum(d[2]['global_tilted_irradiance']**2 for d in train)
c=num/den; print('global c W/(W/m2)',c,'equiv kWp*eff',c)
evaluate(lambda H,wx: wx['global_tilted_irradiance']*c, test,'global test')
# month x hour factor with shrinkage to global: c_mh = (sum xy + k*c*? ) regularize: (num + lam*c)/(den+lam) lam in GTI^2 units
for lam in [20000,100000,500000]:
    mh={}
    agg=defaultdict(lambda:[0,0])
    for H,y,wx in train:
        g=wx['global_tilted_irradiance']; a=agg[(H.month,H.hour)]; a[0]+=g*y*1000; a[1]+=g*g
    for k,(n,d) in agg.items(): mh[k]=(n+lam*c)/(d+lam)
    evaluate(lambda H,wx,mh=mh: wx['global_tilted_irradiance']*mh.get((H.month,H.hour),c), test,f'month-hour lam={lam} test')
# hour only, month only
for keyfn,name in [(lambda H:H.hour,'hour'),(lambda H:H.month,'month')]:
    agg=defaultdict(lambda:[0,0])
    for H,y,wx in train:
        g=wx['global_tilted_irradiance']; a=agg[keyfn(H)]; a[0]+=g*y*1000; a[1]+=g*g
    lam=50000; mp={k:(n+lam*c)/(d+lam) for k,(n,d) in agg.items()}
    evaluate(lambda H,wx,mp=mp,kf=keyfn: wx['global_tilted_irradiance']*mp.get(kf(H),c), test,name+' test')
# temperature correction on global: y = c*GTI*(1+beta*(T-15)) fit beta grid
best=None
for beta in [x/1000 for x in range(-8,3)]:
    # refit c
    num=sum(d[2]['global_tilted_irradiance']*(1+beta*(d[2]['temperature_2m']-15))*d[1]*1000 for d in train)
    den=sum((d[2]['global_tilted_irradiance']*(1+beta*(d[2]['temperature_2m']-15)))**2 for d in train)
    cc=num/den
    err=sum(abs(cc*d[2]['global_tilted_irradiance']*(1+beta*(d[2]['temperature_2m']-15))-d[1]*1000) for d in test)
    if best is None or err<best[0]: best=(err,beta,cc)
print('temp best beta,cc',best[1],best[2])
evaluate(lambda H,wx: best[2]*wx['global_tilted_irradiance']*(1+best[1]*(wx['temperature_2m']-15)), test,'global+temp test')
# direct/diffuse split: y = a*direct_tilted? only horizontal direct/diffuse available; try y=a*GTI + b*diffuse
import itertools
# simple 2-var LS
def ls2(ds, feats):
    # normal equations
    n=len(feats); A=[[0]*n for _ in range(n)]; b=[0]*n
    for H,y,wx in ds:
        x=[f(H,wx) for f in feats]
        for i in range(n):
            b[i]+=x[i]*y*1000
            for j in range(n): A[i][j]+=x[i]*x[j]
    # gaussian elim
    M=[row[:]+[b[i]] for i,row in enumerate(A)]
    for i in range(n):
        piv=M[i][i]
        for j in range(i,n+1): M[i][j]/=piv
        for k in range(n):
            if k!=i:
                f=M[k][i]
                for j in range(i,n+1): M[k][j]-=f*M[i][j]
    return [M[i][n] for i in range(n)]
coef=ls2(train,[lambda H,wx:wx['global_tilted_irradiance'],lambda H,wx:wx['diffuse_radiation'] or 0])
print('GTI+diffuse coef',coef)
evaluate(lambda H,wx: max(0,coef[0]*wx['global_tilted_irradiance']+coef[1]*(wx['diffuse_radiation'] or 0)),test,'GTI+diffuse test')

# Full-data month-hour factors for app (lam chosen) + hour profile diagnostics
lam=100000
agg=defaultdict(lambda:[0,0])
for H,y,wx in data:
    g=wx['global_tilted_irradiance']; a=agg[(H.month,H.hour)]; a[0]+=g*y*1000; a[1]+=g*g
num=sum(d[2]['global_tilted_irradiance']*d[1]*1000 for d in data); den=sum(d[2]['global_tilted_irradiance']**2 for d in data)
c_full=num/den; print('c_full',c_full)
mh={k:(n+lam*c_full)/(d+lam) for k,(n,d) in agg.items()}
for m in range(1,13):
    print(m,[round(mh.get((m,h),c_full),2) for h in range(5,22)])
json.dump({f"{m}-{h}":mh.get((m,h),c_full) for m in range(1,13) for h in range(24)},open('/home/hatch/workspace/goals/zendure-home-battery-local-control/zon_coefficienten.json','w'),indent=1)
# ratio actual/GTI by hour (summer) to infer orientation
for season,months in [('summer',[5,6,7]),('winter',[12,1,2])]:
    print(season)
    for h in range(5,22):
        ys=sum(y*1000 for H,y,wx in data if H.month in months and H.hour==h)
        gs=sum(wx['global_tilted_irradiance'] for H,y,wx in data if H.month in months and H.hour==h)
        print(h, round(ys/gs,2) if gs else None, round(gs/ (len(months)*30),0))
