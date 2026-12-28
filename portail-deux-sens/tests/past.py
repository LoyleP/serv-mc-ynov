import sys,os,json,re,collections;sys.path.insert(0,os.path.dirname(os.path.abspath(__file__)))
from mca import block
for f in sys.argv[1:]:
    tot=collections.Counter();bad=collections.Counter();ex={}
    for l,m in json.load(open(f)):
        for k,n in m:
            x,y,z=map(int,re.findall(r'-?\d+',k));w=block(x,y,z)
            if w=='nether_portal' or n=='nether_portal' or w in('cave_air','void_air') and n=='air':continue
            w={'orange_poplar_leaves':'oak_leaves','yellow_poplar_leaves':'jungle_leaves','red_poplar_leaves':'dark_oak_leaves'}.get(w,w) # what a 26.1 game is given instead
            tot[l]+=1
            if w!=n:bad[l]+=1;ex.setdefault(l,(k,n,'real',w))
    print(f);[print('  ','PASS' if not bad[l] else 'FAIL',l,'wrong',bad[l],'of',tot[l],ex.get(l,'')) for l in tot]
