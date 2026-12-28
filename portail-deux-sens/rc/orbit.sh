# orbit.sh tag degPerSec secs [sprint] : creative flight round the campus portal, facing it, one small picture every ~10 frames
cd /private/tmp/claude-501/s/118418829849/scratchpad/rc; S=../lobby-run/in; FLY=${FLY:-}; k(){ echo "key $1 $2" > fab.in; }
echo "gamemode creative Vp2" > $S; echo "execute in minecraft:overworld run tp Vp2 -489.5 84 -169.5 90 4" > $S; sleep 5
echo "execute in minecraft:overworld run tp Vp2 -489.5 82 -169.5 90 4" > $S; sleep .4; echo fly $FLY > fab.in; sleep 3; echo "stop zz" > fab.in; sleep .3
echo "rec shots 24" > fab.in; [ -n "$4" ] && { k keySprint 1; k keyUp 1; }; k keyLeft 1; echo "turn $2" > fab.in; sleep $3; k keyLeft 0; k keyUp 0; k keySprint 0; echo "turn 0" > fab.in; sleep 1.5; echo "stop $1" > fab.in; for i in $(seq 60); do grep -q "RC dumped $1 " fab.log && break; sleep 0.2; done; echo pos > fab.in; sleep .3; grep "RC pos" fab.log | tail -1
