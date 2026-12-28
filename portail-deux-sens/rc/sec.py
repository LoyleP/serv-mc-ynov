import sys,csv
for d in sys.argv[1:]:
    r=[list(map(float,x)) for x in csv.reader(open(d+'/frames.csv'))][3:]
    print(d,'sec: fps / worst ms / frames>17.5 / work ms per s')
    out=[]
    for s in range(int(r[-1][1]//1000)):
        q=[(a,b) for a,b in zip(r,r[1:]) if s*1000<=b[1]<(s+1)*1000]
        if q: out.append(f"{s}:{1000*len(q)/max(1,sum(b[2] for a,b in q)):.0f}/{max(b[2] for a,b in q):.0f}/{sum(b[2]>17.5 for a,b in q)}/{sum(b[-1]-a[-1] for a,b in q):.0f}")
    print('  '+'  '.join(out))
