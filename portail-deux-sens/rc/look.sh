# look.sh tag "x y z yaw pitch" ... : one picture from each place, on one sheet v_tag.png
cd /private/tmp/claude-501/s/118418829849/scratchpad/rc; S=../lobby-run/in; T=$1; shift; mkdir -p v_$T; rm -f v_$T/*.raw(N); echo "gamemode creative Vp2" > $S; i=0
for v in "$@"; do i=$((i+1)); echo "execute in minecraft:overworld run tp Vp2 $v" > $S; sleep .3; echo fly > fab.in; [ $i = 1 ] && sleep 6 || sleep 3; echo "stop zz" > fab.in; sleep .2; n=$(grep -ac "RC dumped lk" fab.log); rm -f lk/*.raw(N); echo "rec shots 24" > fab.in; sleep .7; echo "stop lk" > fab.in; for j in $(seq 30); do [ $(grep -ac "RC dumped lk" fab.log) -gt $n ] && break; sleep .1; done; F=$(ls lk/*.raw | sort -t f -k2 -V | grep -v truth | tail -1); cp $F v_$T/f$i.raw; done
zsh sheet.sh v_$T v_$T.png 3 1
