# arrive.sh out secs : from the campus to the hub like /hub, recording from the arrival; turns slowly
cd /private/tmp/claude-501/s/118418829849/scratchpad/rc; E="execute in minecraft:overworld run tp Vp2"; echo "$E -63.5 63 -85.5 0 0" > ../lobby-run/in; sleep 7
echo rec > fab.in; echo "$E 292.5 157 134.5 180 0" > ../lobby-run/in; sleep 3; echo "turn 60" > fab.in; sleep $(($2-3)); echo "stop $1" > fab.in; echo "turn 0" > fab.in; for i in $(seq 40); do grep -q "RC dumped $1 " fab.log && break; sleep 0.2; done
