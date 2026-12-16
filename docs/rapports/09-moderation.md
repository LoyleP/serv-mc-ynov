# 9. Signalements et modération

**Branche :** `feature/moderation`

## L'idée

Avec 200 étudiants, il y aura des insultes, du spam et du grief. Les joueurs peuvent maintenant signaler un
problème, et les modérateurs peuvent sanctionner sur **tout le réseau** : un ban posé depuis le lobby vaut aussi en
survival, puisque les sanctions sont enregistrées en base.

## Pour les joueurs

`/report <pseudo> <raison>` (ou `/signaler`) : le signalement est enregistré avec l'endroit où il a été fait, et
les modérateurs en ligne sont prévenus tout de suite. Limité à 1 par minute et 5 par heure, pour éviter les abus.

## Pour les modérateurs

| Commande | Effet |
|---|---|
| `/reports` | Les 10 derniers signalements en attente |
| `/reports tp <id>` | Se téléporter là où le signalement a été fait |
| `/reports close <id> [note]` | Clore un signalement |
| `/mute <pseudo> <durée> <raison>` | Rendre muet (chat, messages privés, `/me`...) |
| `/tempban <pseudo> <durée> <raison>` | Bannir pour une durée |
| `/ban <pseudo> <raison>` | Bannir définitivement |
| `/unmute <pseudo>` / `/unban <pseudo>` | Lever la sanction |
| `/sanctions <pseudo>` | Historique des sanctions du joueur |

Durées : `30m`, `2h`, `3d` (ou `3j`), `2w`, combinables (`1d12h`), un an maximum, ou `perm` (définitif).

À chaque connexion, un modérateur voit le nombre de signalements en attente.

## Sécurité

- **Rôle modérateur sans être op :** donne la permission `ynov.mod` aux étudiants modérateurs (avec LuckPerms par
  exemple). Ils n'ont alors aucun autre pouvoir d'admin.
- Un modérateur ne peut pas sanctionner un autre modérateur. Seul un admin le peut.
- Chaque action (sanction, levée, signalement clos, téléportation) est tracée dans les logs (`[audit]`).
- **Un banni ne rentre jamais :** il est refusé avant même d'entrer sur le serveur. S'il était déjà connecté sur
  l'autre serveur, il est expulsé dans les 30 secondes.
- **Un muet ne peut pas contourner :** messages privés et `/me` sont aussi bloqués (liste réglable dans
  `moderation.blocked-commands-when-muted`).
- **Texte des joueurs neutralisé :** une raison de signalement ne peut pas contenir de couleurs ni de liens
  cliquables. Cette protection vaut maintenant pour tous les messages du plugin.
- Si la base de données tombe, les joueurs peuvent quand même se connecter (sinon une panne de base bloquerait
  tout le monde) ; les bans sont réappliqués dès son retour.

**Attention :** nos commandes `/ban` et `/unban` remplacent celles de Minecraft. Les bans de Minecraft
(`minecraft:ban`) ne valent que pour un seul serveur : utilise toujours les nôtres.

## Ce que tu dois faire

Recompiler et recopier le jar sur les deux serveurs. Pour tester : un compte fait `/report TonPseudo test`, puis
avec ton compte op : `/reports`, `/mute UnPseudo 5m test`, `/sanctions UnPseudo`, `/unmute UnPseudo`.

## Ce qui a été testé

- 20 tests automatiques sur les durées et les limites anti-abus.
- Les requêtes SQL exécutées sur SQLite : la sanction la plus longue passe en premier, une sanction expirée est
  ignorée, la levée fonctionne, un signalement ne se clôt qu'une fois.
- **Pas encore testé dans un vrai serveur Paper.**
