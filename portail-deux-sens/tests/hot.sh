# hot.sh file thread : where a thread spends its time
B="/CHEMIN/VERS/LE/PROJET/Tech/tools/jdk/Contents/Home/bin"; "$B/jfr" print --stack-depth 12 --events jdk.ExecutionSample $1 > jfr/x.txt; python3 -I - "$2" <<'P'
import sys,re,collections
t=open('jfr/x.txt').read().split('jdk.ExecutionSample {')[1:];top=collections.Counter();own=collections.Counter();n=0
for e in t:
    if not re.search(r'sampledThread = "'+sys.argv[1],e): continue
    n+=1;f=[l.strip() for l in e.split('stackTrace = [')[1].split('\n') if 'line:' in l]
    top[f[0][:90]]+=1
    for l in f:
        if 'fr.ynov' in l: own[l[:90]]+=1;break
print(n);print('\n'.join('%4d %s'%(c,k) for k,c in own.most_common(16)));print('--');print('\n'.join('%4d %s'%(c,k) for k,c in top.most_common(8)))
P
