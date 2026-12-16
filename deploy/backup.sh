#!/usr/bin/env bash
# Daily backup of the worlds, plugin data and database, on the VPS. Run as the "minecraft" user, from cron:
#   crontab -e   (as minecraft)   then add:   30 5 * * * /opt/ynov/serv-mc-ynov/deploy/backup.sh
# Keeps the last KEEP archives (default 14). Archives are readable by the minecraft user only.
# Copy them off the VPS too (OVH Object Storage, another machine): a backup on the same disk dies with the disk.
set -euo pipefail
umask 077

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
DEST="${BACKUP_DIR:-/opt/ynov/backups}"
KEEP="${KEEP:-14}"
DB_NAME="${DB_NAME:-ynov}"
RUN="$ROOT/.run"
stamp="$(date +%Y-%m-%d_%H%M)"
work="$(mktemp -d)"
# Whatever happens (even a failed backup), the servers get saving turned back on.
trap 'rm -rf "$work"; console survival save-on; console lobby save-on' EXIT
mkdir -p "$DEST"

# Sends a console command to a running server through its input pipe (see scripts/servers.sh). No-op if stopped.
console() {
  [[ -p "$RUN/$1.in" ]] || return 0
  timeout 3 sh -c 'printf "%s\n" "$1" > "$2"' sh "$2" "$RUN/$1.in" || true
}

echo "== flush worlds to disk"
for s in lobby survival; do console "$s" "save-off"; console "$s" "save-all flush"; done
sleep 15

echo "== database"
if command -v mariadb-dump >/dev/null && [[ -f "$HOME/.my.cnf" ]]; then
  # Credentials come from ~/.my.cnf (chmod 600), never from the command line where "ps" would show them.
  mariadb-dump --single-transaction --quick "$DB_NAME" > "$work/$DB_NAME.sql"
elif [[ -f "$ROOT/shared/campus.db" ]]; then
  # Consistent copy even while the servers write to it (SQLite online backup API).
  python3 -I -c 'import sqlite3, sys; s = sqlite3.connect(sys.argv[1]); d = sqlite3.connect(sys.argv[2]); s.backup(d); d.close()' \
    "$ROOT/shared/campus.db" "$work/campus.db"
fi

echo "== files"
items=()
for p in survival/world survival/world_nether survival/world_the_end lobby/world \
         survival/plugins lobby/plugins velocity/velocity.toml shared/whitelist.json shared/ops.json; do
  [[ -e "$ROOT/$p" ]] && items+=("$p")
done
tar -czf "$DEST/ynov_$stamp.tar.gz" -C "$ROOT" "${items[@]}" -C "$work" .

echo "== rotation (keep $KEEP)"
ls -1t "$DEST"/ynov_*.tar.gz | tail -n +"$((KEEP + 1))" | xargs -r rm --
ls -lh "$DEST" | tail -n 3
echo "backup ok: $DEST/ynov_$stamp.tar.gz"
