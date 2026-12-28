# sheet.sh dir out cols step : some pictures of a recording side by side
cd /private/tmp/claude-501/s/118418829849/scratchpad/rc; F=($(ls $1/*.raw | sort -t f -k2 -V)); P=(); for ((i=${5:-1};i<=${#F};i+=$4)); do P+=($F[$i]); done; "/CHEMIN/VERS/LE/PROJET/Tech/tools/jdk/Contents/Home/bin/java" -Djava.awt.headless=true Sheet4.java $2 $3 $P; echo $P
