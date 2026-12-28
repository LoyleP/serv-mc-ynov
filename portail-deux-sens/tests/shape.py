import sys,os;sys.path.insert(0,os.path.dirname(os.path.abspath(__file__)))
from mca import block
for name,fx in (('W x=256',lambda u,y:(256,y,u)),('E x=328',lambda u,y:(328,y,u)),('N z=98',lambda u,y:(u,y,98)),('S z=170',lambda u,y:(u,y,170))):
    us=range(129,140) if name[0] in 'WE' else range(287,298)
    print(name,'u',us[0],'..',us[-1])
    for y in range(171,156,-1):
        print(y,''.join('P' if (b:=block(*fx(u,y)))=='nether_portal' else '.' if b=='air' else '#' for u in us))
