import re,collections
r=[re.search(r'VPLOG (\d+) eye .*gates (\d+) wait (\d+) took (\d+) us cells (\d+) first (\d+) packets (\d+)',l) for l in open('/private/tmp/claude-501/s/118418829849/scratchpad/lobby-run/out.txt') if 'VPLOG' in l]
r=[tuple(map(int,m.groups())) for m in r if m];t=sorted(x[3]/1000 for x in r);n=len(t)
print(n,'pictures | ms med %.1f 90%% %.1f 99%% %.1f | wait max %d | cells mean %d | packets mean %.0f total %d'%(t[n//2],t[int(n*.9)],t[int(n*.99)],max(x[2] for x in r),sum(x[4] for x in r)/n,sum(x[6] for x in r)/n,sum(x[6] for x in r)))
