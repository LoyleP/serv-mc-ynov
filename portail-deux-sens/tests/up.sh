cd /private/tmp/claude-501/s/118418829849/scratchpad/lobby-run; J="/CHEMIN/VERS/LE/PROJET/Tech"
rm -f in; mkfifo in; (exec tail -f /dev/null > in) & echo $! > hold.pid
nohup "$J/tools/jdk/Contents/Home/bin/java" -Xmx3G $=JX -jar paper.jar nogui < in > out.txt 2>&1 &
sleep 1; for i in $(seq 90); do grep -q "Done (" out.txt && break; sleep 1; done; grep -E "Exception|SEVERE|Done \(" out.txt | head
