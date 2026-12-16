# Résumé : ce qui a été ajouté (rapports 9 à 14)

Six nouveautés pour les joueurs, toutes dans le plugin `YnovCampus`. Chaque ligne renvoie à son rapport détaillé.

| # | Nouveauté | En une phrase |
|---|---|---|
| 9 | [Modération](09-moderation.md) | Les joueurs signalent avec `/report`. Les modérateurs (permission `ynov.mod`, sans être op) peuvent rendre muet, bannir et consulter l'historique, sur tout le réseau. |
| 10 | [/hub et /visit](10-hub-visites.md) | Se téléporter sur l'île de son campus ou d'un autre, avec des règles anti-abus : délai, immobilité, pas en combat. |
| 11 | [Chat de campus](11-chat-campus.md) | Le campus de chaque joueur s'affiche en couleur dans le chat, et `/cc` permet de parler à son campus seulement. |
| 12 | [Événements inter-campus](12-evenements-inter-campus.md) | Des défis d'une semaine (miner, tuer, pêcher), programmés dans `config.yml`, qui rapportent des points aux meilleurs campus. |
| 13 | [Page de stats publique](13-page-stats-publique.md) | Une page web avec le classement des campus et l'événement en cours. Aucun pseudo affiché par défaut. |
| 14 | [Pont Discord](14-pont-discord.md) | Les morts de boss et les événements sont postés sur Discord. Le chat n'est jamais relayé, et un message ne peut notifier personne. |

## Côté sécurité, en bref

- Tout ce que tape un joueur (signalement, message) est affiché tel quel. Impossible d'y mettre des couleurs, des
  liens ou des mentions.
- Des limites partout contre le spam : signalements, téléportations, messages Discord, points par jour.
- Toutes les actions des modérateurs sont tracées dans les logs (`[audit]`).
- La page web et Discord n'ont aucun accès au jeu ni à la base de données.
- Les secrets (adresse du webhook Discord, mots de passe) sont rangés dans `/etc/ynov/secrets.env`, jamais dans git.

## Ce que tu dois faire

1. `git pull`, puis recompiler le plugin (`plugin-src/ynov-campus/build.sh`) et copier le jar sur le lobby et le
   survival.
2. **Si les serveurs ont déjà un `config.yml` du plugin**, ajoute-y les nouvelles sections, à copier depuis
   `plugin-src/ynov-campus/src/main/resources/config.yml` : `moderation`, `travel`, `campus-chat`, `events`,
   `stats-page`, `discord`, et `color:` pour chaque campus.
3. Change les dates de l'événement d'exemple (« Chasse aux diamants », du 11 au 18 janvier 2027), ou supprime-le.
4. Facultatif, sur le VPS :
   - la page de stats : `sudo bash deploy/install-web.sh <ton-domaine>` (voir le rapport 13) ;
   - Discord : ajouter `YNOV_DISCORD_WEBHOOK=...` dans `/etc/ynov/secrets.env` (voir le rapport 14).
5. Utilise toujours nos `/ban` et `/unban` : ceux de Minecraft ne valent que pour un seul serveur.

## Ce qui reste à vérifier

Les tests automatiques passent : `plugin-src/ynov-campus/test.sh` affiche 8 fois `ALL PASSED`. Mais **rien n'a
encore été essayé sur un vrai serveur Paper, le VPS ou un vrai salon Discord**. Chaque rapport donne, à la fin, un
petit test à faire en jeu.
