# run4k.sh tag : two sprints in the real game in 4K, then the slow frames
cd /private/tmp/claude-501/s/118418829849/scratchpad/rc; (zsh begin.sh > begin.txt 2>&1 < /dev/null); for i in 1 2; do zsh cross.sh $1_$i 1 6 ${2:+}; sleep 2; done; zsh stop.sh fab; python3 -I slow.py $1_1 $1_2; grep -E "Exception|SEVERE|at fr.ynov" ../lobby-run/out.txt | head -4;  notifyutil -g com.apple.system.thermalpressurelevel
grep VPLOG ../lobby-run/out.txt | sed 's/.*VPLOG //' | awk '{print $1,"eye",$3,"g"$7,"took",$11,"queued",$14,"cells",$16,"first",$18}' | tail -22
