import sys,os,collections;sys.path.insert(0,os.path.dirname(os.path.abspath(__file__)))
from mca import block
c=collections.Counter()
for x in range(284,301):
    for y in range(157,172):
        for z in range(150,170):
            b=block(x,y,z)
            if any(k in b for k in('purple','magenta','portal','amethyst','pink','crying')):c[b]+=1;last=(x,y,z,b)
print(c)
for y in range(170,157,-1):print(y,''.join(block(x,y,169)[:1] for x in range(286,300)),' ',''.join(block(x,y,168)[:1] for x in range(286,300)))
print({block(x,y,z) for x in range(286,300) for y in range(158,171) for z in(168,169)})
