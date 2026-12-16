# 4. Classement inter-campus

**Branche :** `feature/campus-leaderboard`

## L'idée

Chaque joueur fait gagner des points à son campus en jouant en survival. Un classement par saison met les campus en
compétition : c'est la raison de choisir son campus et de revenir jouer.

## Comment on gagne des points

| Action | Points (réglables) | Limite par joueur et par jour |
|---|---|---|
| Débloquer un progrès (advancement) | 20 | aucune : chaque progrès ne compte qu'une fois par joueur |
| Tuer un boss (Ender Dragon, Wither, Warden, Gardien ancien) | 250 | aucune |
| Tuer un monstre hostile | 1 | 100 |
| Jouer une minute (en bougeant) | 1 | 120 |

**Pourquoi ces limites :** sans elles, une ferme à monstres ou un joueur qui reste connecté sans jouer (AFK) ferait
gagner son campus. Donc les monstres sortis d'un spawner ne rapportent rien, un joueur immobile ne gagne pas de
temps de jeu, et ces deux sources sont plafonnées chaque jour (remise à zéro à minuit). Débloquer une recette de
craft ne compte pas comme un progrès.

Quand un joueur gagne des points avec un progrès ou un boss, un message « +20 pts pour Lyon » s'affiche au-dessus
de sa barre d'objets.

## Ce que voient les joueurs

- `/classement` (ou `/top`) : le classement de tous les campus, avec leur nombre de membres et ta contribution.
- `/classement lyon` : les 10 meilleurs joueurs de ce campus.
- Dans le lobby : un **panneau flottant** avec le classement, mis à jour chaque minute.

## Commandes admin

- `/campus board` : place le panneau flottant là où tu te trouves dans le lobby (2,5 blocs au-dessus de toi).
- `/campus points <campus> <nombre> [raison]` : donne des points pour un événement (gagnant d'un tournoi...), ou en
  retire avec un nombre négatif (sanction). Tracé dans les logs (`[audit]`).

## Réglages utiles (`leaderboard:` dans `config.yml`)

- `season: "2026-2027"` : change le nom pour démarrer une nouvelle saison à zéro. Les anciennes restent en base.
- `rank-by: total` ou `average` : `total` favorise les gros campus (Paris), `average` (points par membre) laisse
  un petit campus très actif gagner. **Décision : on garde `total`** (réglage par défaut, rien à changer).
- `points:` et `daily-cap:` : le barème du tableau ci-dessus. Mettre une source à 0 la désactive.
- **Mets les mêmes réglages `leaderboard` sur le lobby et le survival**, sinon le panneau du lobby et le
  survival ne parleront pas de la même saison.

## Côté technique (pour info)

- Les points sont gardés en mémoire et enregistrés en base toutes les 30 secondes, en une seule fois : pas de
  requête à chaque monstre tué. Si la base ne répond pas, ils sont gardés et renvoyés au passage suivant. À l'arrêt
  du serveur, tout est enregistré.
- Les compteurs journaliers sont en mémoire : un redémarrage les remet à zéro (un joueur peut alors regagner sa
  limite du jour). Sans conséquence notable.

## Ce que tu dois faire

1. `git pull`, recompile (`build.sh`) et recopie le jar sur les deux serveurs.
2. Lance les tests : `plugin-src/ynov-campus/test.sh` (deux fois `ALL PASSED`).
3. Démarre, va dans le lobby et tape `/campus board` à l'endroit voulu.
4. Va en survival, tue quelques monstres, puis tape `/classement` pour vérifier que les points montent (ils
   apparaissent au bout de 30 secondes au plus).

## Ce qui a été testé

- 14 tests automatiques sur le calcul : plafonds par jour et par joueur, remise à zéro à minuit, enregistrement
  par lots, reprise après une erreur de base, classement par total et par moyenne. Tous passent.
- Les requêtes SQL ont été exécutées sur une vraie base SQLite (totaux, top joueurs, exclusion des points
  d'événement).
- **Pas encore testé :** dans un vrai serveur Paper (panneau du lobby, gains en survival). C'est l'étape 3-4
  ci-dessus.
