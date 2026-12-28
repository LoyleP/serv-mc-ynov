# five.sh t : five kinds of moves around the portal, at once
(node leak.js 1 circle 4.3 14 & sleep 0.4; node leak.js 2 circle 10.9 14 & sleep 0.4; node leak.js 3 strafe 5.6 14 & sleep 0.4; node leak.js 4 fly 10.9 14 & sleep 0.4; node leak.js 5 run 5.6 14 & wait) | cut -c1-260; grep -E "Exception|SEVERE|at fr.ynov" lobby-run/out.txt | head -4
