# prof.sh name secs : where the render thread of my hidden game spends its time
cd /private/tmp/claude-501/s/118418829849/scratchpad/rc; B="/CHEMIN/VERS/LE/PROJET/Tech/tools/jdk/Contents/Home/bin"; P=$(cat fab.pid)
"$B/jcmd" $P JFR.start name=$1 settings=profile > /dev/null; sleep $2; "$B/jcmd" $P JFR.dump name=$1 filename=$PWD/$1.jfr > /dev/null; "$B/jcmd" $P JFR.stop name=$1 > /dev/null
