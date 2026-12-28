# win.py file ms%100000 from to : what the render thread did in that window (ms after the given moment)
import sys,re,collections,datetime
f,x,a,b=sys.argv[1],int(sys.argv[2]),int(sys.argv[3]),int(sys.argv[4]);C=collections.Counter();L=collections.Counter();n=0
for e in re.split(r'jdk\.\w+Sample \{',open(f).read())[1:]:
    if '"Render thread"' not in e: continue
    m=re.search(r'startTime = (\d+):(\d+):(\d+)\.(\d+)',e);h,mi,s,ms=map(int,m.groups());day=((h-1)*3600+mi*60+s)*1000+ms
    base=int(datetime.datetime(2026,12,28,tzinfo=datetime.timezone.utc).timestamp()*1000)
    d=((base+day)%100000-x+50000)%100000-50000
    if not a<=d<b: continue
    n+=1;fr=[re.sub(r'\(.*','',l.strip()) for l in e.split('stackTrace = [')[1].split('\n') if 'line:' in l]
    seen=set()
    for q in fr:
        q='.'.join(q.split('.')[-2:])
        if q not in seen: seen.add(q);C[q]+=1
print(n);print('\n'.join('%4d %s'%(v,k) for k,v in C.most_common(45)))
