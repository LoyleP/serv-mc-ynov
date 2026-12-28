# ab.sh tag yaw pitch : one fixed view, things taken away and put back in turn, 3 s each
cd /private/tmp/claude-501/s/118418829849/scratchpad/rc; T=$1; G="execute in minecraft:overworld run tp Vp2 292.5 157 134.5 $2 $3"; S=../lobby-run/in
r(){ echo rec > fab.in; sleep 2.5; echo "stop ${T}_$1" > fab.in; sleep 0.8; }
echo "$G" > $S; sleep 6; r full1; echo "opt renderDistance 6" > fab.in; sleep 2.5; r rd6; echo "opt renderDistance 4" > fab.in; sleep 2.5; r rd4; echo "opt renderDistance 16" > fab.in; sleep 7; r full2; echo "opt particles 2" > fab.in; sleep 2; r nopart; echo "opt particles 0" > fab.in; echo "kill all" > fab.in; sleep 2; r noents
python3 -I st.py ${T}_{full1,rd6,rd4,full2,nopart,noents}
