# Rapports des features

Un rapport court par feature : ce qui a changé, pourquoi, et ce que tu dois faire.

Pressé ? [Résumé des rapports 9 à 14](RESUME-09-a-14.md) (modération, voyages, chat, événements, page de stats, Discord).

| # | Feature | Branche |
|---|---|---|
| 1 | [Sécurité du plugin](01-securite-plugin.md) | `feature/plugin-security` |
| 2 | [Sécurité de la connexion et du VPS](02-securite-connexion.md) | `feature/connection-hardening` |
| 3 | [Vérification étudiant Ynov](03-verification-etudiant.md) | `feature/student-verification` |
| 4 | [Classement inter-campus](04-classement-campus.md) | `feature/campus-leaderboard` |
| 5 | [Tenir la charge : pool de connexions](05-pool-connexions-bdd.md) | `feature/db-connection-pool` |
| 6 | [Anti-abus : chat, places, accès survival](06-anti-abus.md) | `feature/anti-abuse` |
| 7 | [Exploitation : contrôles et sauvegardes](07-exploitation-sauvegardes.md) | `feature/ops-hardening` |
| 8 | [Lancement sur le VPS OVHcloud](08-lancement-vps.md) | `feature/linux-deploy` |
| 9 | [Signalements et modération](09-moderation.md) | `feature/moderation` |
| 10 | [/hub et /visit](10-hub-visites.md) | `feature/hub-visit` |
| 11 | [Chat de campus](11-chat-campus.md) | `feature/campus-chat` |
| 12 | [Événements inter-campus](12-evenements-inter-campus.md) | `feature/campus-events` |
| 13 | [Page de statistiques publique](13-page-stats-publique.md) | `feature/stats-page` |
| 14 | [Pont Discord](14-pont-discord.md) | `feature/discord-bridge` |
| 15 | [Revue de sécurité des features 9 à 14](15-revue-securite-09-14.md) | `fix/security-review-09-14` |
| 16 | [Outils admin : événements et saisons en jeu](16-outils-admin.md) | `feature/admin-tools` |
| 17 | [Sécurité du serveur de jeu : attaques, triche, grief](17-securite-serveur-jeu.md) | `feature/server-hardening` |
| 18 | [Quêtes du jour](18-quetes-du-jour.md) | `feature/daily-quests` |
| 19 | [Commande /profil](19-profil.md) | `feature/profile` |
| 20 | [Gestion des joueurs AFK](20-afk.md) | `feature/afk` |

## Lancer le serveur en local (sur ton Mac)

1. Récupère la dernière version : `git pull`.
2. Python 3.11 ou plus doit être installé : `python3 --version`. Sinon : `brew install python`.
3. Recompile le plugin : `plugin-src/ynov-campus/build.sh`, puis copie `build/YnovCampus.jar` dans
   `lobby/plugins/` et `survival/plugins/`.
4. Lance les tests de la vérification : `plugin-src/ynov-campus/test.sh` (chaque série de tests doit finir par `ALL PASSED`).
5. Démarre : `scripts/servers.sh start`.
   - S'il affiche `security preflight failed`, lis les lignes `ERROR` juste au-dessus : chacune dit quel
     réglage corriger et dans quel fichier. Les cas les plus probables sont listés dans le rapport 2.
6. Le test du bot marche comme avant : `python3 -I test-bot/testmode.py on`, `node test-bot/test.js`, puis
   `python3 -I test-bot/testmode.py off`. Le bot est automatiquement considéré comme vérifié en mode test.

## Mettre en ligne sur le VPS OVHcloud

Suis le pas-à-pas du [rapport 8](08-lancement-vps.md), puis la partie « Pour l'activer » du
[rapport 3](03-verification-etudiant.md) si tu veux la vérification étudiant.
