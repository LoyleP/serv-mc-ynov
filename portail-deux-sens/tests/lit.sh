# lit.sh : how many twinkling stars are lit right now, three times
cd /private/tmp/claude-501/s/118418829849/scratchpad; P="/CHEMIN/VERS/LE/PROJET/Tech/plugin-src/ynov-campus"
for k in 1 2 3; do awk -v k=$k '$4==4{print "execute if block "$1" "$2" "$3" minecraft:redstone_lamp[lit=true] run say LIT" k}' "$P/src/main/resources/ciel.txt" > lobby-run/in; sleep 2.5; echo "$k $(grep -c "LIT$k" lobby-run/out.txt)"; done
