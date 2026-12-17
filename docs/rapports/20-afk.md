# 20. Gestion des joueurs AFK

**Branche :** `feature/afk`

## L'idée

Avec 200 joueurs prévus, le serveur sera parfois plein. Un joueur parti manger en laissant son jeu ouvert prend
une place qu'un autre étudiant aimerait avoir. Cette fonctionnalité gère ça :

- après **5 minutes** sans vraie action, le joueur est considéré AFK (« away from keyboard », pas devant son
  clavier) : son nom passe en gris avec `[AFK]` dans la liste des joueurs (touche Tab) ;
- un joueur AFK ne gagne **plus de points de temps de jeu** pour son campus ;
- quand il reste **moins de 2 places**, le joueur AFK depuis le plus longtemps est déconnecté avec un message
  gentil (« ta place a été libérée, reconnecte-toi quand tu veux ») ;
- `/afk` : se marquer absent tout de suite.

Revenir est automatique : la moindre action enlève le `[AFK]`.

## Ce qui compte comme une vraie action

Tourner la tête, écrire dans le chat, taper une commande, cliquer, ouvrir un coffre, casser ou poser un bloc.

**Être poussé par de l'eau ou un wagonnet ne compte pas.** C'est la triche classique (les « piscines AFK » qui
font bouger le joueur tout seul pour gagner des points pendant la nuit) : elle ne marche plus.

## Qui n'est jamais déconnecté

- les modérateurs (permission `ynov.mod`) ;
- les joueurs qui ont la permission `ynov.afk.bypass` (par défaut les ops).

## Les réglages (`config.yml`, section `afk:`)

- `after-minutes` : le délai avant d'être AFK (5 par défaut).
- `free-slots-when-full` : le nombre de places à garder libres (2 par défaut ; 0 = ne jamais déconnecter).

## Ce que tu dois faire

Recompiler et recopier le jar. **Si ton `config.yml` existe déjà**, copie-y la section `afk:` et les messages
`afk-...` depuis le nouveau `config.yml`. Le nombre de places est celui de `max-players` dans
`server.properties` (et dans `velocity.toml` pour le proxy).

## Ce qui a été testé

- 8 tests automatiques : délai, retour à l'activité, `/afk`, choix du joueur AFK depuis le plus longtemps.
- Vérification de syntaxe ; les 10 séries de tests passent.
- **Pas encore testé dans un vrai serveur Paper.**
