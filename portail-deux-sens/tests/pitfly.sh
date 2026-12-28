# pitfly.sh : in, over and out of the sunken garden, two players at a time
N0=$(grep -c VPLOG lobby-run/out.txt)
(node pitfly.js a dive 10.9 14 & sleep .4; node pitfly.js b stairs 5.6 14 & wait; node pitfly.js c user 21 9 & sleep .4; node pitfly.js d dive 21 9 & wait; node pitfly.js e floor 5.6 8) 2>&1 | cut -c1-700
grep VPLOG lobby-run/out.txt | tail -n +$((N0+1)) | awk '{for(i=1;i<=NF;i++)if($i=="took"){t=$(i+1);s+=t;n++;if(t>m)m=t}else if($i=="shut")c++}END{if(n)print "views",n,"shut",c,"mean ms",s/n,"max",m}'; grep -E "Exception|SEVERE|at fr.ynov" lobby-run/out.txt | head -5
