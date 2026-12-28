# spot.sh out x y z yaw pitch secs [settle] : stands there and records every frame, turning gently
cd /private/tmp/claude-501/s/118418829849/scratchpad/rc; echo "execute in minecraft:overworld run tp Vp2 $2 $3 $4 $5 $6" > ../lobby-run/in; sleep ${8:-4}
echo "rec" > fab.in; sleep $7; echo "stop $1" > fab.in; for i in $(seq 40); do grep -q "RC dumped $1 " fab.log && break; sleep 0.2; done
