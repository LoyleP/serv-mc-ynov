import sys,csv
for d in sys.argv[1:]:
    try: r=[list(map(float,x)) for x in csv.reader(open(d+'/frames.csv'))][3:]
    except Exception as e: print(d,e); continue
    if len(r)<20: print(d,'too few',len(r)); continue
    t=sorted(x[2] for x in r); c=sorted(b[-1]-a[-1] for a,b in zip(r,r[1:]))
    print(f"{d:14} {len(t):4} frames fps {1000*len(t)/sum(t):4.0f} median {t[len(t)//2]:5.1f} 95% {t[int(len(t)*.95)]:5.1f} 99% {t[int(len(t)*.99)]:5.1f} worst {t[-1]:5.0f} over33 {sum(x>33 for x in t):3} | work med {c[len(c)//2]:5.1f} 99% {c[int(len(c)*.99)]:5.1f} max {c[-1]:5.1f}")
