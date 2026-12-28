# back4k.sh tag : hub -> campus, 9 s on the campus, turn round, sprint back through; then again turning round at once
cd /private/tmp/claude-501/s/118418829849/scratchpad/rc; S=../lobby-run/in; E="execute in minecraft:overworld run tp Vp2"; k(){ echo "key $1 $2" > fab.in; }; dump(){ echo "stop $1" > fab.in; for i in $(seq 40); do grep -q "RC dumped $1 " fab.log && break; sleep 0.2; done; }
(zsh begin.sh > begin.txt 2>&1 < /dev/null)
echo "$E 280.5 160 134.5 90 0" > $S; sleep 5; echo "stop zz" > fab.in; sleep 0.3; k keySprint 1; k keyUp 1; echo rec > fab.in; sleep 5.2; k keyUp 0; sleep 6; dump $1_long; echo pos > fab.in; sleep 0.3
echo rec > fab.in; sleep 0.5; echo "execute as Vp2 at @s run rotate @s -90 0" > $S; sleep 1.5; k keyJump 1; k keyUp 1; sleep 5; k keyUp 0; k keyJump 0; dump $1_back; echo pos > fab.in; sleep 1
grep "RC pos" fab.log | tail -2; grep "Vp2" ../lobby-run/out.txt | tail -2 | cut -c1-140; zsh stop.sh fab
