# shoot.sh name x y z yaw pitch [wait] : one picture from there
cd /private/tmp/claude-501/s/118418829849/scratchpad/rc; S=../lobby-run/in
echo "gamemode spectator Vp2" > $S; echo "execute in minecraft:overworld run tp Vp2 $2 $3 $4 $5 $6" > $S; sleep ${7:-6}; echo "rec shots ${8:-60}" > fab.in; sleep 0.5; echo "stop $1" > fab.in; for i in $(seq 60); do grep -q "RC dumped $1 " fab.log && break; sleep 0.2; done
