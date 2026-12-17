# 18. Quêtes du jour

**Branche :** `feature/daily-quests`

## L'idée

Chaque jour, chaque joueur du survival reçoit **3 petites quêtes** : miner un minerai, éliminer des monstres ou
pêcher. Chaque quête terminée rapporte des points à son campus dans le classement. Les quêtes changent à minuit
et ne sont pas les mêmes d'un joueur à l'autre. Ça donne une raison de se connecter chaque jour, même 20 minutes.

- `/quetes` (ou `/quests`) : les quêtes du jour et leur avancement.
- Quand une quête est terminée : un message, un son et les points pour le campus.

## Les réglages (`config.yml`, section `quests:`)

- `per-day` : le nombre de quêtes par jour (3 par défaut).
- `pool` : la liste des quêtes possibles (12 fournies). Chaque quête a un titre, un type (`mine`, `kill` ou
  `fish`), des cibles, une quantité et des points. On peut en ajouter, en retirer ou changer les points ; le
  changement s'applique au redémarrage.

## Anti-triche

Mêmes règles que les événements inter-campus (rapport 12) :
- les blocs posés par un joueur ne comptent jamais ;
- les monstres venant d'un spawner, d'un œuf ou d'un élevage ne comptent pas ;
- le mode créatif ne compte pas.

Une quête ne paie **qu'une seule fois**, même en cas de panne, de redémarrage ou de déconnexion juste après :
la progression et les points sont enregistrés ensemble, et la base refuse un deuxième paiement pour la même
quête, le même jour, le même joueur. Si la base est indisponible, rien n'est perdu : c'est renvoyé 30 secondes
plus tard.

Les quêtes rapportent peu au total (environ 60 points par jour et par joueur), pour qu'elles ne décident pas seules
du classement.

## Ce que tu dois faire

Recompiler et recopier le jar. **Si ton `config.yml` existe déjà**, copie-y la section `quests:` et les messages
`quest-...` depuis le nouveau `config.yml`.

## Ce qui a été testé

- 18 tests automatiques : 3 quêtes différentes par joueur et par jour, une quête n'est terminée qu'une fois, la
  progression n'est pas perdue en cas de reconnexion rapide, remise à zéro à minuit, données renvoyées après une
  panne.
- Les requêtes SQL exécutées sur SQLite, dont le refus d'un deuxième paiement.
- **Pas encore testé dans un vrai serveur Paper.**
