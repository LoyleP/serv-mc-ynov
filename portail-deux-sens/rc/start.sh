# start.sh van|fab name
cd /private/tmp/claude-501/s/118418829849/scratchpad/rc; J="/CHEMIN/VERS/LE/PROJET/Tech"; G="$HOME/Library/Application Support/minecraft"; K=$1; U=$2
[ -p $K.in ] || mkfifo $K.in; (exec tail -f /dev/null > $K.in) & echo $! > $K.hold
if [ $K = fab ]; then M=net.fabricmc.loader.impl.launch.knot.KnotClient; else M=net.minecraft.client.main.Main; fi
ID=$(python3 -I -c "import hashlib,uuid;print(uuid.UUID(bytes=hashlib.md5(b'OfflinePlayer:$U').digest(),version=3))")
export SDL_WINDOW_ACTIVATE_WHEN_SHOWN=0 SDL_MAC_BACKGROUND_APP=1 SDL_MOUSE_FOCUS_CLICKTHROUGH=0
nohup "$J/tools/jdk/Contents/Home/bin/java" -javaagent:agent.jar=$PWD/boot.jar -Drc.show=${SHOW:-true} -Drc.in=$PWD/$K.in -XstartOnFirstThread -Xmx3G --enable-native-access=ALL-UNNAMED --add-exports java.base/jdk.internal.misc=ALL-UNNAMED -Djava.awt.headless=true -Dminecraft.launcher.brand=test -cp "$(cat $K.cp)" $M --username $U --uuid $ID --accessToken 0 --version 26.4.1 --versionType release --gameDir $PWD/$K --assetsDir "$G/assets" --assetIndex 36 --width ${W:-1920} --height ${H:-1080} --quickPlayMultiplayer localhost:25598 > $K.log 2>&1 &
echo $! > $K.pid
