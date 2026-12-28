# round.sh tag : seven views of the hub, day then night
cd /private/tmp/claude-501/s/118418829849/scratchpad/rc; S=../lobby-run/in; T=$1; echo "time set 4000" > $S
zsh spot.sh ${T}_scr 292.5 157 134.5 -90 0 4 3; zsh spot.sh ${T}_west 292.5 157 134.5 90 0 4 2; zsh spot.sh ${T}_north 292.5 157 134.5 180 0 4 2; zsh spot.sh ${T}_south 292.5 157 134.5 0 0 4 2; zsh spot.sh ${T}_cav 315.5 150 134.5 -90 0 4 3
echo "time set 18000" > $S; zsh spot.sh ${T}_nwest 292.5 157 134.5 90 0 4 8; zsh spot.sh ${T}_nscr 292.5 157 134.5 -90 0 4 3; zsh spot.sh ${T}_nup 292.5 157 134.5 90 -50 4 2
python3 -I st.py ${T}_{scr,west,north,south,cav,nwest,nscr,nup}
