# rise.sh tag yaw : from the garden's floor straight up, looking out over the wall, then away from it
cd /private/tmp/claude-501/s/118418829849/scratchpad/rc; S=../lobby-run/in; k(){ echo "key $1 $2" > fab.in; }
echo "gamemode creative Vp2" > $S; echo "execute in minecraft:overworld run tp Vp2 -500.5 57 -164.5 $2 5" > $S; sleep 6; echo fly > fab.in; echo "stop zz" > fab.in; sleep .3
echo "rec shots 6" > fab.in; k keyJump 1; sleep .15; echo fly > fab.in; sleep 2.4; k keyJump 0; k keyUp 1; k keySprint 1; sleep 1.5; k keyUp 0; k keySprint 0; sleep 1.2; [ -d $1 ] && find $1 -name "*.raw" -delete; echo "stop $1" > fab.in; for i in $(seq 60); do grep -aq "RC dumped $1 " fab.log && break; sleep 0.2; done; echo pos > fab.in; sleep .3; grep -a "RC pos" fab.log | tail -1
