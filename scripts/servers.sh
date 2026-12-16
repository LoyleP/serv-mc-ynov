#!/bin/zsh
# Start/stop the local network: velocity (proxy), lobby and survival, in the background.
# Usage: scripts/servers.sh start | stop | restart | status | cmd <velocity|lobby|survival> <console command...>
ROOT="${0:A:h:h}"
RUN="$ROOT/.run"
mkdir -p "$RUN"
names=(velocity lobby survival)

case "$1" in
  start)
    if pgrep -f "tools/jdk/Contents/Home/bin/java.*(paper|velocity)\\.jar" >/dev/null; then echo "already running: run stop first"; exit 1; fi
    python3 -I "$ROOT/scripts/sync.py" || { echo "sync failed, not starting"; exit 1; }
    python3 -I "$ROOT/scripts/preflight.py" || { echo "security preflight failed, not starting"; exit 1; }
    if ! pgrep -f "mariadbd.*$ROOT/db/my.cnf" >/dev/null; then
      ( cd "$ROOT/db" && nohup /opt/homebrew/opt/mariadb/bin/mariadbd --defaults-file="$ROOT/db/my.cnf" > "$RUN/db.log" 2>&1 & )
      for i in {1..20}; do [[ -S "$RUN/mariadb.sock" ]] && break; sleep 1; done
    fi
    for n in $names; do
      [[ -p "$RUN/$n.in" ]] || mkfifo "$RUN/$n.in"
      ( cd "$ROOT/$n" && nohup sh -c "tail -f '$RUN/$n.in' | ./start.sh" > "$RUN/$n.log" 2>&1 & )
    done
    echo "starting (about 30 seconds)" ;;
  stop)
    for n in $names; do
      [[ -p "$RUN/$n.in" ]] || continue
      if [[ $n == velocity ]]; then c=shutdown; else c=stop; fi
      timeout 3 sh -c "echo $c > '$RUN/$n.in'"
    done
    for i in {1..20}; do pgrep -f "tools/jdk/Contents/Home/bin/java.*(paper|velocity)\.jar" >/dev/null || break; sleep 2; done
    # Anything still alive after 40 s gets a SIGTERM (a graceful shutdown for Paper and Velocity).
    pkill -TERM -f "tools/jdk/Contents/Home/bin/java.*(paper|velocity)\.jar" 2>/dev/null
    for i in {1..15}; do pgrep -f "tools/jdk/Contents/Home/bin/java.*(paper|velocity)\.jar" >/dev/null || break; sleep 2; done
    pkill -f "tail -f '$RUN/" 2>/dev/null
    pkill -TERM -f "mariadbd.*$ROOT/db/my.cnf" 2>/dev/null
    for i in {1..15}; do pgrep -f "mariadbd.*$ROOT/db/my.cnf" >/dev/null || break; sleep 1; done
    if pgrep -f "tools/jdk/Contents/Home/bin/java.*(paper|velocity)\.jar" >/dev/null; then echo "servers still running"; exit 1; fi ;;
  restart) "$0" stop; "$0" start ;;
  status) python3 -I "$ROOT/scripts/mcping.py" 25565 25566 25567 ;;
  cmd)
    n="$2"; shift 2
    (( ${names[(Ie)$n]} )) || { echo "unknown server: $n"; exit 1; }
    # The command is passed as an argument, never pasted into the shell code (no injection through quotes).
    timeout 3 sh -c 'printf "%s\n" "$1" > "$2"' sh "$*" "$RUN/$n.in" ;;
  *) echo "usage: $0 start|stop|restart|status|cmd <server> <command>" ;;
esac
