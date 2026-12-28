import json,sys
for f in sys.argv[1:]:
    t={}
    for l in open(f):
        if '{' in l:
            for k,v in json.loads(l[l.index('{'):]).items(): t[k]=t.get(k,0)+v
    print(f,'per s',{k:round(v/20.5) for k,v in t.items()})
