import sys,csv
for d in sys.argv[1:]:
    r=[list(map(float,x)) for x in csv.reader(open(d+'/frames.csv'))]
    k=next((i for i,x in enumerate(r) if (x[3]-256.5)*(r[2][3]-256.5)<0),None);t0=r[k][1] if k else 0
    a=[x[2] for x in r if t0-1500<x[1]<t0+3000];print(d,'crossing at',round(t0),'| around it: frames',len(a),'sum over 20ms:',round(sum(v-12 for v in a if v>20)),'worst',round(max(a)),'over25',sum(v>25 for v in a),'over50',sum(v>50 for v in a))
    print('   ',' '.join('%d:%d(x%.0f)'%(x[1]-t0,x[2],x[3]) for x in r[3:] if x[2]>22))
