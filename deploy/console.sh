#!/usr/bin/env bash
# Sends a command to a server console on the VPS. Run as the minecraft user:
#   sudo -u minecraft /opt/ynov/serv-mc-ynov/deploy/console.sh survival "say Bonjour"
# The answer appears in the logs:  journalctl -u ynov@survival -f
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
server="${1:-}"
shift || true
case "$server" in
  velocity|lobby|survival) ;;
  *) echo "usage: $0 velocity|lobby|survival <command...>"; exit 1 ;;
esac
[[ $# -gt 0 ]] || { echo "no command given"; exit 1; }
pipe="$ROOT/.run/$server.in"
[[ -p "$pipe" ]] || { echo "$server is not running (no $pipe)"; exit 1; }
# The command is passed as data, never evaluated by a shell.
timeout 3 sh -c 'printf "%s\n" "$1" > "$2"' sh "$*" "$pipe"
echo "sent to $server: $*"
