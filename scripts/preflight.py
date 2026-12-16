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

ROOT = Path(__file__).resolve().parent.parent
if len(sys.argv) == 3 and sys.argv[1] == "--root":
    ROOT = Path(sys.argv[2]).resolve()
BACKENDS = ("lobby", "survival")
LOCAL_HOSTS = ("127.0.0.1", "localhost", "::1", "[::1]")
MIN_SECRET = 32

production = (ROOT / ".run" / "production").exists() or os.environ.get("YNOV_ENV", "").lower() == "production"
test = (ROOT / ".run" / "testmode").exists()
errors, warnings = [], []


def fail(msg):
    errors.append(msg)


def warn(msg, prod_error=False):
    (errors if prod_error and production else warnings).append(msg)


def properties(path):
    out = {}
    for line in path.read_text(encoding="utf-8").splitlines():
        line = line.strip()
        if line and not line.startswith("#") and "=" in line:
            k, v = line.split("=", 1)
            out[k.strip()] = v.strip()
    return out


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
    secret_file = ROOT / "velocity" / v.get("forwarding-secret-file", "forwarding.secret")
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

# ---------------------------------------------------------------- report
for w in warnings:
    print("WARN ", w)
for e in errors:
    print("ERROR", e)
print("preflight:", "FAILED" if errors else "ok", f"({len(errors)} errors, {len(warnings)} warnings,",
      "production" if production else "local", "| test mode", "ON)" if test else "off)")
sys.exit(1 if errors else 0)
