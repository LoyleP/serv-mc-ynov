#!/usr/bin/env bash
# Installs the network as systemd services on the OVHcloud VPS (Debian 12+ / Ubuntu 24.04+: Python 3.11+ is needed). Run as root, AFTER
# harden-vps.sh, once the project (with the server jars and worlds) is in /opt/ynov/serv-mc-ynov:
#     sudo bash /opt/ynov/serv-mc-ynov/deploy/install-services.sh
# Safe to run again: existing secrets, passwords and settings are kept.
#
# What it does: Java 25 (Eclipse Temurin), MariaDB listening on 127.0.0.1 only with a dedicated database user and a
# random password, the Velocity forwarding secret, the plugin's database settings, systemd services (sandboxed),
# daily backups. It does NOT start the servers: see the last lines it prints.
set -euo pipefail

MC_USER="minecraft"
ROOT="${ROOT:-/opt/ynov/serv-mc-ynov}"
BACKUPS="${BACKUPS:-/opt/ynov/backups}"
DB_NAME="ynov"
DB_USER="ynov"
JAVA_MAJOR=25
ETC=/etc/ynov
SRC="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

[[ $EUID -eq 0 ]] || { echo "run as root (sudo)"; exit 1; }
id "$MC_USER" >/dev/null 2>&1 || { echo "user $MC_USER missing: run deploy/harden-vps.sh first"; exit 1; }
for d in velocity lobby survival; do
  [[ -d "$ROOT/$d" ]] || { echo "missing $ROOT/$d: copy the servers (jars, worlds, configs) first"; exit 1; }
done

echo "== Java $JAVA_MAJOR"
if ! java -version 2>&1 | grep -qE "version \"$JAVA_MAJOR"; then
  apt-get install -yq wget gpg ca-certificates
  install -d -m 0755 /etc/apt/keyrings
  wget -qO - https://packages.adoptium.net/artifactory/api/gpg/key/public | gpg --dearmor --yes -o /etc/apt/keyrings/adoptium.gpg
  codename="$(. /etc/os-release && echo "$VERSION_CODENAME")"
  echo "deb [signed-by=/etc/apt/keyrings/adoptium.gpg] https://packages.adoptium.net/artifactory/deb $codename main" \
    > /etc/apt/sources.list.d/adoptium.list
  apt-get update -q
  apt-get install -yq "temurin-$JAVA_MAJOR-jdk"
  update-alternatives --set java "$(update-alternatives --list java | grep "temurin-$JAVA_MAJOR" | head -1)"
fi
java -version 2>&1 | head -1

echo "== MariaDB (local only)"
apt-get install -yq mariadb-server mariadb-client python3 sqlite3
cat > /etc/mysql/mariadb.conf.d/60-ynov.cnf <<'EOF'
# Ynov: reachable from this machine only, no file import from clients.
[mysqld]
bind-address = 127.0.0.1
skip-name-resolve
local-infile = 0
max_connections = 200
EOF
systemctl enable --now mariadb
systemctl restart mariadb

install -d -m 0750 -o root -g "$MC_USER" "$ETC"
if [[ ! -f "$ETC/secrets.env" ]]; then
  db_pass="$(openssl rand -hex 24)"
  cat > "$ETC/secrets.env" <<EOF
