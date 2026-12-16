"""Run by servers.sh before every start (servers stopped). Rebuilds the whitelists from shared/whitelist.json and
forces authentication to match the test-mode flag, so a forgotten test mode can never survive a restart.

shared/whitelist.json and shared/ops.json are the single source of truth for real players and operators: edit THEM.
Test mode = file .run/testmode exists.
"""
import hashlib, json, re, sqlite3, uuid
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
BOT = "YnovBot"
test = (ROOT / ".run" / "testmode").exists()


def offline_uuid(name):
    h = bytearray(hashlib.md5(("OfflinePlayer:" + name).encode()).digest())
    h[6] = (h[6] & 0x0F) | 0x30
    h[8] = (h[8] & 0x3F) | 0x80
    return str(uuid.UUID(bytes=bytes(h)))


master = ROOT / "shared" / "whitelist.json"
players = json.loads(master.read_text(encoding="utf-8"))
bot_uuid = offline_uuid(BOT)
entries = [p for p in players if p["uuid"] != bot_uuid]
if test:
    entries.append({"uuid": bot_uuid, "name": BOT})
for server in ("lobby", "survival"):
    (ROOT / server / "whitelist.json").write_text(json.dumps(entries, indent=2), encoding="utf-8")

ops = json.loads((ROOT / "shared" / "ops.json").read_text(encoding="utf-8"))
for server in ("lobby", "survival"):
    (ROOT / server / "ops.json").write_text(json.dumps(ops, indent=2), encoding="utf-8")

value = "false" if test else "true"
toml = ROOT / "velocity" / "velocity.toml"
toml.write_text(re.sub(r"(?m)^online-mode = (true|false)", f"online-mode = {value}", toml.read_text(encoding="utf-8"), count=1), encoding="utf-8")
for server in ("lobby", "survival"):
    cfg = ROOT / server / "config" / "paper-global.yml"
    cfg.write_text(re.sub(r"(  velocity:\n    enabled: true\n    online-mode: )(true|false)", lambda m: m.group(1) + value,
                          cfg.read_text(encoding="utf-8")), encoding="utf-8")
db = sqlite3.connect(ROOT / "shared" / "campus.db")
db.execute("CREATE TABLE IF NOT EXISTS campus_players (uuid VARCHAR(36) NOT NULL PRIMARY KEY, "
           "name VARCHAR(16) NOT NULL, campus VARCHAR(48) NOT NULL, spawned INT NOT NULL DEFAULT 0)")
db.execute("CREATE TABLE IF NOT EXISTS campus_verified (uuid VARCHAR(36) NOT NULL PRIMARY KEY, "
           "name VARCHAR(16) NOT NULL, email_hash VARCHAR(80) NOT NULL UNIQUE, verified_at BIGINT NOT NULL)")
db.execute("DELETE FROM campus_verified WHERE uuid = ?", (bot_uuid,))
if test:
    # The test bot has no school e-mail: it is verified for the duration of test mode only.
    db.execute("INSERT INTO campus_verified VALUES (?, ?, ?, 0)", (bot_uuid, BOT, "test-bot:" + bot_uuid))
else:
    db.execute("DELETE FROM campus_players WHERE uuid = ?", (bot_uuid,))
db.commit()
print("whitelist:", ", ".join(p["name"] for p in entries), "| test mode", "ON" if test else "off")
