"""Switches the LOCAL network to a test mode where unauthenticated bots can join, and back.

Usage: python3 -I testmode.py on|off      (restarts all three servers)

While test mode is ON, real players cannot join. Every start goes through scripts/sync.py, which restores the real
whitelist and normal authentication unless the flag file .run/testmode exists.
"""
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
FLAG = ROOT / ".run" / "testmode"

if len(sys.argv) != 2 or sys.argv[1] not in ("on", "off"):
    sys.exit(__doc__)
servers = str(ROOT / "scripts" / "servers.sh")
subprocess.run([servers, "stop"], check=True)
FLAG.parent.mkdir(exist_ok=True)
if sys.argv[1] == "on":
    FLAG.touch()
else:
    FLAG.unlink(missing_ok=True)
subprocess.run([servers, "start"], check=True)
print("TEST MODE", "ON: bots can join, real players cannot" if sys.argv[1] == "on" else "OFF: normal authentication restored")
