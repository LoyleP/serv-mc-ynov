# around the crossing: time without moving, steps back, slow frames
import sys
for d in sys.argv[1:]:
    r=[list(map(float,l.split(',')[:7])) for l in open(d+'/frames.csv') if l[0].isdigit()]
    z=[q[5] for q in r]; k=next((i for i in range(1,len(r)) if z[i]<98.5<=z[i-1]),None)
    if k is None: print(d,'no crossing, end',r[-1][3:6]); continue
    t0=r[k][1]; near=[i for i in range(1,len(r)) if -700<r[i][1]-t0<1500]
    last=r[near[0]][1]; hold=0; at=0; back=0; slow=[]
    for i in near:
        if z[i]!=z[i-1]:
            if r[i][1]-last>hold: hold=r[i][1]-last; at=r[i][1]-t0
            last=r[i][1]
            back=max(back,z[i]-z[i-1])
        if r[i][1]-r[i-1][1]>30: slow.append('%+.0f:%.0f'%(r[i][1]-t0,r[i][1]-r[i-1][1]))
    print('%-8s before %.2f after %.2f | longest without moving %.0f ms at %+.0f | pushed back %.2f | slow frames %s | end %.1f'%(d,z[k-1],z[k],hold,at,back,' '.join(slow) or '-',z[-1]))
