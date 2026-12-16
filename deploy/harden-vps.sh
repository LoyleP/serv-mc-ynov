#!/usr/bin/env bash
# First-boot hardening of the OVHcloud VPS (Debian 12 / Ubuntu 22.04+). Run once as root:  sudo bash harden-vps.sh
# Safe to run again. What it does:
#   - system updates, automatic security updates
#   - a "minecraft" system user that runs the servers (never root)
#   - firewall: only SSH and the Velocity port are open; lobby, survival, MariaDB, RCON stay private
#   - fail2ban against SSH brute force
#   - SSH: key-only login and no root login, ONLY once a key is installed (so you cannot lock yourself out)
set -euo pipefail

SSH_PORT="${SSH_PORT:-22}"
MC_PORT="${MC_PORT:-25565}"     # Velocity, the only Minecraft port players use
MC_USER="minecraft"

[[ $EUID -eq 0 ]] || { echo "run as root (sudo)"; exit 1; }

echo "== packages"
export DEBIAN_FRONTEND=noninteractive
apt-get update -q
apt-get upgrade -yq
apt-get install -yq ufw fail2ban unattended-upgrades python3 sqlite3 openssl
dpkg-reconfigure -f noninteractive unattended-upgrades

echo "== user $MC_USER"
id "$MC_USER" >/dev/null 2>&1 || useradd --system --create-home --home-dir /opt/ynov --shell /usr/sbin/nologin "$MC_USER"

echo "== firewall"
ufw default deny incoming
ufw default allow outgoing
ufw allow "$SSH_PORT"/tcp comment "ssh"
ufw allow "$MC_PORT"/tcp comment "minecraft (velocity)"
ufw --force enable
ufw status verbose

echo "== fail2ban"
cat > /etc/fail2ban/jail.d/ynov.local <<EOF
[sshd]
enabled  = true
port     = $SSH_PORT
maxretry = 5
findtime = 10m
bantime  = 1h
EOF
systemctl enable --now fail2ban
systemctl restart fail2ban

echo "== ssh"
admin="${SUDO_USER:-root}"
home="$(getent passwd "$admin" | cut -d: -f6)"
if [[ -s "$home/.ssh/authorized_keys" ]]; then
  # Run through sudo from the OVH user (debian/ubuntu): root login goes off. Run as root itself: root keeps key login,
  # otherwise nobody could log in any more.
  root_login="no"; [[ "$admin" == root ]] && root_login="prohibit-password"
  cat > /etc/ssh/sshd_config.d/10-ynov.conf <<EOF
PasswordAuthentication no
KbdInteractiveAuthentication no
PermitRootLogin $root_login
MaxAuthTries 3
EOF
  sshd -t   # stops the script (set -e) before reloading a broken config
  systemctl reload ssh 2>/dev/null || systemctl reload sshd
  echo "SSH: key-only, root login: $root_login. Keep this session open and test a new login before closing it."
else
  echo "WARNING: no SSH key in $home/.ssh/authorized_keys; password login left ON."
  echo "         Add your key (ssh-copy-id), then run this script again."
fi

echo "== production flag"
mkdir -p /opt/ynov/serv-mc-ynov/.run
touch /opt/ynov/serv-mc-ynov/.run/production
chown -R "$MC_USER":"$MC_USER" /opt/ynov

cat <<EOF

Done. Next steps (see docs/SECURITE.md):
  1. Put the project in /opt/ynov/serv-mc-ynov, owned by $MC_USER.
  2. MariaDB: bind-address = 127.0.0.1, one user with rights on the ynov database only.
  3. Export YNOV_CAMPUS_DB_PASSWORD in the service environment, not in config.yml.
  4. Generate the Velocity secret: openssl rand -base64 48 | tr -d '\n' > velocity/forwarding.secret
  5. Run: sudo -u $MC_USER python3 -I scripts/preflight.py   (must say "ok")
EOF
