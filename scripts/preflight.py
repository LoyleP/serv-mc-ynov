"""Security checks run by servers.sh before every start, after sync.py. Refuses to start on a dangerous setting.

Checks the connection chain: players -> Velocity (Mojang auth, modern forwarding) -> lobby/survival (reachable from
the proxy only, whitelist on). Run it by hand any time: python3 -I scripts/preflight.py [--root DIR]

Production = file .run/production exists, or environment variable YNOV_ENV=production. In production, test mode is
refused and the warnings below that only matter on a public server become errors.
"""
import os
import re
import sys
import tomllib
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))  # -I removes it; this folder is part of the project
import game_hardening  # noqa: E402

ROOT = Path(__file__).resolve().parent.parent
if len(sys.argv) == 3 and sys.argv[1] == "--root":
    ROOT = Path(sys.argv[2]).resolve()
BACKENDS = ("lobby", "survival")
LOCAL_HOSTS = ("127.0.0.1", "localhost", "::1", "[::1]")
MIN_SECRET = 32
EXPECTED_PLAYERS = 200

production = (ROOT / ".run" / "production").exists() or os.environ.get("YNOV_ENV", "").lower() == "production"
test = (ROOT / ".run" / "testmode").exists()
errors, warnings = [], []


def fail(msg):
    errors.append(msg)


def warn(msg, prod_error=False):
    (errors if prod_error and production else warnings).append(msg)


def private_file(path):
    """Secrets must not be readable by other users of the machine (Linux/macOS only)."""
    if os.name == "nt" or not path.is_file():
        return
    if path.stat().st_mode & 0o077:
        warn(f"{path.relative_to(ROOT)} is readable by other users: chmod 600 {path.relative_to(ROOT)}",
             prod_error=True)


def plugin_value(text, section, key):
    """Value of "  key:" inside a top-level "section:" block of a simple YAML file, or None."""
    m = re.search(rf"(?m)^{section}:\n((?:[ #].*\n|\n)*)", text)
    if not m:
        return None
    v = re.search(rf"(?m)^  {key}: *(.*?) *(#.*)?$", m.group(1))
    return v.group(1).strip("\"'") if v else None


def properties(path):
    out = {}
    for line in path.read_text(encoding="utf-8").splitlines():
        line = line.strip()
        if line and not line.startswith("#") and "=" in line:
            k, v = line.split("=", 1)
            out[k.strip()] = v.strip()
    return out


if production and hasattr(os, "geteuid") and os.geteuid() == 0:
    fail("running as root: start the servers as the dedicated user (sudo -u minecraft ...), so a hacked plugin "
         "cannot take over the whole machine")

if test and production:
    fail("test mode (.run/testmode) is ON on a production server: anyone could join without a Mojang account. "
         "Run test-bot/testmode.py off, or delete .run/testmode.")

# ---------------------------------------------------------------- Velocity
secret = None
toml_path = ROOT / "velocity" / "velocity.toml"
if not toml_path.is_file():
    fail(f"missing {toml_path}")
else:
    v = tomllib.loads(toml_path.read_text(encoding="utf-8"))
    if v.get("online-mode") is not True and not test:
        fail("velocity.toml: online-mode must be true (Mojang authentication)")
    if v.get("force-key-authentication") is not True:
        warn("velocity.toml: force-key-authentication should be true (signed chat, blocks some spoofing)")
    if str(v.get("player-info-forwarding-mode", "")).lower() != "modern":
        fail('velocity.toml: player-info-forwarding-mode must be "modern" (the only one that cannot be forged)')
    if v.get("show-max-players", 500) < EXPECTED_PLAYERS:
        warn(f"velocity.toml: show-max-players below {EXPECTED_PLAYERS}")
    secret_file = ROOT / "velocity" / v.get("forwarding-secret-file", "forwarding.secret")
    private_file(secret_file)
    if not secret_file.is_file():
        fail(f"missing forwarding secret {secret_file}")
    else:
        secret = secret_file.read_text(encoding="utf-8").strip()
        if len(secret) < MIN_SECRET:
            fail(f"{secret_file.name}: secret shorter than {MIN_SECRET} characters; generate one with: "
                 "openssl rand -base64 48 | tr -d '\\n' > velocity/forwarding.secret")
    for name, address in v.get("servers", {}).items():
        if name == "try":
            continue
        host = str(address).rsplit(":", 1)[0]
        if host not in LOCAL_HOSTS:
            warn(f"velocity.toml: server {name} at {address} is not on this machine; backends should listen on "
                 "127.0.0.1 only", prod_error=True)
    adv = v.get("advanced", {})
    if adv.get("login-ratelimit", 3000) < 1000:
        warn("velocity.toml: advanced.login-ratelimit below 1000 ms makes login flooding easier")
    if adv.get("haproxy-protocol") is True:
        warn("velocity.toml: haproxy-protocol is on; make sure only your proxy can reach port 25565", prod_error=True)
    if v.get("query", {}).get("enabled") is True:
        warn("velocity.toml: query is on; it publishes the player list and plugins")

