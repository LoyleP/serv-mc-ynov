# 11. Chat de campus

**Branche :** `feature/campus-chat`

## Ce qui a changé

- **Étiquette de campus dans le chat général :** chaque message affiche le campus du joueur, en couleur, devant
  son pseudo. Par exemple : `[Lyon] Alice: salut`.
- **Canal de campus :**
  - `/cc` bascule son chat en « campus seulement » ; `/cc` à nouveau pour revenir au chat général ;
  - `/cc <message>` envoie un seul message à son campus sans changer de mode.
  Les messages de campus s'affichent `[Campus Lyon] Alice: ...`.

## Sécurité

- Un message de campus passe par **exactement les mêmes contrôles** qu'un message normal : un joueur muet, en
  flood ou non vérifié ne peut pas s'en servir pour contourner.
- Les joueurs ne peuvent pas mettre de couleurs ni de liens dans leurs messages : le texte tapé est affiché tel
  quel.
- **Les modérateurs (`ynov.mod`) lisent aussi les canaux de campus**, sinon ce serait un endroit sans aucune
  modération. Désactivable (`moderators-see: false`). **Prévenez les joueurs** que les modérateurs peuvent lire
  ces canaux (dans les règles du serveur par exemple).

## Limite

Le canal de campus marche **par serveur** : un joueur dans le lobby ne voit pas les messages de campus envoyés en
survival. Presque tout le monde est en survival, donc ça ne gêne pas. Le faire passer d'un serveur à l'autre
demanderait de faire transiter les messages par le proxy, ce qui ouvre une possibilité de messages falsifiés. J'ai
préféré ne pas prendre ce risque.

## Réglages (`config.yml`)

- `campus-chat:` : le format des messages (général, sans campus, campus).
- Dans la liste `campuses:`, chaque campus a maintenant une `color:` (nom de couleur ou `"#rrggbb"`) et peut avoir
  un `tag:` (nom court affiché dans le chat). Sans tag, c'est le nom sans la partie entre parenthèses : « Paris
  Ouest (Nanterre) » devient « Paris Ouest ».

## Ce que tu dois faire

Recompiler et recopier le jar. **Si ton `config.yml` existe déjà sur les serveurs**, ajoute `color:` à chaque
campus (copie la liste depuis le nouveau `config.yml` du plugin) ; sinon tout s'affiche en blanc.

## Ce qui a été testé

Vérification de syntaxe seulement : le chat dépend du serveur. **Pas encore testé dans un vrai serveur Paper.**
À essayer avec deux comptes de campus différents : un message normal, `/cc`, puis `/cc coucou`.
