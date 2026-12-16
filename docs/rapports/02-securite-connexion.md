# 2. Sécurité de la connexion et du VPS

**Branche :** `feature/connection-hardening` (déjà mergée dans `main`)

## L'idée en une phrase

Les joueurs doivent passer **uniquement** par Velocity, qui vérifie leur compte Microsoft. Le lobby et le survival
ne doivent jamais être joignables directement, sinon quelqu'un pourrait se connecter avec le pseudo d'un autre.

## Ce qui a changé

- **Contrôle au démarrage (`scripts/preflight.py`).** `servers.sh start` vérifie maintenant les réglages
  importants et **refuse de démarrer** si l'un d'eux est dangereux. C'est un garde-fou : un réglage oublié après un
  test ne peut plus partir en production. Il vérifie notamment :
  - l'authentification Microsoft (`online-mode`) est active ;
  - Velocity transmet l'identité des joueurs en mode `modern`, avec un secret long et identique partout ;
  - la whitelist est active (sauf si la vérification étudiant est activée, voir rapport 3) ;
  - en production : le mode test est interdit et les serveurs n'écoutent que sur la machine elle-même.
- **Faille corrigée dans `servers.sh cmd`.** Une apostrophe dans la commande envoyée à la console permettait
  d'exécuter n'importe quelle commande sur la machine. Le texte est maintenant transmis tel quel, sans être
  interprété.
- **Mode test bloqué en production.** `testmode.py on` coupe l'authentification pour le bot ; il refuse désormais
  de s'activer sur le serveur de production.
- **Script de préparation du VPS (`deploy/harden-vps.sh`).** À lancer une fois sur le serveur OVH : pare-feu (seuls
  SSH et le port Minecraft sont ouverts), blocage des tentatives de mot de passe en boucle sur SSH (fail2ban),
  connexion SSH par clé uniquement, mises à jour de sécurité automatiques, utilisateur dédié pour ne jamais lancer
  Minecraft en root.
- **`.gitattributes`** : les scripts `.sh` gardent un format de fin de ligne Linux, même modifiés sous Windows
  (sinon ils plantent sur le VPS).

## Si `servers.sh start` refuse de démarrer

Lis les lignes `ERROR`. Les plus probables en local :

| Message | Quoi faire |
|---|---|
| `player-info-forwarding-mode must be "modern"` | Dans `velocity/velocity.toml` : `player-info-forwarding-mode = "modern"` |
| `secret shorter than 32 characters` | `openssl rand -base64 48 \| tr -d '\n' > velocity/forwarding.secret`, puis copie ce texte dans `proxies.velocity.secret` des deux `config/paper-global.yml` |
| `secret differs from velocity/forwarding.secret` | Même secret à recopier dans les deux `paper-global.yml` |
| `white-list and enforce-whitelist must both be true` | Dans `lobby/server.properties` et `survival/server.properties` : `white-list=true` et `enforce-whitelist=true` |
| `No module named 'tomllib'` | Python trop ancien : installe Python 3.11+ |

Tu peux lancer le contrôle seul à tout moment : `python3 -I scripts/preflight.py`.

## Mise en ligne

Liste complète dans [docs/SECURITE.md](../SECURITE.md), section « Mise en ligne sur le VPS OVHcloud ».
`servers.sh` reste écrit pour macOS : il faudra l'adapter à Linux pour le VPS.
