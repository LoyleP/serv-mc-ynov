# cpu.sh name secs : processor time of my hidden game over a while, by thread
cd /private/tmp/claude-501/s/118418829849/scratchpad/rc; P=$(cat fab.pid); c(){ ps -o cputime= -p $P | awk -F: '{print $1*60+$2}'; }
a=$(c); echo rec > fab.in; zsh prof.sh $1 $2; b=$(c); echo "stop $1" > fab.in; echo "$1 cpu $(echo "($b-$a)*100/$2" | bc)% of a core"; sleep 1
