# scr.sh tag : facing the big screen: everything, without the screens, without the texts
cd /private/tmp/claude-501/s/118418829849/scratchpad/rc; T=$1; S=../lobby-run/in
r(){ echo rec > fab.in; sleep 4; echo "stop ${T}_$1" > fab.in; for i in $(seq 20); do grep -q "RC dumped ${T}_$1 " fab.log && break; sleep 0.2; done; }
echo "execute in minecraft:overworld run tp Vp2 292.5 157 134.5 -90 0" > $S; sleep 7; r full; echo "kill GlowItemFrame" > fab.in; sleep 1; r noframes; echo "kill TextDisplay" > fab.in; sleep 1; r notext; echo "kill all" > fab.in; sleep 1; r noents
python3 -I st.py ${T}_{full,noframes,notext,noents}
