# Serveur Minecraft Ynov

Inter-campus survival server for Ynov students: Velocity proxy, a lobby and a shared survival world (Paper 26.3),
a campus-selection plugin, Plan analytics on MariaDB.

## Contents
- `plugin-src/ynov-campus/` : the YnovCampus plugin (`./build.sh` builds `build/YnovCampus.jar`).
- `scripts/` : local network control (`servers.sh`), whitelist/ops/auth sync (`sync.py`), security checks run
  before every start (`preflight.py`), server ping (`mcping.py`).
- `deploy/` : VPS setup: `harden-vps.sh` (first boot), `install-services.sh` (Java, MariaDB, sandboxed systemd
  services, daily backups), `backup.sh`, `console.sh`. `docs/SECURITE.md` : security and connection setup.
- `docs/rapports/` : short report per feature (in French), with the steps to run the server.
- `test-bot/` : end-to-end bot test of the campus flow (`testmode.py`, `test.js`).
- `shared/*.example.json` : format of the real whitelist and ops files, which are kept out of git.

## Not in git (by design)
Server jars, worlds, the JDK, database files and passwords, `forwarding.secret`, player lists, and third-party maps
(their licenses forbid redistribution). See `.gitignore`.
