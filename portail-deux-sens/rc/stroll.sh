# stroll.sh out : walks from the hub to the north portal's front, along it and back, 12 s
cd /private/tmp/claude-501/s/118418829849/scratchpad/rc; echo "execute in minecraft:overworld run tp Vp2 285 157 145 180 0" > ../lobby-run/in; sleep 6; zsh prof.sh $1 12 & echo rec > fab.in; echo "key keyUp 1" > fab.in
for y in 180 195 225 250 270 300 330 360 30 60 90 120 150 180 200 180 160 180 270 90 0 180; do echo "look $y 0" > fab.in; sleep 0.55; done; echo "key keyUp 0" > fab.in; echo "stop $1" > fab.in; wait; for i in $(seq 40); do grep -q "RC dumped $1 " fab.log && break; sleep 0.2; done