# Secrets of the Ynov network. Owner root, group $MC_USER, mode 0640. Never copy this file into git.
YNOV_ENV=production
YNOV_CAMPUS_DB_PASSWORD=$db_pass
# Password of the SMTP account that sends the student verification codes:
YNOV_SMTP_PASSWORD=
EOF
fi
chown root:"$MC_USER" "$ETC/secrets.env"
chmod 0640 "$ETC/secrets.env"
db_pass="$(sed -n 's/^YNOV_CAMPUS_DB_PASSWORD=//p' "$ETC/secrets.env")"
[[ -n "$db_pass" ]] || { echo "YNOV_CAMPUS_DB_PASSWORD is empty in $ETC/secrets.env"; exit 1; }
# Root logs in through the unix socket (no password). The password goes through stdin, never on a command line.
mariadb <<EOF
CREATE DATABASE IF NOT EXISTS \`$DB_NAME\` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
CREATE USER IF NOT EXISTS '$DB_USER'@'localhost' IDENTIFIED BY '$db_pass';
CREATE USER IF NOT EXISTS '$DB_USER'@'127.0.0.1' IDENTIFIED BY '$db_pass';
ALTER USER '$DB_USER'@'localhost' IDENTIFIED BY '$db_pass';
ALTER USER '$DB_USER'@'127.0.0.1' IDENTIFIED BY '$db_pass';
GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, INDEX, ALTER ON \`$DB_NAME\`.* TO '$DB_USER'@'localhost';
GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, INDEX, ALTER ON \`$DB_NAME\`.* TO '$DB_USER'@'127.0.0.1';
DELETE FROM mysql.user WHERE User = '';
DROP DATABASE IF EXISTS test;
FLUSH PRIVILEGES;
EOF
home="$(getent passwd "$MC_USER" | cut -d: -f6)"
printf '[client]\nuser=%s\npassword=%s\nhost=localhost\n' "$DB_USER" "$db_pass" > "$home/.my.cnf"
chown "$MC_USER":"$MC_USER" "$home/.my.cnf"
chmod 0600 "$home/.my.cnf"

echo "== per-server settings"
for n in velocity lobby survival; do
  [[ -f "$ETC/$n.env" ]] || install -m 0644 "$SRC/env/$n.env" "$ETC/$n.env"
done

echo "== Velocity secret, plugin database, backend addresses"
python3 -I - "$ROOT" <<'EOF'
import re, secrets, sys
from pathlib import Path
root = Path(sys.argv[1])
secret_file = root / "velocity" / "forwarding.secret"
secret = secret_file.read_text().strip() if secret_file.is_file() else ""
if len(secret) < 32:
    secret = secrets.token_urlsafe(48)
    secret_file.write_text(secret)
    print("new forwarding secret generated")
secret_file.chmod(0o600)
for server in ("lobby", "survival"):
    paper = root / server / "config" / "paper-global.yml"
    if paper.is_file():
        text = paper.read_text(encoding="utf-8")
        new = re.sub(r"(?m)(^  velocity:\n(?:    .*\n)*?    secret: ).*$", lambda m: m.group(1) + "'" + secret + "'", text)
        if new != text:
            paper.write_text(new, encoding="utf-8")
            print(f"{server}: paper-global.yml secret updated")
    props = root / server / "server.properties"
    if props.is_file():
        text = props.read_text(encoding="utf-8")
        new = re.sub(r"(?m)^server-ip=.*$", "server-ip=127.0.0.1", text)
        if "server-ip=" not in new:
            new += "\nserver-ip=127.0.0.1\n"
        if new != text:
            props.write_text(new, encoding="utf-8")
            print(f"{server}: server-ip set to 127.0.0.1")
        props.chmod(0o600)
    cfg = root / server / "plugins" / "YnovCampus" / "config.yml"
    if cfg.is_file():
        text = cfg.read_text(encoding="utf-8")
        new = re.sub(r'(?m)^  url: "jdbc:sqlite:[^"]*"', '  url: "jdbc:mysql://127.0.0.1:3306/ynov"', text)
        new = re.sub(r'(?m)^(database:\n(?:[ #].*\n)*?)  user: ""', r'\1  user: "ynov"', new)
        if new != text:
            cfg.write_text(new, encoding="utf-8")
            print(f"{server}: YnovCampus now uses MariaDB")
        cfg.chmod(0o600)
EOF

echo "== files"
install -d -m 0700 -o "$MC_USER" -g "$MC_USER" "$BACKUPS" "$ROOT/.run"
touch "$ROOT/.run/production"
rm -f "$ROOT/.run/testmode"
chown -R "$MC_USER":"$MC_USER" "$ROOT"
chmod +x "$ROOT"/deploy/*.sh "$ROOT"/scripts/*.sh 2>/dev/null || true

echo "== systemd"
for f in "$SRC"/systemd/*; do
  sed -e "s|@ROOT@|$ROOT|g" -e "s|@USER@|$MC_USER|g" -e "s|@BACKUPS@|$BACKUPS|g" "$f" \
    > "/etc/systemd/system/$(basename "$f")"
done
systemctl daemon-reload
systemctl enable ynov.target ynov@velocity.service ynov@lobby.service ynov@survival.service ynov-backup.timer
systemctl start ynov-backup.timer

cat <<EOF

Installed. Before the first start:
  1. Check memory in $ETC/survival.env (8G minimum for 200 players) and the jar names in $ETC/*.env.
  2. Student verification: put the SMTP password in $ETC/secrets.env (YNOV_SMTP_PASSWORD).
  3. Start:            systemctl start ynov.target
     Security checks:  journalctl -u ynov-prepare      (if nothing starts, the reason is here)
     Logs:             journalctl -u ynov@survival -f
     Console:          sudo -u $MC_USER $ROOT/deploy/console.sh survival "say Bonjour"
     Stop / restart:   systemctl stop ynov.target  /  systemctl restart ynov.target
     Backup now:       systemctl start ynov-backup   (archives in $BACKUPS)
EOF
