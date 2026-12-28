# q.sh tag "server options" degPerSec secs [sprint] : one flight in the real game, how long redraws wait, and the frames
cd /private/tmp/claude-501/s/118418829849/scratchpad; export JX="-Dvp.log=1 $2"; if [ -n "$2" ]; then zsh rs.sh > rs.txt; printf "gamerule random_tick_speed 0\ngamerule mob_griefing false\n" > lobby-run/in; fi
cd rc; (zsh begin.sh > begin.txt 2>&1 < /dev/null); zsh orbit.sh $1 $3 $4 $5 > /dev/null; zsh stop.sh fab
echo "$1 $2: $(grep -a 'RC q' fab.log | sed 's/.*RC q //' | awk '{w+=$3;l+=$5;o+=$7;n++;if($3>mw)mw=$3;if($7>mo)mo=$7}END{print "redraws waiting avg",w/n,"max",mw,"| over 200ms avg",l/n,"| oldest avg ms",o/n,"max",mo}')"; python3 -I slow.py $1 | head -1; grep -a -m2 "RC q err\|RC error" fab.log | cut -c1-200
