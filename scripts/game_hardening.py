"""Game-server hardening: Paper settings against exploits, lag machines and cheats, and the plugins a public
survival server needs. Used by preflight.py (checks) and runnable on its own to fix the settings:

    python3 -I scripts/game_hardening.py            show what would change
    python3 -I scripts/game_hardening.py --apply    change it (a .bak copy of each file is kept)

Only existing settings are changed, never added: if Paper renamed one, it is reported instead.
"""
import re
import shutil
import sys
import time
from pathlib import Path

LINE = re.compile(r"^(?P<indent> *)(?P<key>[A-Za-z0-9_.-]+):(?P<rest>.*)$")


def scalars(text):
    """{"a.b.c": (line number, value)} for every "key: value" of a block-style YAML file (lists are skipped)."""
    out, stack = {}, []
    for i, line in enumerate(text.splitlines()):
        if not line.strip() or line.lstrip().startswith(("#", "-")):
            continue
        m = LINE.match(line)
        if not m:
            continue
        indent = len(m.group("indent"))
        while stack and stack[-1][0] >= indent:
            stack.pop()
        stack.append((indent, m.group("key")))
        value = re.sub(r"\s+#.*$", "", m.group("rest")).strip()
        if value:
            out[".".join(k for _, k in stack)] = (i, value.strip("'\""))
    return out


def set_value(text, line_no, value):
    lines = text.splitlines(keepends=True)
    m = re.match(r"^( *[A-Za-z0-9_.-]+:)[^\n#]*?( +#[^\n]*)?(\r?\n)?$", lines[line_no])
    lines[line_no] = f"{m.group(1)} {value}{m.group(2) or ''}{m.group(3) or ''}"
    return "".join(lines)


# (file inside the server folder, setting, servers, wanted value or test, fixable, why, error in production)
RULES = [
    ("config/paper-global.yml", "unsupported-settings.allow-piston-duplication", "both", "false", True,
     "item duplication with pistons", True),
    ("config/paper-global.yml", "unsupported-settings.allow-headless-pistons", "both", "false", True,
     "headless pistons break bedrock and protected blocks", True),
    ("config/paper-global.yml", "unsupported-settings.allow-permanent-block-break-exploits", "both", "false", True,
     "breaking bedrock and end portals", True),
    ("config/paper-global.yml", "unsupported-settings.perform-username-validation", "both", "true", True,
     "odd usernames that impersonate others", True),
    ("config/paper-global.yml", "packet-limiter.all-packets.max-packet-rate", "both", lambda v: float(v) <= 500,
     False, "a hacked client flooding packets to lag the server (keep 500 or less)", False),
    ("config/paper-global.yml", "packet-limiter.all-packets.action", "both", "KICK", True,
     "packet flooders must be kicked, not just slowed", False),
    ("config/paper-global.yml", "spam-limiter.incoming-packet-threshold", "both", lambda v: int(v) <= 300, False,
     "command and tab-complete spam (keep 300 or less)", False),
    ("config/paper-global.yml", "item-validation.book-size.page-max", "both", lambda v: int(v) <= 2560, False,
     "giant books that crash clients and bloat the world (keep 2560 or less)", False),
    ("config/paper-global.yml", "misc.max-joins-per-tick", "both", lambda v: int(v) <= 5, False,
     "join floods (keep 5 or less)", False),
    ("config/paper-world-defaults.yml", "anticheat.anti-xray.enabled", "survival", "true", True,
     "x-ray cheats that show every ore through the ground", True),
    ("config/paper-world-defaults.yml", "misc.redstone-implementation", "survival", "ALTERNATE_CURRENT", True,
     "redstone lag machines (much faster redstone, same behaviour)", False),
    ("config/paper-world-defaults.yml", "environment.optimize-explosions", "survival", "true", True,
     "lag from large TNT explosions", False),
    ("config/paper-world-defaults.yml", "chunks.prevent-moving-into-unloaded-chunks", "survival", "true", True,
     "flying into unloaded chunks faster than the server can load them", False),
    ("config/paper-world-defaults.yml", "fixes.disable-unloaded-chunk-enderpearl-exploit", "survival", "true", True,
     "ender pearl stasis exploits", False),
    ("config/paper-world-defaults.yml", "collisions.max-entity-collisions", "survival", lambda v: int(v) <= 8, False,
     "lag from crammed mobs (keep 8 or less)", False),
] + [
    ("config/paper-world-defaults.yml", f"chunks.entity-per-chunk-save-limit.{e}", "survival",
     lambda v: 0 <= int(v) <= 64, "32", f"chunks stuffed with {e.replace('_', ' ')}s so they crash when loaded", False)
    for e in ("arrow", "experience_orb", "snowball", "ender_pearl", "fireball", "small_fireball", "egg")
] + [
    ("server.properties", "allow-flight", "survival", "false", True, "fly cheats (vanilla kicks flying players)",
     False),
    ("server.properties", "enforce-secure-profile", "both", "true", True, "chat messages sent as someone else",
     False),
]

