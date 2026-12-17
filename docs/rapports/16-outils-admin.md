# 16. Outils admin : événements et saisons en jeu

**Branche :** `feature/admin-tools`

## L'idée

Jusqu'ici, créer un événement ou changer de saison demandait de modifier `config.yml` puis de redémarrer. C'est
maintenant possible directement en jeu (ou depuis la console), sans redémarrage. Ces commandes sont réservées aux
admins (permission `ynov.campus.admin`, c'est-à-dire les ops).

## Événements

| Commande | Effet |
|---|---|
| `/campus event list` | Les 15 derniers événements, avec leur état (à venir, en cours, terminé) |
| `/campus event create ...` | Crée un événement (voir ci-dessous) |
| `/campus event stop <id>` | Termine l'événement **maintenant** et donne les récompenses (à lancer depuis le survival) |
| `/campus event cancel <id>` | Annule l'événement : **aucune** récompense |

Créer un événement :
```
/campus event create <id> <mine|kill|fish> <cibles> <début> <durée> <plafond/jour> <titre>
```
Exemples :
```
/campus event create peche-flash fish any now 2h 30 Pêche éclair
/campus event create zombies-fevrier kill ZOMBIE,HUSK 2027-02-01T18:00 7d 50 Semaine des zombies
```
- `cibles` : les noms Minecraft séparés par des virgules, ou `any` pour la pêche (toute prise compte).
- `début` : `now` ou une date (heure de Paris).
- `durée` : `30m`, `2h`, `7d`… (31 jours maximum).
- `plafond/jour` : le maximum compté par joueur et par jour (`0` = sans limite).
- Les récompenses sont celles de `event-default-rewards` dans `config.yml` (500, 300, 150 par défaut).

Les deux serveurs voient le nouvel événement dans la minute. Les événements de `config.yml` marchent comme avant ;
on peut aussi les arrêter ou les annuler avec ces commandes.

## Saisons

| Commande | Effet |
|---|---|
| `/campus season` | La saison en cours et la liste de toutes les saisons (points, nombre de joueurs) |
| `/campus season set <nom>` | Passe à une nouvelle saison, par exemple `saison-2`. Annoncé à tout le serveur |

Changer de saison **ne supprime rien** : le classement repart de zéro, mais les points des anciennes saisons
restent dans la base. On peut revenir à une ancienne saison avec la même commande. Les points gagnés avant le
changement restent dans l'ancienne saison.

## Sécurité

- Seuls les admins peuvent utiliser ces commandes, et chaque action est tracée dans les logs (`[audit]`).
- Tout ce qui est tapé est vérifié : identifiant, type, noms Minecraft existants, durée, plafond, date pas dans
  le passé. Un événement mal tapé est refusé avec la raison.
- Deux événements du même type ne peuvent pas se chevaucher (un seul compterait).
- Un identifiant ne peut jamais être réutilisé, même après la fin de l'événement : les récompenses ne peuvent
  donc pas être données deux fois.
- Un événement arrêté ou annulé ne compte plus rien, sur aucun serveur.
- Nouveauté anti-triche : tous les minerais posés par un joueur sont désormais mémorisés, même hors événement.
  Un minerai posé avant la création d'un événement ne comptera donc jamais. Conséquence : les pistons ne peuvent
  plus pousser de minerais.

## Ce que tu dois faire

Recompiler et recopier le jar. **Si ton `config.yml` existe déjà**, ajoutes-y `event-default-rewards` et les
nouveaux messages (`event-admin-...`, `event-cancelled`, `season-...`), à copier depuis le nouveau
`config.yml`.

## Ce qui a été testé

- 9 nouveaux tests automatiques sur la vérification des événements tapés en jeu (identifiant, type, cibles,
  durée, chevauchement). Les 8 séries de tests passent.
- Les nouvelles requêtes SQL ont été exécutées sur SQLite.
- **Pas encore testé dans un vrai serveur Paper.**
