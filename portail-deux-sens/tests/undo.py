import sys,os;sys.path.insert(0,os.path.dirname(os.path.abspath(__file__)))
from mca import block
c={};n=bad=0;on=False
for l in open('bdx.yml'):
    l=l.rstrip('\n')
    if l[:2] in('x:','y:','z:'):c[l[0]]=int(l[2:])
    if l.startswith('before'):on=True;continue
    if on and l.startswith('- '):
        a=l[2:].strip("'").split(' ',3)
        if len(a)<4:continue
        x,y,z=(int(q) for q in a[:3]);w=a[3].split('[')[0].replace('minecraft:','').strip("'");r=block(c['x']+x,c['y']+y,c['z']+z);n+=1
        if r!=w:
            bad+=1
            if bad<6:print(x,y,z,'was',w,'now',r)
print('checked',n,'different',bad)
