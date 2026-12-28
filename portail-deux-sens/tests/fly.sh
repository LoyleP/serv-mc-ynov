# fly.sh : flights round the campus portal, two players at a time
N0=$(grep -c VPLOG lobby-run/out.txt)
(node fly3.js a user ${1:-21} 9 & sleep .4; node fly3.js d walk 5.6 9 & wait; node fly3.js c pass ${1:-21} 9 & sleep .4; node fly3.js b user 7 9 & wait) 2>&1 | cut -c1-560
grep VPLOG lobby-run/out.txt | tail -n +$((N0+1)) | awk '{for(i=1;i<=NF;i++)if($i=="took"){t=$(i+1);s+=t;n++;if(t>m)m=t}else if($i=="guards")g+=$(i+1);else if($i=="shut")c++}END{if(n)print "views",n,"shut",c,"mean ms",s/n,"max",m,"guards",g/n}'; grep -E "Exception|SEVERE|at fr.ynov" lobby-run/out.txt | head -5