# ---------------------------------------------------------------- Paper backends
for server in BACKENDS:
    props_path = ROOT / server / "server.properties"
    if not props_path.is_file():
        fail(f"missing {props_path}")
        continue
    p = properties(props_path)
    if p.get("server-ip", "") not in LOCAL_HOSTS:
        warn(f"{server}/server.properties: server-ip should be 127.0.0.1 so players can only come through Velocity",
             prod_error=True)
    plugin_cfg = ROOT / server / "plugins" / "YnovCampus" / "config.yml"
    verification = plugin_cfg.is_file() and re.search(r"(?m)^verification:\n(?:[ #].*\n)*?  enabled: true\b",
                                                       plugin_cfg.read_text(encoding="utf-8").replace("\r\n", "\n"))
    if not verification and (p.get("white-list") != "true" or p.get("enforce-whitelist") != "true"):
        fail(f"{server}/server.properties: white-list and enforce-whitelist must both be true "
             "(or turn on verification in plugins/YnovCampus/config.yml)")
    if p.get("enable-rcon") == "true":
        if len(p.get("rcon.password", "")) < 20:
            fail(f"{server}/server.properties: RCON is on with a weak password (20+ characters, or disable it)")
        else:
            warn(f"{server}/server.properties: RCON is on; keep its port {p.get('rcon.port', '25575')} closed in "
                 "the firewall")
    if p.get("enable-query") == "true":
        warn(f"{server}/server.properties: enable-query is on")
    if p.get("enable-command-block") == "true":
        warn(f"{server}/server.properties: command blocks are on; anyone given one can run any command")
    if int(p.get("max-players", "20") or 20) < EXPECTED_PLAYERS:
        warn(f"{server}/server.properties: max-players below {EXPECTED_PLAYERS}")
    if server == "survival" and (int(p.get("view-distance", "10") or 10) > 10
                                 or int(p.get("simulation-distance", "10") or 10) > 8):
        warn("survival/server.properties: view-distance above 10 or simulation-distance above 8 will lag with "
             f"{EXPECTED_PLAYERS} players (lag is an outage too)")
    private_file(props_path)

    plugin_cfg_path = ROOT / server / "plugins" / "YnovCampus" / "config.yml"
    if plugin_cfg_path.is_file():
        private_file(plugin_cfg_path)
        text = plugin_cfg_path.read_text(encoding="utf-8").replace("\r\n", "\n")
        if plugin_value(text, "database", "password"):
            warn(f"{server}/plugins/YnovCampus/config.yml: database password written in the file; leave it empty "
                 "and set YNOV_CAMPUS_DB_PASSWORD instead", prod_error=True)
        if re.search(r"(?m)^    password: *[\"']?[^\"'#\s]", text):
            warn(f"{server}/plugins/YnovCampus/config.yml: SMTP password written in the file; leave it empty and "
                 "set YNOV_SMTP_PASSWORD instead", prod_error=True)
        url = plugin_value(text, "database", "url") or ""
        if production and url.startswith("jdbc:sqlite"):
            warn(f"{server}: SQLite database in production; use MariaDB (see config.yml)")

    paper = ROOT / server / "config" / "paper-global.yml"
    if not paper.is_file():
        fail(f"missing {paper}")
        continue
    m = re.search(r"(?m)^  velocity:\n((?:    .*\n?)+)", paper.read_text(encoding="utf-8"))
    block = m.group(1) if m else ""
    if not re.search(r"(?m)^    enabled: true\s*$", block):
        fail(f"{server}/config/paper-global.yml: proxies.velocity.enabled must be true")
    sm = re.search(r"(?m)^    secret: ['\"]?(.*?)['\"]?\s*$", block)
    if secret is not None and (not sm or sm.group(1) != secret):
        fail(f"{server}/config/paper-global.yml: proxies.velocity.secret differs from velocity/forwarding.secret")

# ---------------------------------------------------------------- exploits, lag machines, cheats
for server, file, key, current, wanted, why, fixable, prod, ok in game_hardening.evaluate(ROOT):
    if ok:
        continue
    if current is None:
        warn(f"{server}/{file}: setting {key} not found, check it by hand ({why})")
    else:
        fix = " (python3 -I scripts/game_hardening.py --apply fixes it)" if fixable and wanted else ""
        warn(f"{server}/{file}: {key} = {current}" + (f", should be {wanted}" if wanted else "") + f": {why}{fix}",
             prod_error=prod)
if production:
    for why in game_hardening.missing_plugins(ROOT):
        warn(f"survival/plugins: missing {why}")

# ---------------------------------------------------------------- report
for w in warnings:
    print("WARN ", w)
for e in errors:
    print("ERROR", e)
print("preflight:", "FAILED" if errors else "ok", f"({len(errors)} errors, {len(warnings)} warnings,",
      "production" if production else "local", "| test mode", "ON)" if test else "off)")
sys.exit(1 if errors else 0)
