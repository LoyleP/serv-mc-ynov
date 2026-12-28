import sys;sys.path.insert(0,'.')
import mca
def ray(e,g):
    d=[g[i]+.5-e[i] for i in range(3)];L=sum(v*v for v in d)**.5;last=None;out=[];s=0
    while s<L:
        c=tuple(int((e[i]+d[i]/L*s)//1) for i in range(3))
        if c!=last:
            n=mca.nm(mca.block(*c)) if hasattr(mca,'nm') and callable(mca.nm) else mca.block(*c)
            if 'air' not in str(n): out.append((round(s,1),c,str(n)[:40]))
            last=c
        s+=.1
    return out
print(ray((-498.7,77.6,-155.7),(-408,87,-268))[:14])
print(ray((-515.5,77.6,-177.7),(-497,88,-175))[:14])
print(ray((-515.5,77.6,-177.7),(-485,72,-177))[:14])
for z in range(-160,-172,-1): print(z,''.join('#' if 'air' not in str(mca.block(x,78,z)) else '.' for x in range(-530,-480)), end='  ')
print()
for y in range(92,69,-1): print(y,' '.join(str(mca.block(x,y,-170)).replace('minecraft:','')[:3] if 'air' not in str(mca.block(x,y,-170)) else '...' for x in range(-530,-486,2)))
