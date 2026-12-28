# begin.sh : hidden game with the user's settings joins the private copy
cd /private/tmp/claude-501/s/118418829849/scratchpad/rc; S=../lobby-run/in
a=$(grep -c "Vp2.*logged in with" ../lobby-run/out.txt); zsh start.sh fab Vp2; for i in $(seq 50); do [ $(grep -c "Vp2.*logged in with" ../lobby-run/out.txt) -gt $a ] && break; sleep 0.5; done; sleep 5; echo respawn > fab.in
for c in "gamemode survival Vp2" "difficulty peaceful" "weather clear 100000" "gamerule advance_time false" "time set 4000" "campus set Vp2 bordeaux"; do echo "$c" > $S; done; sleep 2
