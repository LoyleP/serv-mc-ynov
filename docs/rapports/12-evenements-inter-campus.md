# 12. Événements inter-campus

**Branche :** `feature/campus-events`

## L'idée

Pendant une période donnée (une semaine par exemple), tous les campus s'affrontent sur un objectif : miner un
minerai, tuer un type de monstre ou pêcher. À la fin, les meilleurs campus gagnent des points pour le classement
général (par défaut 500, 300 et 150 points pour les trois premiers).

- Le début et la fin sont annoncés à tout le serveur.
- `/event` (ou `/defi`) : l'événement en cours, le classement des campus, les 5 meilleurs joueurs et sa propre
  contribution. S'il n'y a rien en cours, la commande donne le prochain événement.
- `/event list` : tous les événements prévus.

## Comment en programmer un

Tout se fait dans `config.yml` (section `events:`), sans toucher au code. Exemple déjà présent :

```yaml
events:
  - id: diamants-janvier          # identifiant unique, ne jamais le réutiliser
    title: "Chasse aux diamants"
    type: mine                    # mine, kill ou fish
    targets: [DIAMOND_ORE, DEEPSLATE_DIAMOND_ORE]
    start: "2027-01-11T18:00"     # heure de Paris
    end: "2027-01-18T18:00"
    daily-cap: 40                 # maximum compté par joueur et par jour (0 = pas de limite)
    rewards: [500, 300, 150]      # points du 1er, 2e, 3e campus
```

Autres exemples : `type: kill` avec `targets: [ZOMBIE, SKELETON]`, ou `type: fish` sans `targets` (toute prise
compte). Après une modification, redémarre le survival. Un événement mal écrit est ignoré, avec un message
`Event '...' ignored` dans les logs qui dit ce qui ne va pas.

## Anti-triche

| Triche possible | Parade |
|---|---|
| Poser un minerai puis le reminer en boucle | Les blocs posés par un joueur sont mémorisés et ne comptent jamais. Les pistons ne peuvent pas les déplacer |
| Une ferme à monstres ou des œufs | Seuls les monstres apparus naturellement comptent (pas de spawner, d'œuf ou de reproduction) |
| Le mode créatif | Ne compte pas |
| Un joueur qui farme 10 h par jour | Plafond par joueur et par jour |
| Récompenses données deux fois (redémarrage, panne) | Une fois l'événement clos, la base refuse une deuxième clôture. Clôture et points sont enregistrés ensemble, ou pas du tout |

La progression est enregistrée toutes les 30 secondes. En cas de panne de la base, rien n'est perdu : la
progression est gardée en mémoire et renvoyée au retour de la base.

## Limites

- Un seul événement de chaque type à la fois (s'ils se chevauchent, le premier de la liste compte).
- Le plafond par jour est remis à zéro si le serveur redémarre.

## Ce que tu dois faire

Recompiler et recopier le jar. **Si ton `config.yml` existe déjà sur les serveurs**, ajoute-y la section
`events:` (copie-la depuis le nouveau `config.yml`) et adapte les dates. Pour tester tout de suite : un événement
avec un `start` dans le passé et un `end` dans 10 minutes, mine quelques blocs, `/event`, puis attends la fin.

## Ce qui a été testé

- 17 tests automatiques : dates, plafond par jour, remise à zéro du plafond, partage des récompenses en cas
  d'égalité, campus sans participation.
- Les requêtes SQL exécutées sur SQLite, dont le refus d'une deuxième clôture.
- **Pas encore testé dans un vrai serveur Paper.**
