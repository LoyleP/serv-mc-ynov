# prs.sh : profile the picture threads while two bots run at the hub
B="/CHEMIN/VERS/LE/PROJET/Tech/tools/jdk/Contents/Home/bin"; P=$(pgrep -f "Xmx3G -Dvp"); (node hubwalk.js 1 12 & node hubwalk.js 2 12 & sleep 8.5; "$B/jcmd" $P JFR.start name=b duration=10s settings=profile filename=$PWD/jfr/b.jfr >/dev/null; wait) >/dev/null; sleep 1; "$B/jfr" print --stack-depth 14 --events jdk.ExecutionSample jfr/b.jfr > jfr/x.txt; python3 -I - <<'P'
import re,collections
t=open('jfr/x.txt').read().split('jdk.ExecutionSample {')[1:];top=collections.Counter();ln=collections.Counter();leaf=collections.Counter();n=0
for e in t:
    if 'sampledThread = "ynov-view-portals' not in e: continue
    n+=1;f=[l.strip() for l in e.split('stackTrace = [')[1].split('\n') if 'line:' in l]
    k=[re.sub(r'.*ViewPortals[.$]*','',re.sub(r'\(.*','',l)) for l in f if 'fr.ynov' in l]
    k=[x for x in k if not x.startswith('lambda') and x!='see'];top[k[-1] if k else 'see/other']+=1
    o=[l for l in f if 'fr.ynov' in l]
    if o: leaf[re.sub(r'\(.*line','',re.sub(r'.*ViewPortals[.$]*','',o[0]))]+=1
print(n,top.most_common(10));print(leaf.most_common(16))
P
