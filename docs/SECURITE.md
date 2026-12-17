# Sécurité et connexion

Comment le réseau est protégé, et ce qu'il faut vérifier avant de l'ouvrir aux étudiants.

## La chaîne de connexion

```
joueur ──(Internet, port 25565)──▶ Velocity ──(127.0.0.1, modern forwarding + secret)──▶ lobby / survival
                                       │
                         authentification Mojang (online-mode)
```

- **Velocity** est le seul point d'entrée public. Il vérifie le compte Microsoft/Mojang du joueur.
- **lobby** et **survival** écoutent seulement sur `127.0.0.1` : personne ne peut s'y connecter sans passer par
  Velocity. Leur `online-mode=false` est normal : c'est Velocity qui authentifie, puis il transmet l'identité
  signée avec le secret partagé (*modern forwarding*), qu'un client ne peut pas falsifier.
- La **whitelist** (`shared/whitelist.json`, recopiée par `sync.py`) filtre les joueurs autorisés.

## Vérification automatique au démarrage

`scripts/servers.sh start` lance `scripts/preflight.py`, qui **refuse de démarrer** si :

| Contrôle | Pourquoi |
|---|---|
| `online-mode = true` dans `velocity.toml` (hors mode test) | Sinon n'importe qui prend le pseudo de n'importe qui |
| `player-info-forwarding-mode = "modern"` | Seul mode de transfert d'identité qui ne se falsifie pas |
| `forwarding.secret` présent, 32+ caractères, identique dans les deux `paper-global.yml` | Sinon le transfert d'identité est cassé ou devinable |
| `white-list` et `enforce-whitelist` à `true` sur lobby et survival | Filtre des joueurs |
| RCON coupé, ou mot de passe de 20+ caractères | RCON donne la console admin |
| En production : mode test interdit, `server-ip=127.0.0.1`, backends locaux dans `velocity.toml` | Personne ne contourne Velocity |

Il prévient aussi (sans bloquer) pour `force-key-authentication`, `login-ratelimit`, les ports *query*, les
blocs de commande, une capacité sous 200 joueurs et une distance de vue qui ferait ramer le survival.

En production, il refuse en plus : les serveurs lancés en root, les fichiers secrets lisibles par d'autres
utilisateurs de la machine, et un mot de passe (base ou mail) écrit en clair dans `config.yml`.

La **production** est signalée par le fichier `.run/production` (créé par `deploy/install-services.sh`) ou par la
variable `YNOV_ENV=production`. Sur une machine de production, `test-bot/testmode.py on` est refusé.

Lancer la vérification à la main : `python3 -I scripts/preflight.py` (Python 3.11 ou plus).

## Plugin YnovCampus

- Anti-spam : 1,5 s minimum entre deux clics du menu campus ou deux `/play` d'un même joueur (chaque action
  interroge la base).
- Lobby verrouillé : pas de clic, glisser, jeter ou échange de main pour les non-admins.
- Journal d'audit : chaque `/campus set | setspawn | paste | reload` est écrit dans la console avec son auteur
  (`[audit]`).
- Mot de passe de la base : variable d'environnement `YNOV_CAMPUS_DB_PASSWORD`, plutôt que `config.yml`.

## Mise en ligne sur le VPS OVHcloud

Pas à pas détaillé : `docs/rapports/08-lancement-vps.md`. En résumé :

1. Installer une clé SSH (`ssh-copy-id`), puis lancer `sudo bash deploy/harden-vps.sh` : mises à jour automatiques,
   utilisateur `minecraft`, pare-feu (SSH + 25565 seulement), fail2ban, SSH par clé uniquement. Puis
   `sudo bash deploy/install-services.sh` : Java, MariaDB, secrets, services systemd isolés, sauvegardes. Les
   étapes 2 à 6 ci-dessous sont alors faites automatiquement.
2. Copier le projet dans `/opt/ynov/serv-mc-ynov`, propriétaire `minecraft`. Ne jamais lancer les serveurs en root.
3. MariaDB : `bind-address = 127.0.0.1`, un utilisateur dédié avec des droits sur la base `ynov` seulement.
4. Générer le secret Velocity : `openssl rand -base64 48 | tr -d '\n' > velocity/forwarding.secret`, puis le
   recopier dans `proxies.velocity.secret` des deux `paper-global.yml`.
5. `sudo -u minecraft python3 -I scripts/preflight.py` doit afficher `ok`.
6. Sauvegardes : timer systemd `ynov-backup.timer` (5 h 30). Copier aussi les archives hors du VPS.
7. Activer l'anti-DDoS OVH (inclus) et, si possible, le profil de filtrage « Minecraft » du pare-feu réseau OVH.
8. Réglages de jeu anti-exploit, anti-lag et anti-xray : `python3 -I scripts/game_hardening.py --apply`, puis installer
   CoreProtect, un plugin de protection de terrain et l'anticheat Grim. Voir `docs/rapports/17-securite-serveur-jeu.md`.
9. Facultatif, page de stats publique : `sudo bash deploy/install-web.sh <domaine>` ouvre aussi les ports 80 et 443
   (Caddy, fichiers statiques seulement, aucun accès au jeu ni à la base). Voir `docs/rapports/13-page-stats-publique.md`.

`scripts/servers.sh` reste l'outil du Mac. Sur le VPS, ce sont les services systemd (`ynov.target`).

## Vérification étudiant

Avec `verification.enabled: true` (dans `plugins/YnovCampus/config.yml`, lobby et survival), plus besoin de
whitelist : chacun entre dans le lobby avec son compte Minecraft, mais ne peut ni parler, ni choisir de campus, ni
aller en survival tant qu'il n'a pas validé un code reçu sur son adresse Ynov (`/verify`). Voir
`docs/rapports/03-verification-etudiant.md`. `preflight.py` accepte alors une whitelist coupée.
