# pics.sh tag : the portal on Lyon's flat ground, from four places
cd /private/tmp/claude-501/s/118418829849/scratchpad/rc; B="/CHEMIN/VERS/LE/PROJET/Tech/tools/jdk/Contents/Home/bin"; T=$1
zsh shoot.sh ${T}a 3974 104 3021 -149 0 8; zsh shoot.sh ${T}b 3988.5 102.6 3013.5 180 -12 2.5; zsh shoot.sh ${T}c 4003 101 3013 135 -14 2.5; zsh shoot.sh ${T}d 3988.5 112 3030 180 5 2.5
for i in a b c d; do "$B/java" -Djava.awt.headless=true Png.java $T$i.png 1 $T$i/f0.raw & done; wait; ls -la $T?.png