# A public survival server needs these (folder names of the jars, any version).
PLUGINS = [
    (("coreprotect",), "CoreProtect: logs every block and chest change, so any grief can be seen and rolled back"),
    (("griefprevention", "huskclaims", "lands", "griefdefender", "towny"),
     "a land-claim plugin (GriefPrevention, HuskClaims...): players protect their builds and chests from others"),
    (("grim", "vulcan", "spartan", "matrix", "polar"),
     "an anticheat (Grim is free): kill aura, reach, speed and fly cheats against other players"),
]


def properties_scalars(text):
    out = {}
    for i, line in enumerate(text.splitlines()):
        if line.strip() and not line.lstrip().startswith("#") and "=" in line:
            k, v = line.split("=", 1)
            out[k.strip()] = (i, v.strip())
    return out


def evaluate(root, servers=("lobby", "survival")):
    """[(server, file, setting, current, wanted, why, fixable, prod_error, ok)] for every rule; current None if
    the setting was not found."""
    results = []
    for server in servers:
        for file, key, where, want, fix, why, prod in RULES:
            if where not in ("both", server):
                continue
            path = root / server / file
            if not path.is_file():
                continue
            text = path.read_text(encoding="utf-8")
            table = properties_scalars(text) if file.endswith(".properties") else scalars(text)
            current = table.get(key, (None, None))[1]
            if current is None:
                ok = False
            elif callable(want):
                try:
                    ok = want(current)
                except ValueError:
                    ok = False
            else:
                ok = current.lower() == want.lower()
            wanted = fix if callable(want) and isinstance(fix, str) else (want if not callable(want) else None)
            results.append((server, file, key, current, wanted, why, fix is not False, prod, ok))
    return results


def missing_plugins(root, server="survival"):
    folder = root / server / "plugins"
    names = [p.name.lower() for p in folder.glob("*.jar")] if folder.is_dir() else []
    return [why for keys, why in PLUGINS if not any(k in n for n in names for k in keys)]


def apply(root):
    changed = 0
    for server, file, key, current, wanted, why, fixable, _, ok in evaluate(root):
        if ok or current is None or not fixable or wanted is None:
            continue
        path = root / server / file
        text = path.read_text(encoding="utf-8")
        table = properties_scalars(text) if file.endswith(".properties") else scalars(text)
        line_no = table[key][0]
        if file.endswith(".properties"):
            lines = text.splitlines(keepends=True)
            end = "\r\n" if lines[line_no].endswith("\r\n") else ("\n" if lines[line_no].endswith("\n") else "")
            lines[line_no] = f"{key}={wanted}{end}"
            new = "".join(lines)
        else:
            new = set_value(text, line_no, wanted)
        backup = path.with_name(path.name + time.strftime(".bak-%Y%m%d"))
        if not backup.exists():
            shutil.copy2(path, backup)
        path.write_text(new, encoding="utf-8")
        print(f"{server}/{file}: {key}: {current} -> {wanted}")
        changed += 1
    return changed


def main():
    root = Path(__file__).resolve().parent.parent
    doing = "--apply" in sys.argv
    if doing:
        n = apply(root)
        print(f"{n} setting(s) changed. Restart the servers to use them.")
    todo = 0
    for server, file, key, current, wanted, why, fixable, _, ok in evaluate(root):
        if ok:
            continue
        todo += 1
        if current is None:
            print(f"CHECK {server}/{file}: {key} not found (Paper renamed it?): {why}")
        else:
            hint = f" -> {wanted}" if wanted else ""
            fix = "" if fixable and wanted else " (change it by hand)"
            print(f"TODO  {server}/{file}: {key} = {current}{hint}{fix}: {why}")
    for why in missing_plugins(root):
        todo += 1
        print(f"TODO  survival/plugins: install {why}")
    if not todo:
        print("game hardening: everything ok")
    elif not doing:
        print("Run with --apply to change the settings marked with ->.")


if __name__ == "__main__":
    main()
